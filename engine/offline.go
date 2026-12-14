package xiaomi

import (
    "errors"
    "context"
    "fmt"
    "io"
    "net"
    "sync/atomic"
    "net/http"
    "net/netip"
    "net/url"
    "sync"
    "time"

    "github.com/AlexxIT/go2rtc/internal/api"
    "github.com/AlexxIT/go2rtc/internal/app"
    "github.com/AlexxIT/go2rtc/internal/streams"
    "github.com/AlexxIT/go2rtc/pkg/core"
    "github.com/AlexxIT/go2rtc/pkg/xiaomi/miss"
)

type preparedCamera struct {
    source string
    issued, expires, lastAccepted time.Time
    attemptedAt, transportFailedAt time.Time
    automaticRetries int
    checking, validated, blocked, rejected, recoverable bool
}

var offlineMu sync.RWMutex
var sessionAttempt atomic.Uint32
const maxCameraSessions = 8
const originalSessionLifetime = time.Hour
const sessionLifetime = 7*24*time.Hour
const localRetryInterval = time.Second
// Avoid cycling freshly issued keys on ambiguous auth replies; this is not a Xiaomi expiry claim.
const unknownAuthRecoveryAge = 5*time.Minute

type savedSession struct {
    Source string `yaml:"source"`
    Expires int64 `yaml:"expires"`
    Issued int64 `yaml:"issued,omitempty"`
    LastAccepted int64 `yaml:"last_accepted,omitempty"`
}
var offlineCache = map[string]preparedCamera{}
var errOffline = errors.New("offline credentials not prepared; use Prepare while online")

// Restrict playback to literal RFC1918 IPv4 addresses, with no explicit port.
// This prevents DNS resolution and the TUTK remote-connection port.
func localCamera(u *url.URL) bool {
    if u == nil || u.Scheme != "xiaomi" || u.User == nil || u.Host != u.Hostname() || u.Path != "" || u.Fragment != "" {
        return false
    }
    ip, err := netip.ParseAddr(u.Host)
    return err == nil && ip.Is4() && ip.IsPrivate() && u.Query().Get("did") != "" && u.Query().Get("model") != ""
}

func offlineKey(u *url.URL) string {
    q := u.Query()
    key := url.URL{Scheme:u.Scheme, User:u.User, Host:u.Host}
    key.RawQuery = url.Values{"did":{q.Get("did")}, "model":{q.Get("model")}}.Encode()
    return key.String()
}

func offlineSource(u *url.URL) (string,error) {
    if !localCamera(u) { return "", errors.New("local camera required") }
    offlineMu.RLock()
    cached, ok := offlineCache[offlineKey(u)]
    offlineMu.RUnlock()
    if !ok || !time.Now().Before(cached.expires) || cached.blocked || cached.rejected { return "", errOffline }
    return resolvedSource(u,cached)
}

func resolvedSource(u *url.URL,cached preparedCamera)(string,error){
    resolved, err := url.Parse(cached.source)
    if err != nil || !localCamera(resolved) || offlineKey(resolved)!=offlineKey(u) { return "", errOffline }
    q := resolved.Query()
    for _, name := range []string{"subtype","channel","audio","transport"} {
        q.Del(name)
        if v := u.Query().Get(name); v != "" { q.Set(name,v) }
    }
    resolved.RawQuery=q.Encode()
    return resolved.String(),nil
}

func prepareOffline(u *url.URL, resolver func(*url.URL)(string,error)) error {
    return prepareOfflinePersist(u,resolver,nil)
}

