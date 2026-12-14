package xiaomi

import (
    "net/url"
    "context"
    "net"
    "io"
    "os"
    "errors"
    "github.com/AlexxIT/go2rtc/pkg/core"
    "github.com/AlexxIT/go2rtc/pkg/xiaomi/miss"
    "strings"
    "testing"
    "time"
)

func TestHomeCamOffline(t *testing.T) {
    u,_:=url.Parse("xiaomi://123:i2@192.168.1.9?did=1&model=test.camera.one&subtype=hd")
    if _,err:=offlineSource(u);err==nil { t.Fatal("unprepared source allowed") }
    calls:=0
    err:=prepareOffline(u,func(v *url.URL)(string,error){
        calls++
        q:=v.Query();q.Set("vendor","cs2");q.Set("client_private","synthetic");v.RawQuery=q.Encode()
        return v.String(),nil
    })
    if err!=nil {t.Fatal(err)}
    for _,quality:=range []string{"hd","sd"} {
        q:=u.Query();q.Set("subtype",quality);u.RawQuery=q.Encode()
        got,err:=offlineSource(u)
        if err!=nil || !strings.Contains(got,"subtype="+quality) || !strings.Contains(got,"client_private=synthetic") { t.Fatal("cached source not reused") }
    }
    if calls!=1 {t.Fatal("offline playback called resolver")}
    for _,raw:=range []string{"xiaomi://123:i2@8.8.8.8?did=1&model=x","xiaomi://123:i2@camera.local?did=1&model=x","xiaomi://123:i2@192.168.1.9:10001?did=1&model=x","xiaomi://123:i2@127.0.0.1?did=1&model=x"} {
        v,_:=url.Parse(raw)
        if localCamera(v) {t.Fatal("unsafe address accepted")}
        if _,err:=offlineSource(v);err==nil {t.Fatal("unsafe source allowed")}
    }
    offlineMu.Lock();c:=offlineCache[offlineKey(u)];c.expires=time.Now().Add(-time.Second);offlineCache[offlineKey(u)]=c;offlineMu.Unlock()
    if _,err:=offlineSource(u);err==nil {t.Fatal("expired credentials allowed")}
}

func TestHomeCamOfflineIndependentSessions(t *testing.T) {
    offlineMu.Lock(); offlineCache=map[string]preparedCamera{}; offlineMu.Unlock()
    defer func(){offlineMu.Lock();offlineCache=map[string]preparedCamera{};offlineMu.Unlock()}()
    a,_:=url.Parse("xiaomi://123:i2@192.168.1.9?did=one&model=test.camera.one&subtype=hd")
    b,_:=url.Parse("xiaomi://123:i2@192.168.1.10?did=two&model=test.camera.two&subtype=sd")
    resolve:=func(v *url.URL)(string,error){q:=v.Query();q.Set("client_private",q.Get("did"));v.RawQuery=q.Encode();return v.String(),nil}
    for _,u:=range []*url.URL{a,b,a} {if err:=prepareOffline(u,resolve);err!=nil{t.Fatal(err)}}
    for _,u:=range []*url.URL{a,b} {
        got,err:=offlineSource(u)
        if err!=nil||!strings.Contains(got,"client_private="+u.Query().Get("did")){t.Fatal("camera session lost or crossed")}
    }
    offlineMu.Lock();c:=offlineCache[offlineKey(a)];c.expires=time.Now().Add(-time.Second);offlineCache[offlineKey(a)]=c;offlineMu.Unlock()
    if _,err:=offlineSource(a);err==nil{t.Fatal("expired camera accepted")}
    if _,err:=offlineSource(b);err!=nil{t.Fatal("other camera session lost")}
}

