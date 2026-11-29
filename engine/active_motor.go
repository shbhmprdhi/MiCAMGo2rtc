package streams

import "errors"

var (
    ErrHomeCamMotorBusy=errors.New("camera busy")
    ErrHomeCamMotorInactive=errors.New("camera stream inactive")
    ErrHomeCamMotorUnsupported=errors.New("motor unavailable")
)

// Never start a producer for motor control. A try-lock avoids waiting behind
// connection establishment/reconnect, and holds the same producer lifecycle
// lock as stop/reconnect during the single command write.
func (s *Stream) HomeCamMotor(operation int) error {
    if operation<1||operation>4{return ErrHomeCamMotorUnsupported}
    return s.homeCamMotor(operation)
}

// Read-only inspection of the existing connection. No command or dial.
func (s *Stream) HomeCamMotorStatus() error {return s.homeCamMotor(0)}

func (s *Stream) homeCamMotor(operation int) error {
    if !s.mu.TryLock(){return ErrHomeCamMotorBusy}
    if len(s.consumers)==0 || len(s.producers)!=1 {s.mu.Unlock();return ErrHomeCamMotorInactive}
    producer:=s.producers[0]
    if !producer.mu.TryLock(){s.mu.Unlock();return ErrHomeCamMotorBusy}
    defer producer.mu.Unlock()
    s.mu.Unlock()
    if producer.state!=stateStart||producer.conn==nil{return ErrHomeCamMotorInactive}
    motor,ok:=producer.conn.(interface{HomeCamMotor(int)error;HomeCamMotorSupported()bool})
    if !ok||!motor.HomeCamMotorSupported(){return ErrHomeCamMotorUnsupported}
    if operation==0{return nil}
    return motor.HomeCamMotor(operation)
}

// Read-only snapshot of a running producer. Same lock order as motor status.
func(s *Stream) HomeCamProtocolInfo()(string,string,string,error){
    if !s.mu.TryLock(){return "","","",ErrHomeCamMotorBusy}
    if len(s.consumers)==0||len(s.producers)!=1{s.mu.Unlock();return "","","",ErrHomeCamMotorInactive}
    producer:=s.producers[0]
    if !producer.mu.TryLock(){s.mu.Unlock();return "","","",ErrHomeCamMotorBusy}
    defer producer.mu.Unlock()
    s.mu.Unlock()
    if producer.state!=stateStart||producer.conn==nil{return "","","",ErrHomeCamMotorInactive}
    info,ok:=producer.conn.(interface{HomeCamProtocolInfo()(string,string,string)})
    if !ok{return "other","unknown","unknown",nil}
    protocol,scope,model:=info.HomeCamProtocolInfo()
    return protocol,scope,model,nil
}
