package miss

// RDT wire format and index layout based on Xiaomi Camera Viewer (MIT),
// revision 0024ebe8a550f8bbcf7f2ec8c96ee48878409a49. See RDT-NOTICE.txt.
// No decoder, remuxer, or playback request is used.
import(
    "bytes"
    "context"
    "encoding/binary"
    "errors"
    "net"
    "net/url"
    "sort"
    "time"

    "github.com/AlexxIT/go2rtc/pkg/xiaomi/crypto"
    "github.com/AlexxIT/go2rtc/pkg/xiaomi/miss/cs2"
)

const HomeCamRDTModel="chuangmi.camera.029b06"
const rdtLimit=16<<20
const rdtIndexLimit=2<<20
const rdtIndexCommand uint32=6
const rdtFileCommand uint32=1

type HomeCamRDT struct{
    conn *cs2.HomeCamRDTConn
    key []byte
    cancelStop func()bool
    skipped, expected, received int
    fileExpected, fileReceived int
}
type HomeCamRDTStats struct{
    Wire cs2.HomeCamRDTWireStats
    Skipped, Expected, Received int
    FileExpected, FileReceived int
}
func(p *HomeCamRDT) Stats()HomeCamRDTStats{return HomeCamRDTStats{Wire:p.conn.WireStats(),Skipped:p.skipped,Expected:p.expected,Received:p.received,FileExpected:p.fileExpected,FileReceived:p.fileReceived}}
var errRDTShortEncrypted=errors.New("rdt encrypted chunk too short")

type HomeCamRDTClip struct{Start uint32; Duration uint32}

func OpenHomeCamRDT(ctx context.Context,raw string)(*HomeCamRDT,error){
    u,err:=url.Parse(raw)
    if err!=nil||u==nil||u.Scheme!="xiaomi"||u.Host!=u.Hostname(){return nil,ErrHomeCamTransport}
    q:=u.Query()
    if q.Get("vendor")!="cs2"||q.Get("model")!=HomeCamRDTModel{return nil,ErrHomeCamTransport}
    if len(q.Get("device_public"))!=64||len(q.Get("client_private"))!=64{return nil,ErrHomeCamKeyMaterial}
    key,err:=crypto.CalcSharedKey(q.Get("device_public"),q.Get("client_private"))
    if err!=nil{return nil,ErrHomeCamKeyMaterial}
    conn,err:=cs2.DialHomeCamRDT(u.Host)
    if err!=nil{return nil,errors.Join(ErrHomeCamTransport,err)}
    p:=&HomeCamRDT{conn:conn,key:key}
    p.cancelStop=context.AfterFunc(ctx,func(){_ = conn.Close()})
    until:=time.Now().Add(5*time.Second)
    if d,ok:=ctx.Deadline();ok&&d.Before(until){until=d}
    if err=conn.SetDeadline(until);err==nil{err=login(conn,q.Get("client_public"),q.Get("sign"))}
    if err!=nil{p.Close();return nil,err}
    return p,nil
}
func(p *HomeCamRDT) Close(){
    if p.cancelStop!=nil{p.cancelStop()}
    p.conn.Finish()
    clear(p.key)
}
func(p *HomeCamRDT) send(cmd uint32,payload []byte)error{
    b:=binary.LittleEndian.AppendUint32(nil,cmd)
    b=binary.LittleEndian.AppendUint32(b,uint32(len(payload)))
    b=append(b,payload...)
    enc,err:=crypto.Encode(b,p.key)
    if err!=nil{return err}
    return p.conn.WriteRDT(enc)
}
func(p *HomeCamRDT) chunk(ctx context.Context,until time.Time)([]byte,error){
    b,err:=p.conn.ReadRDT(ctx,until)
    if err!=nil{return nil,err}
    if len(b)<8{return nil,errRDTShortEncrypted}
    return crypto.Decode(b,p.key)
}

// A declared index reply must arrive in full; arbitrary unsolicited commands
// are not considered data. No guessed timestamp or channel is sent.
func(p *HomeCamRDT) Index(ctx context.Context)([]HomeCamRDTClip,error){
    if err:=p.send(rdtIndexCommand,make([]byte,24));err!=nil{return nil,err}
    until:=time.Now().Add(35*time.Second)
    return p.readIndex(func()([]byte,error){return p.chunk(ctx,until)},time.Now())
}

