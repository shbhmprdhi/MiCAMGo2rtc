package miss
import ("testing";"errors")
func TestHomeCamSessionAuth(t *testing.T){
    for _,v:=range []struct{cmd uint32;body string;want bool}{
        {cmdAuthRes,`{"result":"failed"}`,true},
        {cmdAuthRes,`{"result":"denied"}`,true},
        {cmdAuthRes,`{"result":"success"}`,false},
        {cmdAuthRes,`{"result":"unexpected"}`,false},
        {cmdAuthRes,`{"result":-1}`,false},
        {cmdAuthRes,`not JSON`,false},
        {cmdVideoStart,`{"result":"failed"}`,false},
    }{if homecamAuthRejected(v.cmd,[]byte(v.body))!=v.want{t.Fatal("incorrect auth classification")}}
}

func TestHomeCamSessionAuthObservedStop(t *testing.T){
    marker:=errors.New("private test detail")
    for _,tc:=range []struct{media,close error}{{nil,nil},{marker,nil},{nil,marker},{marker,marker}}{
        calls:=0
        err:=homeCamObservedStop(1,func()error{if calls!=0{t.Fatal("stop media order")};calls++;return tc.media},func()error{if calls!=1{t.Fatal("connection stop order")};calls++;return tc.close})
        if calls!=2||err!=tc.close{t.Fatal("stop semantics changed")}
    }
    if homeCamStopOutcome(nil)!="ok"||homeCamStopOutcome(marker)!="error"{t.Fatal("unsafe classification")}
}
