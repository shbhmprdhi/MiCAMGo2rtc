package streams
import "testing"
func TestHomeCamWarmInactive(t *testing.T){
    s:=NewStream("xiaomi://example")
    if release,err:=s.HomeCamHold();err==nil||release!=nil{t.Fatal("inactive stream must not dial")}
}
