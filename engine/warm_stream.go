package streams

import (
    "errors"
    "sync"
    "github.com/AlexxIT/go2rtc/pkg/core"
    "github.com/pion/rtp"
)

func (s *Stream) HomeCamHold() (func(),error) {
    if !s.mu.TryLock(){return nil,errors.New("stream busy")}
    defer s.mu.Unlock()
    if len(s.consumers)==0||len(s.producers)!=1{return nil,errors.New("stream inactive")}
    p:=s.producers[0]
    if !p.mu.TryLock(){return nil,errors.New("producer busy")}
    defer p.mu.Unlock()
    if p.state!=stateStart{return nil,errors.New("producer inactive")}
    for _,r:=range p.receivers {
        if core.GetKind(r.Codec.Name)!=core.KindVideo{continue}
        sender:=core.NewSender(r.Media,r.Codec)
        sender.Handler=func(*rtp.Packet){}
        sender.HandleRTP(r)
        var once sync.Once
        return func(){once.Do(func(){sender.Close();s.stopProducers()})},nil
    }
    return nil,errors.New("video not active")
}