// The known index consists of a four-byte zero header and eight-byte records.
// A declared length of 4 mod 8 includes the header. Alpha22's 029b06 hardware
// reported lengths of 81432 and 92224 but delivered exactly four extra bytes
// in each case. Those aligned declarations count the entries, not the header.
// Do not truncate those bytes or accept arbitrary excess.
func homeCamRDTIndexLength(declared uint32)(int,error){
    if declared>rdtIndexLimit{return 0,errors.New("rdt index size")}
    n:=int(declared)
    switch n%8{
    case 0:n+=4
    case 4:
    default:return 0,errors.New("rdt index format")
    }
    if n<4||n>rdtIndexLimit{return 0,errors.New("rdt index size")}
    return n,nil
}
func(p *HomeCamRDT) readIndex(next func()([]byte,error),now time.Time)([]HomeCamRDTClip,error){
    var data []byte
    want:=0
    for {
        b,err:=next()
        if err!=nil{
            if want==0&&errors.Is(err,errRDTShortEncrypted){p.skipped++;continue}
            return nil,err
        }
        if want==0{
            // Complete short/unrelated messages before the index header are
            // not a catalogue. The reference skips them while awaiting cmd 6.
            if len(b)<8||binary.LittleEndian.Uint32(b)!=rdtIndexCommand{p.skipped++;continue}
            declared:=binary.LittleEndian.Uint32(b[4:])
            p.expected=int(declared)
            want,err=homeCamRDTIndexLength(declared)
            if err!=nil{return nil,err}
            b=b[8:]
        }
        p.received=len(data)+len(b)
        if p.received>want{return nil,errors.New("rdt index excess")}
        data=append(data,b...)
        if len(data)==want{return parseHomeCamRDTIndex(data,now)}
    }
}
func parseHomeCamRDTIndex(b []byte,now time.Time)([]HomeCamRDTClip,error){
    if len(b)<4||len(b)>rdtIndexLimit||(len(b)-4)%8!=0||binary.LittleEndian.Uint32(b)!=0{return nil,errors.New("rdt index format")}
    clips:=make([]HomeCamRDTClip,0,(len(b)-4)/8)
    seen:=map[uint32]bool{}
    for i:=4;i<len(b);i+=8{
        start:=binary.LittleEndian.Uint32(b[i:])
        flags:=binary.LittleEndian.Uint32(b[i+4:])
        duration:=flags&255
        if flags &^ uint32(0x1ff)!=0||duration==0||int64(start)<1577836800||int64(start)>now.Unix()+300||seen[start]{continue}
        seen[start]=true
        clips=append(clips,HomeCamRDTClip{start,duration})
    }
    sort.Slice(clips,func(i,j int)bool{return clips[i].Start<clips[j].Start})
    return clips,nil
}
func HomeCamRDTCompleted(clips []HomeCamRDTClip,now time.Time)(HomeCamRDTClip,bool){
    for i:=len(clips)-1;i>=0;i--{
        c:=clips[i]
        if int64(c.Start)+int64(c.Duration)<=now.Add(-5*time.Minute).Unix(){return c,true}
    }
    return HomeCamRDTClip{},false
}

// File replies can announce a length or send a tiny acknowledgement followed
// by chunks. The latter is only an idle-terminated candidate, never proof of
// byte-for-byte completeness. Require strict top-level MP4 structure in both.
func(p *HomeCamRDT) File(ctx context.Context,clip HomeCamRDTClip)([]byte,string,error){
    payload:=make([]byte,12)
    binary.LittleEndian.PutUint32(payload,clip.Start)
    if err:=p.send(rdtFileCommand,payload);err!=nil{return nil,"",err}
    until:=time.Now().Add(45*time.Second)
    var data []byte
    want:=-1
    for{
        deadline:=until
        if want==0&&len(data)>64{
            idle:=time.Now().Add(3*time.Second)
            if idle.Before(deadline){deadline=idle}
        }
        b,err:=p.chunk(ctx,deadline)
        if err!=nil{
            var ne net.Error
            if want==0&&ctx.Err()==nil&&errors.As(err,&ne)&&ne.Timeout()&&deadline.Before(until){
                return checkedHomeCamMP4(data,"idle-unverified")
            }
            return nil,"",err
        }
        if want<0{
            if len(b)<8{return nil,"",errors.New("rdt short file header")}
            if binary.LittleEndian.Uint32(b)!=rdtFileCommand{continue}
            declared:=binary.LittleEndian.Uint32(b[4:])
            p.fileExpected=int(declared)
            if declared>rdtLimit{return nil,"",errors.New("rdt file limit")}
            want=int(declared)
            b=b[8:]
            if want<=16{want=0}
        }
        p.fileReceived=len(data)+len(b)
        if p.fileReceived>rdtLimit{return nil,"",errors.New("rdt file limit")}
        data=append(data,b...)
        if want>0&&len(data)>=want{
            if len(data)!=want{return nil,"",errors.New("rdt file excess")}
            return checkedHomeCamMP4(data,"declared-length")
        }
    }
}

func checkedHomeCamMP4(b []byte,mode string)([]byte,string,error){
    // The file reply can have a short protocol prefix before ftyp. Never
    // search arbitrary offsets inside a corrupted recording.
    i:=bytes.Index(b[:min(len(b),36)],[]byte("ftyp"))
    if i<4||i>32{return nil,"",errors.New("rdt missing MP4 header")}
    b=b[i-4:]
    moov,mdat:=false,false
    for off:=0;off<len(b);{
        if len(b)-off<8{return nil,"",errors.New("rdt partial MP4 box")}
        size:=uint64(binary.BigEndian.Uint32(b[off:]))
        header:=8
        if size==1{
            if len(b)-off<16{return nil,"",errors.New("rdt partial MP4 size")}
            size=binary.BigEndian.Uint64(b[off+8:]);header=16
        }
        if size==0||size<uint64(header)||size>uint64(len(b)-off){return nil,"",errors.New("rdt invalid MP4 size")}
        typ:=string(b[off+4:off+8])
        if off==0&&(typ!="ftyp"||size<16){return nil,"",errors.New("rdt invalid ftyp")}
        if typ=="moov"&&size>uint64(header){moov=true}
        if typ=="mdat"&&size>uint64(header){mdat=true}
        off+=int(size)
    }
    if !moov||!mdat{return nil,"",errors.New("rdt missing MP4 boxes")}
    return b,mode,nil
}