func TestHomeCamOfflineRestore(t *testing.T) {
    offlineMu.Lock();offlineCache=map[string]preparedCamera{};offlineMu.Unlock()
    defer func(){offlineMu.Lock();offlineCache=map[string]preparedCamera{};offlineMu.Unlock()}()
    u,_:=url.Parse("xiaomi://123:i2@192.168.1.9?did=one&model=test.camera.one&subtype=hd")
    id:=cameraID(u);now:=time.Now()
    var saved savedSession
    err:=prepareOfflinePersist(u,func(v *url.URL)(string,error){
        q:=v.Query();q.Set("client_private","synthetic");v.RawQuery=q.Encode();return v.String(),nil
    },func(key string,s savedSession)error{if key!=id{t.Fatal("wrong identity")};saved=s;return nil})
    if err!=nil{t.Fatal(err)}
    offlineMu.Lock();offlineCache=map[string]preparedCamera{};offlineMu.Unlock()
    registered:=map[string][]string{"hc_"+id+"_hd":{u.String()}}
    restoreOfflineSessions(map[string]savedSession{id:saved},registered,now)
    if got,e:=offlineSource(u);e!=nil||!strings.Contains(got,"synthetic"){t.Fatal("restore failed")}
    offlineMu.Lock();offlineCache=map[string]preparedCamera{};offlineMu.Unlock()
    saved.Expires=now.Add(-time.Minute).Unix()
    restoreOfflineSessions(map[string]savedSession{id:saved},registered,now)
    if _,e:=offlineSource(u);e==nil{t.Fatal("expired session restored")}
    saved.Expires=now.Add(10*time.Minute).Unix()
    saved.Source=strings.Replace(saved.Source,"192.168.1.9","192.168.1.8",1)
    restoreOfflineSessions(map[string]savedSession{id:saved},registered,now)
    if _,e:=offlineSource(u);e==nil{t.Fatal("cross-address session restored")}
}

func TestHomeCamOfflineStaleReuse(t *testing.T){
    offlineMu.Lock();offlineCache=map[string]preparedCamera{};offlineMu.Unlock()
    defer func(){offlineMu.Lock();offlineCache=map[string]preparedCamera{};offlineMu.Unlock()}()
    u,_:=url.Parse("xiaomi://123:i2@192.168.1.9?did=one&model=test.camera.one&subtype=sd")
    id:=cameraID(u);now:=time.Now().Truncate(time.Second)
    v,_:=url.Parse(offlineKey(u));q:=v.Query();q.Set("vendor","cs2");q.Set("client_private","synthetic");v.RawQuery=q.Encode()
    issued:=now.Add(-26*time.Hour)
    old:=savedSession{Source:v.String(),Expires:issued.Add(time.Hour).Unix()}
    registered:=map[string][]string{"hc_"+id+"_hd":{u.String()}}
    restoreOfflineSessions(map[string]savedSession{id:old},registered,now)
    raw,err:=offlineSource(u);if err!=nil{t.Fatal("old record not restored")}
    calls:=0;writes:=0
    network:=func(string)(core.Producer,error){calls++;return nil,errors.New("timeout")}
    persist:=func(key string,value any)error{if key!=id{t.Fatal("wrong identity")};writes++;return nil}
    if _,err=dialCached(u,raw,network,persist);err==nil{t.Fatal("network failure hidden")}
    if localSessionStatus(u,now)!="unreachable"||writes!=0{t.Fatal("network failure invalidated credentials")}
    if _,err=dialCached(u,raw,network,persist);err==nil||calls!=1{t.Fatal("stale fallback redial")}
    if retryLocalSession(u,now)!=429{t.Fatal("retry not throttled")}
    if retryLocalSession(u,now.Add(time.Minute))!=204{t.Fatal("explicit local retry unavailable")}
    var accepted savedSession
    success:=func(string)(core.Producer,error){calls++;return nil,nil}
    if _,err=dialCached(u,raw,success,func(_ string,value any)error{accepted=value.(savedSession);return nil});err!=nil{t.Fatal(err)}
    if accepted.Issued!=issued.Unix()||accepted.Expires!=issued.Add(sessionLifetime).Unix()||accepted.LastAccepted<now.Unix(){t.Fatal("age reset or no success timestamp")}
    if localSessionStatus(u,now)!="ready"{t.Fatal("accepted stale not ready")}
    if _,err=dialCached(u,raw,success,persist);err!=nil{t.Fatal("accepted stale reconnect blocked")}
    reject:=func(string)(core.Producer,error){calls++;return nil,miss.ErrHomeCamAuthRejected}
    if _,err=dialCached(u,raw,reject,func(_ string,value any)error{if value!=nil{t.Fatal("rejected material persisted")};writes++;return nil});!errors.Is(err,miss.ErrHomeCamAuthRejected){t.Fatal("auth rejection lost")}
    if localSessionStatus(u,now)!="rejected"||writes!=1{t.Fatal("rejection not invalidated")}
    if _,err=offlineSource(u);err==nil{t.Fatal("rejected source accessible")}
    if _,err=dialCached(u,raw,success,persist);err==nil||calls!=4{t.Fatal("rejected credential retried")}
    if _,ok:=decodeSavedSession(old,u,issued.Add(sessionLifetime));ok{t.Fatal("hard retention bypass")}
    future:=old;future.Expires=now.Add(2*time.Hour).Unix()
    if _,ok:=decodeSavedSession(future,u,now);ok{t.Fatal("future issuance accepted")}
    wrong,_:=url.Parse("xiaomi://123:i2@192.168.1.8?did=one&model=test.camera.one")
    if _,ok:=decodeSavedSession(old,wrong,now);ok{t.Fatal("identity mismatch")}
}

