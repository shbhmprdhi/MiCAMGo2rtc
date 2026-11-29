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

func TestHomeCamMotorProtocolFields(t *testing.T){
    p,s,m:=homeCamProtocolFields("cs2+tcp","192.168.1.2:32108","chuangmi.camera.046c04")
    if p!="cs2+tcp"||s!="private"||m!="chuangmi.camera.046c04"{t.Fatal("valid metadata lost")}
    p,s,m=homeCamProtocolFields("secret","xiaomi://token","secret?did=123")
    if p!="other"||s!="unknown"||m!="unknown"{t.Fatal("untrusted metadata escaped")}
    p,s,m=homeCamProtocolFields("tutk+udp","127.0.0.1:1234","isa.camera.df3")
    if p!="tutk+udp"||s!="loopback"||m!="isa.camera.df3"{t.Fatal("classification failed")}
}