func prepareOfflinePersist(u *url.URL, resolver func(*url.URL)(string,error), persist func(string,savedSession)error) error {
    if !localCamera(u) { return errors.New("local camera required") }
    key := offlineKey(u)
    // Only send original camera identity to cloud; do not trust injected credential parameters.
    identity, err := url.Parse(key)
    if err != nil { return errOffline }
    raw,err := resolver(identity)
    if err != nil { return err }
    resolved,err := url.Parse(raw)
    if err != nil || !localCamera(resolved) || offlineKey(resolved)!=key { return errOffline }
    offlineMu.Lock()
    // Keep independent, bounded encrypted sessions; refreshing one never evicts another.
    now:=time.Now().Truncate(time.Second)
    for k,v:=range offlineCache { if !now.Before(v.expires) { delete(offlineCache,k) } }
    if _,exists:=offlineCache[key]; !exists && len(offlineCache)>=maxCameraSessions {
        offlineMu.Unlock()
        return errors.New("camera session limit reached")
    }
    expires:=now.Add(retentionFor(resolved))
    entry:=preparedCamera{source:raw,issued:now,expires:expires}
    if persist!=nil {
        if err=persist(cameraID(u),entry.saved());err!=nil {offlineMu.Unlock();return err}
    }
    offlineCache[key]=entry
    offlineMu.Unlock()
    return nil
}

func apiPrepareOffline(w http.ResponseWriter,r *http.Request) {
    name:=r.URL.Query().Get("src")
    if !app.IsHomeCamRegistrationStream(name) { http.Error(w,"invalid stream",400);return }
    stream:=streams.Get(name)
    if stream==nil { http.Error(w,"stream not found",404);return }
    sources:=stream.Sources()
    if len(sources)!=1 { http.Error(w,"invalid stream source",400);return }
    u,err:=url.Parse(sources[0])
    if err!=nil || !localCamera(u) || !cameraStreamMatches(name,u) { http.Error(w,"local camera required",400);return }
    switch r.Method {
    case http.MethodGet:
        status:=localSessionStatus(u,time.Now())
        wait,security,busy:=protection.remaining()
        api.ResponseJSON(w,map[string]any{"ready":status=="ready"||status=="checking","sessionState":status,"retryAfter":wait,"security":security,"busy":busy})
    case http.MethodPost:
        // A status change between the dashboard GET and POST must not cause a redundant cloud dial.
        status:=localSessionStatus(u,time.Now())
        if status=="ready"||status=="checking"||status=="unreachable" {api.ResponseJSON(w,map[string]bool{"ready":status!="unreachable"});return}
        log.Info().Msg("homecam_cloud_begin")
        if err=prepareOfflinePersist(u,getCameraURL,func(id string,s savedSession)error{return app.SaveHomeCamSession(id,s)});err!=nil {
            log.Info().Msg("homecam_cloud_failed")
            http.Error(w,err.Error(),502);return
        }
        log.Info().Msg("homecam_cloud_ok")
        api.ResponseJSON(w,map[string]bool{"ready":true})
    default:
        http.Error(w,"method not allowed",405)
    }
}

// Restore retained sessions only for exact registered identities. A legacy
// one-hour record has its original issue time inferred, never reset to now.
func restoreOfflineSessions(saved map[string]savedSession, registered map[string][]string, now time.Time) {
    offlineMu.Lock()
    defer offlineMu.Unlock()
    for name,sources:=range registered {
        if len(offlineCache)>=maxCameraSessions {break}
        if !app.IsHomeCamRegistrationStream(name)||len(sources)!=1{continue}
        u,e:=url.Parse(sources[0]);if e!=nil||!localCamera(u)||!cameraStreamMatches(name,u){continue}
        entry,ok:=saved[cameraID(u)];if !ok{continue}
        restored,ok:=decodeSavedSession(entry,u,now)
        if !ok{continue}
        offlineCache[offlineKey(u)]=restored
    }
}