func TestHomeCamOfflineFailureStage(t *testing.T){
    if stage,kind:=sessionFailure(errors.Join(miss.ErrHomeCamAuthRead,errors.New("private error")));stage!="auth-read"||kind!="other"{t.Fatal("auth read classification")}
    if stage,_:=sessionFailure(miss.ErrHomeCamAuthUnknown);stage!="auth-unknown"{t.Fatal("unknown auth classification")}
    if stage,_:=sessionFailure(miss.ErrHomeCamAuthRejected);stage!="auth-rejected"{t.Fatal("explicit rejection classification")}
    if stage,kind:=sessionFailure(nil);stage!="none"||kind!="none"{t.Fatal("success classification")}
}

func TestHomeCamOfflineUnknownAuthRecovery(t *testing.T) {
    offlineMu.Lock();offlineCache=map[string]preparedCamera{};offlineMu.Unlock()
    defer func(){offlineMu.Lock();offlineCache=map[string]preparedCamera{};offlineMu.Unlock()}()
    u,_:=url.Parse("xiaomi://123:i2@192.168.1.9?did=one&model=test.camera.one&subtype=sd")
    v,_:=url.Parse(offlineKey(u));q:=v.Query();q.Set("vendor","cs2");v.RawQuery=q.Encode()
    now:=time.Now().Truncate(time.Second)
    for _,tc:=range []struct{age time.Duration;err error;want string}{{20*time.Minute,miss.ErrHomeCamAuthUnknown,"auth-unknown"},{time.Minute,miss.ErrHomeCamAuthUnknown,"unreachable"},{2*time.Hour,miss.ErrHomeCamTransport,"unreachable"},{time.Minute,miss.ErrHomeCamTransport,"unreachable"}} {
        issued:=now.Add(-tc.age)
        offlineMu.Lock();offlineCache[offlineKey(u)]=preparedCamera{source:v.String(),issued:issued,expires:issued.Add(sessionLifetime)};offlineMu.Unlock()
        raw,err:=offlineSource(u);if err!=nil{t.Fatal(err)}
        calls:=0
        dial:=func(string)(core.Producer,error){calls++;return nil,tc.err}
        persist:=func(string,any)error{t.Fatal("ambiguous auth deleted or rewrote stored key");return nil}
        if _,err=dialCached(u,raw,dial,persist);err==nil{t.Fatal("failure hidden")}
        if got:=localSessionStatus(u,now);got!=tc.want{t.Fatalf("got %s want %s",got,tc.want)}
        if _,err=dialCached(u,raw,dial,persist);err==nil||calls!=1{t.Fatal("blocked key retried")}
    }
}

