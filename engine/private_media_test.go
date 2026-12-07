package xiaomi
import("net/http/httptest";"testing")
func TestHomeCamPrivateMedia(t *testing.T){
    for _,path:=range []string{"","?src=other","?src=homecam_hd&extra=1","?src=homecam_hd&src=homecam_sd"}{
        w:=httptest.NewRecorder();apiHomeCamNative(w,httptest.NewRequest("GET","/api/homecam/native"+path,nil));if w.Code!=400{t.Fatal("invalid native request")}
        w=httptest.NewRecorder();apiHomeCamWarm(w,httptest.NewRequest("POST","/api/homecam/warm"+path,nil));if w.Code!=400{t.Fatal("invalid warm request")}
    }
}

func TestHomeCamPrivateMediaMemory(t *testing.T){
    for _,tc:=range []struct{method,path string;want int}{{"GET","/api/homecam/benchmark-memory",200},{"POST","/api/homecam/benchmark-memory",400},{"GET","/api/homecam/benchmark-memory?src=other",400}}{
        w:=httptest.NewRecorder();apiHomeCamBenchmarkMemory(w,httptest.NewRequest(tc.method,tc.path,nil))
        if w.Code!=tc.want{t.Fatalf("unexpected memory status %d",w.Code)}
    }
}

func TestHomeCamPrivateMediaProcMemory(t *testing.T){
    data:="Rss: 14000 kB\nPss: 9000 kB\nPss_Anon: 7000 kB\n"
    for _,tc:=range []struct{data,key string;want int64}{
        {data,"Pss",9000},{data,"Rss",14000},{data,"VmRSS",-1},
        {"VmRSS: 17000 kB\n","VmRSS",17000},{"Pss_Anon: 5 kB","Pss",-1},
        {"Pss: -1 kB","Pss",-1},{"Pss: 0 kB","Pss",-1},
        {"Pss: 1 MB","Pss",-1},{"Pss: 999999999999999999999 kB","Pss",-1},
        {"Pss: 5 kB secret","Pss",-1},
    }{if got:=procMemoryField(tc.data,tc.key);got!=tc.want{t.Fatalf("%s: %d want %d",tc.key,got,tc.want)}}
}
