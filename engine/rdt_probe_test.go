package miss
import("encoding/binary";"testing";"time")
func TestHomeCamRDTIndex(t *testing.T){
    now:=time.Unix(1800000000,0)
    b:=make([]byte,4)
    for _,v:=range [][2]uint32{{1799999500,60},{1799999600,316},{1799999600,60},{1,60},{1799999900,60}}{
        b=binary.LittleEndian.AppendUint32(b,v[0]);b=binary.LittleEndian.AppendUint32(b,v[1])
    }
    clips,e:=parseHomeCamRDTIndex(b,now)
    if e!=nil||len(clips)!=3||clips[1].Duration!=60{t.Fatal("index parse")}
    c,ok:=HomeCamRDTCompleted(clips,now)
    if !ok||c.Start!=1799999600{t.Fatal("completed clip selection")}
    if _,e=parseHomeCamRDTIndex(b[:len(b)-1],now);e==nil{t.Fatal("partial index accepted")}
}
func rdtTestBox(typ string,p []byte)[]byte{
    b:=binary.BigEndian.AppendUint32(nil,uint32(8+len(p)))
    b=append(b,typ...);return append(b,p...)
}
func TestHomeCamRDTMP4(t *testing.T){
    b:=append(rdtTestBox("ftyp",[]byte("iso50000")),rdtTestBox("moov",[]byte{1})...)
    b=append(b,rdtTestBox("mdat",[]byte{1,2,3,4})...)
    p,mode,e:=checkedHomeCamMP4(b,"declared-length")
    if e!=nil||len(p)!=len(b)||mode!="declared-length"{t.Fatal("valid box structure rejected")}
    if _,_,e=checkedHomeCamMP4(b[:len(b)-1],"idle-unverified");e==nil{t.Fatal("truncated box accepted")}
    if _,_,e=checkedHomeCamMP4(rdtTestBox("ftyp",[]byte("iso50000")),"declared-length");e==nil{t.Fatal("missing moov/mdat accepted")}
}