func TestHomeCamOfflineDialAdmission(t *testing.T) {
    offlineMu.Lock();offlineCache=map[string]preparedCamera{};offlineMu.Unlock()
    defer func(){offlineMu.Lock();offlineCache=map[string]preparedCamera{};offlineMu.Unlock()}()
    a,_:=url.Parse("xiaomi://123:i2@192.168.1.9?did=one&model=test.camera.one&subtype=sd")
    alias,_:=url.Parse("xiaomi://123:i2@192.168.1.9?did=one&model=test.camera.one&subtype=3")
    b,_:=url.Parse("xiaomi://123:i2@192.168.1.10?did=two&model=test.camera.two&subtype=sd")
    resolver:=func(v *url.URL)(string,error){q:=v.Query();q.Set("vendor","cs2");q.Set("client_private","synthetic");v.RawQuery=q.Encode();return v.String(),nil}
    for _,u:=range []*url.URL{a,b}{if err:=prepareOffline(u,resolver);err!=nil{t.Fatal(err)}}
    rawA,_:=offlineSource(a);rawAlias,_:=offlineSource(alias);rawB,_:=offlineSource(b)
    entered:=make(chan struct{});release:=make(chan struct{});finished:=make(chan error,1)
    done:=false
    defer func(){select{case <-release:default:close(release)};if !done {select{case <-finished:case <-time.After(time.Second):}}}()
    go func(){_,err:=dialCached(a,rawA,func(string)(core.Producer,error){close(entered);<-release;return nil,nil},nil);finished<-err}()
    select{case <-entered:case <-time.After(time.Second):t.Fatal("first dial did not enter")}
    if got:=localSessionStatus(alias,time.Now());got!="checking"{t.Fatalf("alias status %s",got)}
    if _,err:=dialCached(alias,rawAlias,func(string)(core.Producer,error){t.Fatal("overlapping alias dial admitted");return nil,nil},nil);err==nil{t.Fatal("busy dial accepted")}
    if _,err:=dialCached(b,rawB,func(string)(core.Producer,error){return nil,nil},nil);err!=nil{t.Fatal("other camera blocked")}
    close(release)
    select{case err:=<-finished:done=true;if err!=nil{t.Fatal(err)};case <-time.After(time.Second):t.Fatal("dial did not finish")}
    if _,err:=dialCached(alias,rawAlias,func(string)(core.Producer,error){return nil,nil},nil);err!=nil{t.Fatal("alias did not resume")}
}

func TestHomeCamAutomaticTransportRecovery(t *testing.T){
    offlineMu.Lock();offlineCache=map[string]preparedCamera{};offlineMu.Unlock()
    defer func(){offlineMu.Lock();offlineCache=map[string]preparedCamera{};offlineMu.Unlock()}()
    u,_:=url.Parse("xiaomi://123:i2@192.168.1.9?did=one&model=test.camera.one&subtype=sd")
    resolve:=func(v *url.URL)(string,error){q:=v.Query();q.Set("vendor","cs2");v.RawQuery=q.Encode();return v.String(),nil}
    if err:=prepareOffline(u,resolve);err!=nil{t.Fatal(err)}
    key:=offlineKey(u)
    dialFailure:=func(failure error){
        raw,err:=offlineSource(u);if err!=nil{t.Fatal(err)}
        if _,err=dialCached(u,raw,func(string)(core.Producer,error){return nil,failure},nil);err==nil{t.Fatal("failure hidden")}
    }
    for _,delay:=range []time.Duration{5*time.Second,15*time.Second,30*time.Second}{
        dialFailure(miss.ErrHomeCamTransport)
        offlineMu.RLock();failed:=offlineCache[key].transportFailedAt;offlineMu.RUnlock()
        if failed.IsZero(){t.Fatal("typed transport not recorded")}
        if retryLocalSessionMode(u,failed.Add(delay-time.Millisecond),true)!=429{t.Fatal("automatic backoff bypass")}
        if retryLocalSessionMode(u,failed.Add(delay),true)!=204{t.Fatal("automatic transport retry refused")}
        if retryLocalSessionMode(u,failed.Add(delay),true)!=409{t.Fatal("duplicate automatic retry")}
    }
    dialFailure(miss.ErrHomeCamTransport)
    if retryLocalSessionMode(u,time.Now().Add(time.Minute),true)!=409{t.Fatal("automatic budget bypass")}
    if retryLocalSession(u,time.Now().Add(time.Minute))!=204{t.Fatal("explicit retry disabled")}
    dialFailure(miss.ErrHomeCamAuthUnknown)
    if retryLocalSessionMode(u,time.Now().Add(time.Minute),true)!=409{t.Fatal("unknown auth admitted to automatic transport recovery")}
}