// Extend only standard local MISS credentials, not legacy/unknown protocols.
func retentionFor(u *url.URL) time.Duration {
    switch u.Query().Get("vendor"){case "cs2","tutk":
        switch u.Query().Get("model"){case "isa.camera.df3","isa.camera.isc5c1":return originalSessionLifetime}
        return sessionLifetime
    }
    return originalSessionLifetime
}
func (c preparedCamera) saved() savedSession {
    v:=savedSession{Source:c.source,Issued:c.issued.Unix(),Expires:c.expires.Unix()}
    if !c.lastAccepted.IsZero(){v.LastAccepted=c.lastAccepted.Unix()}
    return v
}
func decodeSavedSession(entry savedSession,u *url.URL,now time.Time)(preparedCamera,bool){
    resolved,err:=url.Parse(entry.Source)
    if err!=nil||!localCamera(resolved)||(u!=nil&&offlineKey(resolved)!=offlineKey(u)){return preparedCamera{},false}
    issued:=time.Unix(entry.Issued,0)
    if entry.Issued==0 {
        if entry.Expires<=0{return preparedCamera{},false}
        issued=time.Unix(entry.Expires,0).Add(-originalSessionLifetime)
    }
    if issued.Unix()<=0||issued.After(now){return preparedCamera{},false}
    expires:=issued.Add(retentionFor(resolved))
    if entry.Issued!=0&&entry.Expires!=expires.Unix(){return preparedCamera{},false}
    if !expires.After(now){return preparedCamera{},false}
    c:=preparedCamera{source:entry.Source,issued:issued,expires:expires}
    if entry.LastAccepted>=issued.Unix()&&entry.LastAccepted<=now.Unix(){c.lastAccepted=time.Unix(entry.LastAccepted,0)}
    return c,true
}
func localSessionStatus(u *url.URL,now time.Time) string{
    offlineMu.RLock();defer offlineMu.RUnlock()
    c,ok:=offlineCache[offlineKey(u)]
    if !ok{return "missing"}
    if c.rejected{return "rejected"}
    if !now.Before(c.expires){return "expired"}
    if c.recoverable{return "auth-unknown"}
    if c.blocked{return "unreachable"}
    if c.checking{return "checking"}
    return "ready"
}
func ageBucket(age time.Duration) string{
    switch {case age<0:return "unknown";case age<time.Hour:return "0-1h";case age<6*time.Hour:return "1-6h";case age<12*time.Hour:return "6-12h";case age<24*time.Hour:return "12-24h";case age<48*time.Hour:return "1-2d";default:return "2-7d"}
}
type sessionDial func(string)(core.Producer,error)
type sessionPersist func(string,any)error
// All Xiaomi producer creation (including native, WebView and reconnect)
// uses the existing guarded handler -> dialOffline. Attach a lease to the
// real producer, not a consumer or a wrapper that changes its interfaces.
var homeCamArchiveGate miss.HomeCamArchiveGate

func dialOffline(u *url.URL,raw string,dial sessionDial)(core.Producer,error){
    release,err:=homeCamArchiveGate.BeginLive(context.Background())
    if err!=nil{return nil,err}
    attempted:=false
    producer,err:=dialCached(u,raw,func(source string)(core.Producer,error){
        attempted=true
        return homeCamLiveDialAdmitted(&homeCamArchiveGate,release,source,dial)
    },app.SaveHomeCamSession)
    if !attempted{release()}
    return producer,err
}

// Standalone admission helper for synthetic lifecycle tests; production
// reserves before dialCached mutates session state.
func homeCamLiveDial(gate *miss.HomeCamArchiveGate,source string,dial sessionDial)(core.Producer,error){
    release,err:=gate.BeginLive(context.Background())
    if err!=nil{return nil,err}
    return homeCamLiveDialAdmitted(gate,release,source,dial)
}
func homeCamLiveDialAdmitted(gate *miss.HomeCamArchiveGate,release func(),source string,dial sessionDial)(core.Producer,error){
    producer,err:=dial(source)
    if err!=nil||producer==nil{
        // Current upstream failed dial paths discard close errors. Do not
        // treat a transport/auth/probe failure as proof of local closure.
        if !errors.Is(err,miss.ErrHomeCamKeyMaterial){stage,_:=sessionFailure(err);gate.BlockArchiveAt("failed-dial-"+stage)}
        release()
        return producer,err
    }
    if observed,ok:=producer.(interface{HomeCamSetLocalCloseHook(func(error))});ok{
        observed.HomeCamSetLocalCloseHook(func(err error){
            if err!=nil{gate.BlockArchiveAt("live-close-error")}
            release()
        })
    }else{
        gate.BlockArchiveAt("missing-close-hook")
        release()
    }
    return producer,nil
}

