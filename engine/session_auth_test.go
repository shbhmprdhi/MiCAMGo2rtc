package miss
import "testing"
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
