package miss

import("testing";"time")
func TestHomeCamProbeReplay(t *testing.T){
    now:=time.Now()
    r:=&probeReplay{}
    p:=&Packet{CodecID:codecH265,Payload:[]byte{0,0,0,1,2,1,5}}
    r.add(p,now)
    if len(r.take(now))!=0{t.Fatal("interframe retained without keyframe")}
    key:=&Packet{CodecID:codecH265,Payload:[]byte{0,0,0,1,38,1,5}}
    r.add(key,now);r.add(p,now.Add(time.Millisecond))
    key.Payload[6]=9
    got:=r.take(now.Add(2*time.Millisecond))
    if len(got)!=2||got[0].Payload[6]!=5||len(r.take(now))!=0{t.Fatal("replay not contiguous/owned/one-shot")}
    r.add(key,now)
    if len(r.take(now.Add(time.Second)))!=0{t.Fatal("stale replay")}
    r.add(key,now)
    r.add(&Packet{CodecID:codecPCMA,Payload:make([]byte,probeReplayBytes)},now)
    if len(r.take(now))!=0{t.Fatal("partial overflow replay")}
    if probeKeyframe(codecH265,[]byte{0,0,0,255,38,1}){t.Fatal("malformed keyframe")}
    if !probeKeyframe(codecH264,[]byte{0,0,0,2,0x65,0}){t.Fatal("H264 IDR")}
}
