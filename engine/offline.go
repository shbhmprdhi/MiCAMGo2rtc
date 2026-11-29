package xiaomi

import (
    "errors"
    "net/http"
    "net/netip"
    "net/url"
    "sync"
    "time"

    "github.com/AlexxIT/go2rtc/internal/api"
    "github.com/AlexxIT/go2rtc/internal/app"
    "github.com/AlexxIT/go2rtc/internal/streams"
)

type preparedCamera struct {
    source string
    expires time.Time
}

var offlineMu sync.RWMutex
const maxCameraSessions = 8
const sessionLifetime = time.Hour

type savedSession struct {
    Source string `yaml:"source"`
    Expires int64 `yaml:"expires"`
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
    if !ok || time.Now().After(cached.expires) { return "", errOffline }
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
    // Keep independent, bounded, RAM-only sessions; refreshing one never evicts another.
    now:=time.Now()
    for k,v:=range offlineCache { if !now.Before(v.expires) { delete(offlineCache,k) } }
    if _,exists:=offlineCache[key]; !exists && len(offlineCache)>=maxCameraSessions {
        offlineMu.Unlock()
        return errors.New("camera session limit reached")
    }
    expires:=now.Add(sessionLifetime)
    if persist!=nil {
        if err=persist(cameraID(u),savedSession{Source:raw,Expires:expires.Unix()});err!=nil {offlineMu.Unlock();return err}
    }
    offlineCache[key]=preparedCamera{source:raw,expires:expires}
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
        _,err=offlineSource(u)
        api.ResponseJSON(w,map[string]bool{"ready":err==nil})
    case http.MethodPost:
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

// Restore only unexpired sessions for exact registered identities. No cloud call,
// no extension of lifetime, no raw source returned to the frontend.
func restoreOfflineSessions(saved map[string]savedSession, registered map[string][]string, now time.Time) {
    offlineMu.Lock()
    defer offlineMu.Unlock()
    for name,sources:=range registered {
        if len(offlineCache)>=maxCameraSessions {break}
        if !app.IsHomeCamRegistrationStream(name)||len(sources)!=1{continue}
        u,e:=url.Parse(sources[0]);if e!=nil||!localCamera(u)||!cameraStreamMatches(name,u){continue}
        entry,ok:=saved[cameraID(u)];if !ok{continue}
        expires:=time.Unix(entry.Expires,0)
        if !expires.After(now)||expires.After(now.Add(sessionLifetime)){continue}
        resolved,e:=url.Parse(entry.Source)
        if e!=nil||!localCamera(resolved)||offlineKey(resolved)!=offlineKey(u){continue}
        offlineCache[offlineKey(u)]=preparedCamera{source:entry.Source,expires:expires}
    }
}
