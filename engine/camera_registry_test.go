package xiaomi

import (
    "net/url"
    "testing"
    "time"
    "strings"
)

func TestHomeCamRegistryIdentity(t *testing.T) {
    a,_:=url.Parse("xiaomi://123:i2@192.168.1.9?did=one&model=test.camera.one&client_private=untrusted")
    b,_:=url.Parse("xiaomi://123:i2@192.168.1.10?did=one&model=test.camera.one")
    c,_:=url.Parse("xiaomi://123:i2@192.168.1.10?did=two&model=test.camera.one")
    if cameraID(a)!=cameraID(b)||cameraID(a)==cameraID(c){t.Fatal("unstable camera identity")}
    hd,sd:=cameraProfiles(a)
    if strings.Contains(hd,"untrusted")||!strings.Contains(hd,"subtype=hd")||!strings.Contains(sd,"subtype=sd"){t.Fatal("invalid camera profile")}
    if !cameraStreamMatches("hc_"+cameraID(a)+"_hd",a)||cameraStreamMatches("hc_"+cameraID(c)+"_hd",a){t.Fatal("camera identity crossed")}
}

func TestHomeCamRegistryQualityVariants(t *testing.T) {
    u,_:=url.Parse("xiaomi://123:i2@192.168.1.9?did=one&model=test.camera.one&subtype=hd")
    v,_:=url.Parse(u.String())
    q:=v.Query();q.Set("vendor","cs2");q.Set("client_private","secret");v.RawQuery=q.Encode()
    variants:=qualityVariants(u,v.String())
    if len(variants)!=2{t.Fatal("expected two MISS quality options")}
    for _,suffix:=range []string{"q3","qauto"}{
        name:="hc_"+cameraID(u)+"_"+suffix
        raw:=variants[name];parsed,e:=url.Parse(raw)
        if e!=nil||!cameraStreamMatches(name,parsed)||strings.Contains(raw,"secret")||strings.Contains(raw,"vendor"){t.Fatal("unsafe profile alias")}
        want:="3";if suffix=="qauto"{want="auto"}
        if parsed.Query().Get("subtype")!=want{t.Fatal("wrong quality")}
    }
    if qualityVariants(u,u.String())!=nil{t.Fatal("numeric quality allowed on legacy")}
    q.Set("did","other");v.RawQuery=q.Encode()
    if qualityVariants(u,v.String())!=nil{t.Fatal("cross-camera credentials accepted")}
}

func TestHomeCamDiagnosticSlots(t *testing.T){
    var d diagnosticSlots
    a,_:=url.Parse("xiaomi://123:i2@192.168.1.9?did=one&model=test.camera.one&subtype=sd")
    alias,_:=url.Parse("xiaomi://123:i2@192.168.1.10?did=one&model=test.camera.one&subtype=3")
    b,_:=url.Parse("xiaomi://123:i2@192.168.1.9?did=two&model=test.camera.one")
    if d.slot(cameraID(a))!=1||d.slot(cameraID(b))!=2||d.slot(cameraID(alias))!=1{t.Fatal("camera labels differ across profile or address")}
    var another diagnosticSlots
    if another.slot(cameraID(b))!=1{t.Fatal("slots should be scoped to engine generation")}
    d.slots=make(map[string]int)
    for i:=0;i<9999;i++{d.slots[strings.Repeat("x",i/100)+string(rune(100+i%100))]=i+1}
    if d.slot("overflow")!=0||d.slot(string(rune(100)))!=1{t.Fatal("slot cap or existing slot lookup")}
}

func TestHomeCamRegistryArchiveCachedSource(t *testing.T){
    now:=time.Now()
    u,_:=url.Parse("xiaomi://123:i2@192.168.1.9?did=one&model=chuangmi.camera.029b06&subtype=hd&client_private=untrusted")
    id:=cameraID(u)
    hd,sd:=cameraProfiles(u)
    key:=offlineKey(u)
    v,_:=url.Parse(key)
    q:=v.Query();q.Set("vendor","cs2");q.Set("client_private","cached");v.RawQuery=q.Encode()
    entry:=preparedCamera{source:v.String(),expires:now.Add(time.Hour)}
    cache:=map[string]preparedCamera{key:entry}
    all:=map[string][]string{"hc_"+id+"_hd":{hd},"hc_"+id+"_sd":{sd}}
    got,err:=homeCamArchiveCachedSource(id,all,cache,now)
    if err!=nil||!strings.Contains(got,"client_private=cached")||strings.Contains(got,"untrusted"){t.Fatal("cached source not resolved")}
    for _,bad:=range []string{"",hd,id+"_q3",strings.Repeat("a",32)}{
        if _,err=homeCamArchiveCachedSource(bad,all,cache,now);err==nil{t.Fatal("nonregistered identity accepted")}
    }
    for _,bad:=range []preparedCamera{
        {source:entry.source,expires:now},
        {source:entry.source,expires:entry.expires,blocked:true},
        {source:entry.source,expires:entry.expires,rejected:true},
        {source:entry.source,expires:entry.expires,checking:true},
        {source:entry.source,expires:entry.expires,recoverable:true},
        {source:strings.Replace(entry.source,"192.168.1.9","192.168.1.10",1),expires:entry.expires},
        {source:strings.Replace(entry.source,"vendor=cs2","vendor=tutk",1),expires:entry.expires},
    }{
        cache[key]=bad
        if _,err=homeCamArchiveCachedSource(id,all,cache,now);err==nil{t.Fatal("unsafe retained entry accepted")}
    }
    cache[key]=entry
    all["hc_"+id+"_sd"]=[]string{strings.Replace(sd,"192.168.1.9","192.168.1.10",1)}
    if _,err=homeCamArchiveCachedSource(id,all,cache,now);err==nil{t.Fatal("cross-address alias accepted")}
    legacy:=map[string][]string{"homecam_hd":{hd},"homecam_sd":{sd}}
    if _,err=homeCamArchiveCachedSource(id,legacy,cache,now);err!=nil{t.Fatal("legacy registration rejected")}
    legacy["hc_"+id+"_hd"]=[]string{}
    if _,err=homeCamArchiveCachedSource(id,legacy,cache,now);err==nil{t.Fatal("invalid canonical registration fell back")}
}
