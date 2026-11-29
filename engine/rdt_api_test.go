package xiaomi
import("net/http/httptest";"os";"path/filepath";"testing";"errors";"context")
func TestHomeCamRDTRequest(t *testing.T){
    for _,v:=range []struct{method,path string;status int}{
        {"GET","?src=homecam_hd",400},{"POST","",400},{"POST","?src=homecam_hd&src=homecam_sd",400},
        {"POST","?src=other",400},{"POST","?src=homecam_hd&cmd=1",400},
        {"POST","?src=hc_0123456789abcdef0123456789abcdef_hd",404},
    }{w:=httptest.NewRecorder();apiHomeCamRDT(w,httptest.NewRequest(v.method,"/api/homecam/rdt-test"+v.path,nil));if w.Code!=v.status{t.Fatal(v.path,w.Code)}}
}
func TestHomeCamRDTSample(t *testing.T){
    dir:=t.TempDir()
    if e:=saveRDTProbe(dir,[]byte{1,2,3});e!=nil{t.Fatal(e)}
    if e:=saveRDTProbe(dir,[]byte{4,5});e!=nil{t.Fatal(e)}
    b,e:=os.ReadFile(filepath.Join(dir,"sample.mp4"));if e!=nil||len(b)!=2||b[0]!=4{t.Fatal("sample not replaced")}
    entries,e:=os.ReadDir(dir);if e!=nil||len(entries)!=1{t.Fatal("partial file remained")}
}

func TestHomeCamRDTReason(t *testing.T){
    if rdtReason(errors.New("rdt invalid frame"))!="cs2-frame"||rdtReason(context.DeadlineExceeded)!="timeout"||rdtReason(errors.New("privateToken"))!="other"{t.Fatal("unsafe result category")}
}
