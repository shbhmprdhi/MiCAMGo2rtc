package xiaomi

import (
    "net/url"
    "testing"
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
