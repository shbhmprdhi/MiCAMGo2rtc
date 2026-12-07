package xiaomi

import (
    "net/http/httptest"
    "strings"
    "testing"
)
func TestHomeCamMotorRequest(t *testing.T){
    src:="hc_0123456789abcdef0123456789abcdef_q3"
    for direction,expected:=range map[string]int{"left":1,"right":2,"up":3,"down":4}{
        r:=httptest.NewRequest("POST","/api/homecam/motor?src="+src+"&direction="+direction,nil)
        got,op,ok:=validMotorRequest(r)
        if !ok||got!=src||op!=expected{t.Fatal("valid direction rejected")}
    }
    for _,query:=range []string{"src=other&direction=left","src="+src+"&direction=stop","src="+src+"&direction=left&direction=right","src="+src+"&direction=up&extra=1","src=xiaomi%3A%2F%2Fsecret&direction=up"}{
        if _,_,ok:=validMotorRequest(httptest.NewRequest("POST","/api/homecam/motor?"+query,nil));ok{t.Fatal("invalid query accepted")}
    }
    if _,_,ok:=validMotorRequest(httptest.NewRequest("GET","/api/homecam/motor?src="+src+"&direction=up",nil));ok{t.Fatal("GET accepted")}
    if _,_,ok:=validMotorRequest(httptest.NewRequest("POST","/api/homecam/motor?src="+src+"&direction=up",strings.NewReader("raw")));ok{t.Fatal("body accepted")}
}

func TestHomeCamMotorStatusRequest(t *testing.T){
    for _,tc:=range []struct{query string;want int}{
        {"",400},
        {"src=homecam_hd&direction=left",400},
        {"src=homecam_hd&src=homecam_sd",400},
        {"src=xiaomi%3A%2F%2Fsecret",400},
        {"src=hc_0123456789abcdef0123456789abcdef_q3",404},
    }{
        w:=httptest.NewRecorder()
        apiHomeCamMotor(w,httptest.NewRequest("GET","/api/homecam/motor?"+tc.query,nil))
        if w.Code!=tc.want{t.Errorf("motor status got %d want %d",w.Code,tc.want)}
    }
}

func TestHomeCamMotorProtocolRequest(t *testing.T){
    for _,tc:=range []struct{method,query string;want int}{
        {"POST","src=homecam_hd",400},
        {"GET","",400},
        {"GET","src=homecam_hd&src=homecam_sd",400},
        {"GET","src=xiaomi%3A%2F%2Fsecret",400},
        {"GET","src=homecam_hd&extra=1",400},
        {"GET","src=homecam_hd&view=state&view=state",400},
        {"GET","src=homecam_hd&view=other",400},
        {"POST","src=homecam_hd&view=state",400},
        {"GET","src=homecam_hd&view=state&extra=1",400},
        {"GET","src=hc_0123456789abcdef0123456789abcdef_q3&view=state",404},
        {"GET","src=hc_0123456789abcdef0123456789abcdef_q3",404},
    }{
        w:=httptest.NewRecorder()
        apiHomeCamProtocol(w,httptest.NewRequest(tc.method,"/api/homecam/protocol?"+tc.query,nil))
        if w.Code!=tc.want{t.Errorf("protocol status got %d want %d",w.Code,tc.want)}
    }
}
