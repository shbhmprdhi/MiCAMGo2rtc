package miss

import (
    "encoding/binary"
    "errors"
    "fmt"
)

// Experimental standard MISS single-step motor control. Reuse the existing
// producer connection; do not dial, read command replies or alter deadlines.
func homeCamMotorPayload(operation int) ([]byte,error) {
    if operation<1||operation>4 {return nil,errors.New("invalid motor operation")}
    return fmt.Appendf(binary.BigEndian.AppendUint32(nil,cmdMotorReq),`{"operation":%d}`,operation),nil
}

func (p *Producer) HomeCamMotor(operation int) error {
    if p.client==nil || p.client.model==ModelDafang || p.client.model==ModelXiaofang {
        return errors.New("motor protocol unavailable")
    }
    payload,err:=homeCamMotorPayload(operation)
    if err!=nil{return err}
    return p.client.WriteCommand(payload)
}