func TestHomeCamOfflineAuthIORecovery(t *testing.T){
    offlineMu.Lock();offlineCache=map[string]preparedCamera{};offlineMu.Unlock()
    defer func(){offlineMu.Lock();offlineCache=map[string]preparedCamera{};offlineMu.Unlock()}()
    u,_:=url.Parse("xiaomi://123:i2@192.168.1.9?did=one&model=test.camera.one&subtype=sd")
    v,_:=url.Parse(offlineKey(u));q:=v.Query();q.Set("vendor","cs2");v.RawQuery=q.Encode()
    for _,age:=range []time.Duration{time.Minute,207*time.Minute}{
        for _,validated:=range []bool{false,true}{
            for _,stage:=range []error{miss.ErrHomeCamAuthRead,miss.ErrHomeCamAuthWrite}{
                for _,cause:=range []error{&net.OpError{Op:"read",Net:"tcp",Err:errors.New("synthetic")},os.ErrDeadlineExceeded,io.EOF}{
                    now:=time.Now();issued:=now.Add(-age)
                    offlineMu.Lock();offlineCache[offlineKey(u)]=preparedCamera{source:v.String(),issued:issued,expires:issued.Add(sessionLifetime),validated:validated,lastAccepted:now};offlineMu.Unlock()
                    raw,err:=offlineSource(u);if err!=nil{t.Fatal(err)}
                    calls:=0
                    persist:=func(string,any)error{t.Fatal("I/O failure rewrote credentials");return nil}
                    dial:=func(string)(core.Producer,error){calls++;return nil,errors.Join(stage,cause)}
                    if _,err=dialCached(u,raw,dial,persist);err==nil{t.Fatal("failure hidden")}
                    if localSessionStatus(u,now)!="unreachable"{t.Fatal("I/O failure not locally blocked")}
                    offlineMu.RLock();c:=offlineCache[offlineKey(u)];offlineMu.RUnlock()
                    if c.recoverable||c.rejected||c.transportFailedAt.IsZero()||!c.issued.Equal(issued)||c.source!=v.String(){t.Fatal("I/O recovery changed credential identity or cloud eligibility")}
                    if retryLocalSessionMode(u,c.transportFailedAt.Add(time.Second),true)!=429{t.Fatal("retry too early")}
                    if retryLocalSessionMode(u,c.transportFailedAt.Add(6*time.Second),true)!=204{t.Fatal("bounded retry unavailable")}
                    if _,err=dialCached(u,raw,dial,persist);err==nil||calls!=2{t.Fatal("retry failure hidden")}
                    offlineMu.RLock();c=offlineCache[offlineKey(u)];offlineMu.RUnlock()
                    if retryLocalSessionMode(u,c.transportFailedAt.Add(6*time.Second),true)!=429||retryLocalSessionMode(u,c.transportFailedAt.Add(16*time.Second),true)!=204{t.Fatal("second retry budget")}
                    _,_=dialCached(u,raw,dial,persist)
                    offlineMu.RLock();c=offlineCache[offlineKey(u)];offlineMu.RUnlock()
                    if retryLocalSessionMode(u,c.transportFailedAt.Add(16*time.Second),true)!=429||retryLocalSessionMode(u,c.transportFailedAt.Add(31*time.Second),true)!=204{t.Fatal("third retry budget")}
                    _,_=dialCached(u,raw,dial,persist)
                    if retryLocalSessionMode(u,time.Now().Add(time.Minute),true)!=409{t.Fatal("retry budget exceeded")}
                }
            }
        }
    }
    for _,stage:=range []string{"auth-unknown","auth-rejected","key-material","media-probe","media-start","other"}{if localTransportFailure(stage,"network"){t.Fatal("unsafe retry eligibility",stage)}}
    if localTransportFailure("auth-read","other")||localTransportFailure("auth-write","other"){t.Fatal("unclassified auth I/O admitted")}
}

