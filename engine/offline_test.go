package xiaomi

import (
    "net/url"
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
