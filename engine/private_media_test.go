package xiaomi
import("net/http/httptest";"testing")
func TestHomeCamPrivateMedia(t *testing.T){
    for _,path:=range []string{"","?src=other","?src=homecam_hd&extra=1","?src=homecam_hd&src=homecam_sd"}{
        w:=httptest.NewRecorder();apiHomeCamNative(w,httptest.NewRequest("GET","/api/homecam/native"+path,nil));if w.Code!=400{t.Fatal("invalid native request")}
        w=httptest.NewRecorder();apiHomeCamWarm(w,httptest.NewRequest("POST","/api/homecam/warm"+path,nil));if w.Code!=400{t.Fatal("invalid warm request")}
    }
}
