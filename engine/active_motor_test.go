package streams

import (
    "errors"
    "testing"
)
func TestHomeCamMotorInactive(t *testing.T) {
    s:=NewStream("xiaomi://example")
    if err:=s.HomeCamMotor(1);!errors.Is(err,ErrHomeCamMotorInactive){t.Fatal("inactive producer must not dial")}
    if err:=s.HomeCamMotor(5);!errors.Is(err,ErrHomeCamMotorUnsupported){t.Fatal("invalid operation accepted")}
    s.mu.Lock()
    if err:=s.HomeCamMotor(1);!errors.Is(err,ErrHomeCamMotorBusy){t.Fatal("busy stream must not wait")}
    s.mu.Unlock()
}
