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
