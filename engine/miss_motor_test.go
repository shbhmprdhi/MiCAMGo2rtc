package miss

import (
    "encoding/binary"
    "fmt"
    "testing"
)
func TestHomeCamMotorPayload(t *testing.T) {
    for op:=1;op<=4;op++ {
        data,err:=homeCamMotorPayload(op)
        if err!=nil||binary.BigEndian.Uint32(data)!=0x112||string(data[4:])!=fmt.Sprintf(`{"operation":%d}`,op){t.Fatal("invalid motor payload")}
    }
    for _,op:=range []int{-1,0,5,100} {if _,err:=homeCamMotorPayload(op);err==nil{t.Fatal("invalid operation accepted")}}
}
