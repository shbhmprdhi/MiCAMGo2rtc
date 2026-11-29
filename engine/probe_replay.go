package miss

import (
    "encoding/binary"
    "time"
    "github.com/AlexxIT/go2rtc/pkg/h264/annexb"
)

const probeReplayBytes=4*1024*1024
const probeReplayPackets=64
const probeReplayAge=750*time.Millisecond

// Same random-access NAL types as the upstream MP4 muxer, with length checks.
func probeKeyframe(codec uint32,b []byte) bool {
    for len(b)>=5 {
        n:=uint64(binary.BigEndian.Uint32(b))
        if n==0||n>uint64(len(b)-4){return false}
        var typ byte
        switch codec {
        case codecH264:
            typ=b[4]&31
            if typ==1{return false}
            if typ==5{return true}
        case codecH265:
            if n<2{return false}
            typ=(b[4]>>1)&63
            if typ==1{return false}
            if typ==19||typ==20||typ==21{return true}
        default:return false
        }
        b=b[4+int(n):]
    }
    return false
}

// Only retain a contiguous, recent run beginning at a random-access frame.
// On overflow drop the entire run; never replay an incomplete GOP.
type probeReplay struct { packets []*Packet; bytes int; began time.Time }
func (r *probeReplay) clear(){r.packets=nil;r.bytes=0;r.began=time.Time{}}
func (r *probeReplay) add(p *Packet,now time.Time){
    if p==nil{return}
    if len(p.Payload)>probeReplayBytes{r.clear();return}
    if (p.CodecID==codecH264||p.CodecID==codecH265)&&probeKeyframe(p.CodecID,annexb.EncodeToAVCC(p.Payload)){
        r.clear();r.began=now
    }
    if r.began.IsZero(){return}
    if now.Sub(r.began)>probeReplayAge||len(r.packets)>=probeReplayPackets||r.bytes+len(p.Payload)>probeReplayBytes{r.clear();return}
    copyPacket:=*p
    copyPacket.Payload=append([]byte(nil),p.Payload...)
    r.packets=append(r.packets,&copyPacket)
    r.bytes+=len(copyPacket.Payload)
}
func(r *probeReplay) take(now time.Time) []*Packet {
    if r.began.IsZero()||now.Sub(r.began)>probeReplayAge{r.clear();return nil}
    packets:=r.packets;r.clear();return packets
}
