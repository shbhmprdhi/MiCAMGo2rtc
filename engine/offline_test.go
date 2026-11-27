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
