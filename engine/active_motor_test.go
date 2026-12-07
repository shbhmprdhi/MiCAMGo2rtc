package streams

import (
    "errors"
    "testing"
    "github.com/AlexxIT/go2rtc/pkg/core"
)
func TestHomeCamMotorInactive(t *testing.T) {
    s:=NewStream("xiaomi://example")
    if err:=s.HomeCamMotor(1);!errors.Is(err,ErrHomeCamMotorInactive){t.Fatal("inactive producer must not dial")}
    if err:=s.HomeCamMotor(5);!errors.Is(err,ErrHomeCamMotorUnsupported){t.Fatal("invalid operation accepted")}
    s.mu.Lock()
    if err:=s.HomeCamMotor(1);!errors.Is(err,ErrHomeCamMotorBusy){t.Fatal("busy stream must not wait")}
    s.mu.Unlock()
}

type testMotor struct {
    core.Producer
    supported bool
    calls int
}
func (m *testMotor) HomeCamMotorSupported() bool {return m.supported}
func (m *testMotor) HomeCamMotor(op int) error {m.calls++;return nil}
func TestHomeCamMotorStatus(t *testing.T){
    s:=NewStream("xiaomi://example")
    if !errors.Is(s.HomeCamMotorStatus(),ErrHomeCamMotorInactive){t.Fatal("inactive status")}
    m:=&testMotor{supported:true}
    s.producers[0].conn=m;s.producers[0].state=stateStart
    s.consumers=[]core.Consumer{nil}
    if err:=s.HomeCamMotorStatus();err!=nil||m.calls!=0{t.Fatal("status sent movement")}
    if err:=s.HomeCamMotor(1);err!=nil||m.calls!=1{t.Fatal("movement not sent once")}
    m.supported=false
    if !errors.Is(s.HomeCamMotorStatus(),ErrHomeCamMotorUnsupported){t.Fatal("unsupported status")}
    if !errors.Is(s.HomeCamMotor(1),ErrHomeCamMotorUnsupported)||m.calls!=1{t.Fatal("unsupported motor moved")}
}

func TestHomeCamMotorProtocolInactive(t *testing.T){
    s:=NewStream("test")
    if _,_,_,err:=s.HomeCamProtocolInfo();err!=ErrHomeCamMotorInactive{t.Fatal("inactive producer must not dial")}
}

type testProtocol struct{core.Producer}
func(*testProtocol)HomeCamProtocolInfo()(string,string,string){return "cs2+udp","private","chuangmi.camera.046c04"}
func TestHomeCamMotorProtocolActive(t *testing.T){
    s:=NewStream("test")
    s.producers[0].conn=&testProtocol{}
    s.producers[0].state=stateStart
    s.consumers=[]core.Consumer{nil}
    p,scope,m,err:=s.HomeCamProtocolInfo()
    if err!=nil||p!="cs2+udp"||scope!="private"||m!="chuangmi.camera.046c04"{t.Fatal("active metadata missing")}
    s.producers[0].mu.Lock()
    _,_,_,err=s.HomeCamProtocolInfo()
    s.producers[0].mu.Unlock()
    if err!=ErrHomeCamMotorBusy{t.Fatal("busy producer should not wait")}
}

func TestHomeCamMotorProducerState(t *testing.T){
    s:=NewStream("test")
    if s.HomeCamProducerState()!="idle"{t.Fatal("new stream not idle")}
    s.pending.Add(1);if s.HomeCamProducerState()!="busy"{t.Fatal("pending falsely idle")};s.pending.Add(-1)
    s.mu.Lock();if s.HomeCamProducerState()!="busy"{t.Fatal("stream lock")};s.mu.Unlock()
    p:=s.producers[0];p.mu.Lock();if s.HomeCamProducerState()!="busy"{t.Fatal("producer lock")};p.mu.Unlock()
    p.state=stateMedias;p.conn=&testProtocol{};if s.HomeCamProducerState()!="retained"{t.Fatal("dialed producer falsely idle")}
    p.state=stateStart;if s.HomeCamProducerState()!="retained"{t.Fatal("active producer without consumer falsely idle")}
    p.state=stateNone;p.conn=nil;s.consumers=[]core.Consumer{nil};if s.HomeCamProducerState()!="retained"{t.Fatal("consumer retained")}
    s.consumers=nil;p.receivers=[]*core.Receiver{nil};if s.HomeCamProducerState()!="retained"{t.Fatal("tracks retained")}
    p.receivers=nil;if s.HomeCamProducerState()!="idle"{t.Fatal("local release not visible")}
    p.state=stateExternal;if s.HomeCamProducerState()!="unknown"{t.Fatal("external producer")}
    if NewStream([]string{"a","b"}).HomeCamProducerState()!="unknown"{t.Fatal("multiple producers")}
}