type archiveObservedFake struct{core.Connection}
func(f *archiveObservedFake) Start()error{return nil}
type archiveCloseFake struct{err error}
func(f archiveCloseFake) Close()error{return f.err}
func TestHomeCamOfflineArchiveLiveLifetime(t *testing.T){
    var gate miss.HomeCamArchiveGate
    ctx:=context.Background()
    f:=&archiveObservedFake{Connection:core.Connection{Transport:archiveCloseFake{}}}
    p,err:=homeCamLiveDial(&gate,"synthetic",func(string)(core.Producer,error){return f,nil})
    if err!=nil||p!=f{t.Fatal("producer wrapped or failed")}
    if _,release,e:=gate.TryArchive(ctx);e==nil{release();t.Fatal("active producer admitted archive")}
    if err=p.Stop();err!=nil{t.Fatal(err)}
    if _,release,e:=gate.TryArchive(ctx);e!=nil{t.Fatal("closed producer blocked archive",e)}else{release()}
    if err=p.Stop();err!=nil{t.Fatal(err)}
    // Unknown close must block archive but never prevent future live work.
    bad:=&archiveObservedFake{Connection:core.Connection{Transport:archiveCloseFake{err:errors.New("synthetic close")}}}
    p,err=homeCamLiveDial(&gate,"synthetic",func(string)(core.Producer,error){return bad,nil})
    if err!=nil||p.Stop()==nil{t.Fatal("close result changed")}
    if _,release,e:=gate.TryArchive(ctx);e==nil{release();t.Fatal("unknown close admitted archive")}
    if gate.ArchiveBlockReason()!="live-close-error"{t.Fatal("missing close reason")}
    p,err=homeCamLiveDial(&gate,"synthetic",func(string)(core.Producer,error){return f,nil})
    if err!=nil||p==nil{t.Fatal("unknown close blocked live")}
    _=p.Stop()
}
func TestHomeCamOfflineArchiveFailedDial(t *testing.T){
    var gate miss.HomeCamArchiveGate
    ctx:=context.Background()
    _,err:=homeCamLiveDial(&gate,"synthetic",func(string)(core.Producer,error){return nil,miss.ErrHomeCamKeyMaterial})
    if !errors.Is(err,miss.ErrHomeCamKeyMaterial){t.Fatal("key error changed")}
    if _,release,e:=gate.TryArchive(ctx);e!=nil{t.Fatal("pre-dial failure blocked archive")}else{release()}
    _,err=homeCamLiveDial(&gate,"synthetic",func(string)(core.Producer,error){return nil,miss.ErrHomeCamAuthUnknown})
    if !errors.Is(err,miss.ErrHomeCamAuthUnknown){t.Fatal("auth error changed")}
    if _,release,e:=gate.TryArchive(ctx);e==nil{release();t.Fatal("unproven failed dial admitted archive")}
    if gate.ArchiveBlockReason()!="failed-dial-auth-unknown"{t.Fatal("missing failed dial reason")}
}