// Admit only one in-flight dial for a camera identity across all quality aliases.
// Other cameras remain independent. Upstream owns established producers; no producer is shared here.
func dialCached(u *url.URL,raw string,dial sessionDial,persist sessionPersist)(core.Producer,error){
    if !localCamera(u){return nil,errOffline}
    key:=offlineKey(u);now:=time.Now()
    offlineMu.Lock()
    c,ok:=offlineCache[key]
    expected,err:=resolvedSource(u,c)
    if !ok||err!=nil||expected!=raw||!now.Before(c.expires)||c.rejected||c.blocked||c.checking{
        offlineMu.Unlock();return nil,errOffline
    }
    stale:=!c.validated&&now.Sub(c.issued)>=originalSessionLifetime
    c.checking=true;c.attemptedAt=now;offlineCache[key]=c
    slot:=cameraDiagnosticSlots.slot(cameraID(u))
    offlineMu.Unlock()
    attempt:=sessionAttempt.Add(1)
    age:=int(now.Sub(c.issued)/time.Minute);if age<0{age=0};if age>99999{age=99999}
    fmt.Printf("homecam_session_detail C%d A%d age %d min attempt none none 0 ms\n",slot,attempt,age)
    started:=time.Now()
    producer,err:=dial(raw)
    stage,kind:=sessionFailure(err)
    localIO:=localTransportFailure(stage,kind)
    outcome:="unreachable"
    if err==nil{outcome="accepted"}else if errors.Is(err,miss.ErrHomeCamAuthRejected){outcome="rejected"}else if !stale&&!errors.Is(err,miss.ErrHomeCamAuthUnknown)&&!localIO{outcome="failed"}
    elapsed:=time.Since(started).Milliseconds();if elapsed>99999999{elapsed=99999999}
    fmt.Printf("homecam_session_detail C%d A%d age %d min %s %s %s %d ms\n",slot,attempt,age,outcome,stage,kind,elapsed)
    offlineMu.Lock()
    current,exists:=offlineCache[key]
    if exists&&current.source==c.source&&current.issued.Equal(c.issued)&&current.checking&&current.attemptedAt.Equal(c.attemptedAt)&&!current.rejected{
        current.checking=false
        switch outcome{
        case "rejected":
            current.rejected=true;current.blocked=true
            if persist!=nil{if e:=persist(cameraID(u),nil);e!=nil{log.Warn().Msg("homecam session invalidation persistence failed")}}
            current.source=""
        case "accepted":
            current.validated=true;current.blocked=false;current.recoverable=false;current.transportFailedAt=time.Time{}
            accepted:=time.Now().Truncate(time.Second)
            if current.lastAccepted.IsZero()||accepted.Sub(current.lastAccepted)>=time.Hour{
                current.lastAccepted=accepted
                if persist!=nil{if e:=persist(cameraID(u),current.saved());e!=nil{log.Warn().Msg("homecam session observation persistence failed")}}
            }
        case "unreachable":
            current.blocked=true;current.attemptedAt=now
            current.transportFailedAt=time.Time{}
            if localIO{current.transportFailedAt=time.Now()}
            // An unknown authentication reply is not proof of rejection. Keep the key
            // encrypted, but allow one consented foreground recovery for older material.
            // Transport, decoder and fresh-key failures never authorize cloud recovery.
            current.recoverable=errors.Is(err,miss.ErrHomeCamAuthUnknown)&&now.Sub(current.issued)>=unknownAuthRecoveryAge
        }
        offlineCache[key]=current
    }
    offlineMu.Unlock()
    if outcome=="rejected"{return nil,miss.ErrHomeCamAuthRejected}
    return producer,err
}

