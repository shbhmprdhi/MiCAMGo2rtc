package miss

import (
    "encoding/binary"
    "errors"
    "fmt"
    "net"
    "regexp"
    "time"
)

// Experimental standard MISS single-step motor control. Reuse the existing
// producer connection; do not dial, read command replies or alter deadlines.
func homeCamMotorPayload(operation int) ([]byte,error) {
    if operation<1||operation>4 {return nil,errors.New("invalid motor operation")}
    return fmt.Appendf(binary.BigEndian.AppendUint32(nil,cmdMotorReq),`{"operation":%d}`,operation),nil
}

// This describes the implemented command path, not confirmed physical movement.
func (p *Producer) HomeCamMotorSupported() bool {
    return p.client!=nil && p.client.model!=ModelDafang && p.client.model!=ModelXiaofang
}
func (p *Producer) HomeCamMotor(operation int) error {
    if !p.HomeCamMotorSupported() {
        return errors.New("motor protocol unavailable")
    }
    payload,err:=homeCamMotorPayload(operation)
    if err!=nil{return err}
    return p.client.WriteCommand(payload)
}

// Read immutable connection metadata only; never read packet counters or send commands.
var homeCamModelPattern=regexp.MustCompile(`^(chuangmi|isa|xiaomi|mijia|lumi)\.camera\.[a-z0-9]{1,32}$`)
func homeCamProtocolFields(protocol,remote,model string)(string,string,string){
    switch protocol {case "cs2+tcp","cs2+udp","tutk+udp":default:protocol="other"}
    scope:="unknown"
    host,_,err:=net.SplitHostPort(remote)
    if err==nil {
        if ip:=net.ParseIP(host);ip!=nil{
            switch {case ip.IsLoopback():scope="loopback";case ip.IsPrivate():scope="private";case ip.IsLinkLocalUnicast():scope="link-local";case ip.IsGlobalUnicast():scope="public"}
        }
    }
    if !homeCamModelPattern.MatchString(model){model="unknown"}
    return protocol,scope,model
}
func(p *Producer) HomeCamProtocolInfo()(string,string,string){
    if p.client==nil{return "other","unknown","unknown"}
    return homeCamProtocolFields(p.Protocol,p.RemoteAddr,p.client.model)
}

// Preserve upstream shutdown order and return value. StopMedia's write result
// is not a remote acknowledgement. Connection.Stop's result is local only.
func homeCamStopOutcome(err error) string {
    if err!=nil{return "error"}
    return "ok"
}
func homeCamObservedStop(id uint32, stopMedia, stopConnection func()error) error {
    began:=time.Now()
    mediaErr:=stopMedia()
    mediaElapsed:=time.Since(began).Milliseconds()
    closeErr:=stopConnection()
    fmt.Printf("homecam_miss_stop %d media %s %d close %s %d ms\n",id,homeCamStopOutcome(mediaErr),mediaElapsed,homeCamStopOutcome(closeErr),time.Since(began).Milliseconds())
    return closeErr
}
func(p *Producer) homeCamReaderExited(began time.Time){
    fmt.Printf("homecam_miss_exit %d %d ms\n",p.homecamID,time.Since(began).Milliseconds())
}