func retryLocalSession(u *url.URL,now time.Time) int{return retryLocalSessionMode(u,now,false)}
func retryLocalSessionMode(u *url.URL,now time.Time,automatic bool) int{
    offlineMu.Lock();defer offlineMu.Unlock()
    key:=offlineKey(u);c,ok:=offlineCache[key]
    if !ok||c.rejected||!now.Before(c.expires)||!c.blocked||c.checking{return 409}
    if now.Sub(c.attemptedAt)<localRetryInterval{return 429}
    if automatic {
        delays:= [...]time.Duration{5*time.Second,15*time.Second,30*time.Second}
        if c.recoverable||c.transportFailedAt.IsZero()||c.automaticRetries>=len(delays){return 409}
        if now.Sub(c.transportFailedAt)<delays[c.automaticRetries]{return 429}
        c.automaticRetries++
    }else{c.automaticRetries=0}
    c.blocked=false;c.recoverable=false;c.validated=false;c.transportFailedAt=time.Time{};offlineCache[key]=c
    return 204
}
func apiHomeCamSessionRetry(w http.ResponseWriter,r *http.Request){
    q,err:=url.ParseQuery(r.URL.RawQuery)
    automatic:=len(q)==2&&len(q["automatic"])==1&&q.Get("automatic")=="1"
    if err!=nil||r.Method!=http.MethodPost||r.ContentLength!=0||(len(q)!=1&&!automatic)||len(q["src"])!=1||r.URL.RawPath!=""||!app.IsHomeCamRegistrationStream(q.Get("src")){http.Error(w,"invalid local retry",400);return}
    name:=q.Get("src");stream:=streams.Get(name)
    if stream==nil{http.Error(w,"camera unavailable",404);return}
    sources:=stream.Sources()
    if len(sources)!=1{http.Error(w,"camera unavailable",404);return}
    u,err:=url.Parse(sources[0])
    if err!=nil||!localCamera(u)||!cameraStreamMatches(name,u){http.Error(w,"camera unavailable",404);return}
    w.WriteHeader(retryLocalSessionMode(u,time.Now(),automatic))
}

func sessionFailure(err error)(string,string){
    if err==nil{return "none","none"}
    stage:="other"
    for _,v:=range []struct{e error;s string}{
        {miss.ErrHomeCamAuthRejected,"auth-rejected"},
        {miss.ErrHomeCamAuthUnknown,"auth-unknown"},
        {miss.ErrHomeCamAuthWrite,"auth-write"},
        {miss.ErrHomeCamAuthRead,"auth-read"},
        {miss.ErrHomeCamKeyMaterial,"key-material"},
        {miss.ErrHomeCamTransport,"transport"},
        {miss.ErrHomeCamMediaStart,"media-start"},
        {miss.ErrHomeCamMediaProbe,"media-probe"},
    }{if errors.Is(err,v.e){stage=v.s;break}}
    var ne net.Error
    if errors.As(err,&ne)&&ne.Timeout(){return stage,"timeout"}
    if errors.Is(err,io.EOF)||errors.Is(err,io.ErrUnexpectedEOF){return stage,"eof"}
    if errors.As(err,&ne){return stage,"network"}
    return stage,"other"
}

// Only typed transport or authentication I/O errors may use the existing
// bounded local retry budget. Unknown/rejected auth, key material and media
// probe failures do not acquire transport retry eligibility from this helper.
func localTransportFailure(stage,kind string)bool{
    return stage=="transport"||((stage=="auth-read"||stage=="auth-write")&&(kind=="network"||kind=="timeout"||kind=="eof"))
}
