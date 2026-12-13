package miss

// RDT wire format and index layout based on Xiaomi Camera Viewer (MIT),
// revision 0024ebe8a550f8bbcf7f2ec8c96ee48878409a49. See RDT-NOTICE.txt.
// No decoder, remuxer, or playback request is used.
import(
    "bytes"
    "context"
    "crypto/sha256"
    "encoding/hex"
    "encoding/binary"
    "errors"
    "net"
    "net/url"
    "sort"
    "sync"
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
    timing HomeCamRDTTiming
    skipped, expected, received int
    fileExpected, fileReceived int
    shape HomeCamRDTFileShape
}
type HomeCamRDTStats struct{
    Wire cs2.HomeCamRDTWireStats
    Skipped, Expected, Received int
    FileExpected, FileReceived int
    Shape HomeCamRDTFileShape
    Timing HomeCamRDTTiming
}
func(p *HomeCamRDT) Stats()HomeCamRDTStats{return HomeCamRDTStats{Wire:p.conn.WireStats(),Skipped:p.skipped,Expected:p.expected,Received:p.received,FileExpected:p.fileExpected,FileReceived:p.fileReceived,Shape:p.shape,Timing:p.timing}}
// Monotonic elapsed milliseconds only; -1 means unobserved, not zero.
type HomeCamRDTTiming struct{
    HandshakeMS, AuthMS, IndexMS, IndexFirstMS, FileMS, FileFirstMS int64
}

var errRDTShortEncrypted=errors.New("rdt encrypted chunk too short")

type HomeCamRDTClip struct{Start uint32; Duration uint32; RawFlags uint32}

func OpenHomeCamRDT(ctx context.Context,raw string)(*HomeCamRDT,error){
    u,err:=url.Parse(raw)
    if err!=nil||u==nil||u.Scheme!="xiaomi"||u.Host!=u.Hostname(){return nil,ErrHomeCamTransport}
    q:=u.Query()
    if q.Get("vendor")!="cs2"||q.Get("model")!=HomeCamRDTModel{return nil,ErrHomeCamTransport}
    if len(q.Get("device_public"))!=64||len(q.Get("client_private"))!=64{return nil,ErrHomeCamKeyMaterial}
    key,err:=crypto.CalcSharedKey(q.Get("device_public"),q.Get("client_private"))
    if err!=nil{return nil,ErrHomeCamKeyMaterial}
    started:=time.Now()
    conn,err:=cs2.DialHomeCamRDT(ctx,u.Host)
    if err!=nil{clear(key);return nil,errors.Join(ErrHomeCamTransport,err)}
    p:=&HomeCamRDT{conn:conn,key:key,timing:HomeCamRDTTiming{HandshakeMS:time.Since(started).Milliseconds(),AuthMS:-1,IndexMS:-1,IndexFirstMS:-1,FileMS:-1,FileFirstMS:-1}}
    authStarted:=time.Now()
    until:=time.Now().Add(5*time.Second)
    if d,ok:=ctx.Deadline();ok&&d.Before(until){until=d}
    if err=conn.SetDeadline(until);err==nil{err=login(conn,q.Get("client_public"),q.Get("sign"))}
    if err==nil{err=ctx.Err()}
    if err!=nil{p.Close();return nil,err}
    p.timing.AuthMS=time.Since(authStarted).Milliseconds()
    return p,nil
}
func(p *HomeCamRDT) Close(){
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
    if err:=ctx.Err();err!=nil{return nil,err}
    started:=time.Now()
    p.timing.IndexFirstMS=-1
    defer func(){p.timing.IndexMS=time.Since(started).Milliseconds()}()
    if err:=p.send(rdtIndexCommand,make([]byte,24));err!=nil{return nil,err}
    until:=started.Add(35*time.Second)
    return p.readIndex(func()([]byte,error){
        b,err:=p.chunk(ctx,until)
        if err==nil&&p.timing.IndexFirstMS<0{p.timing.IndexFirstMS=time.Since(started).Milliseconds()}
        return b,err
    },time.Now())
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
        clips=append(clips,HomeCamRDTClip{Start:start, Duration:duration, RawFlags:flags})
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
// by chunks. Alpha23 saw an exact declared length and a length plus four.
// Preserve all bytes until a supported envelope and complete box layout agree.
func(p *HomeCamRDT) File(ctx context.Context,clip HomeCamRDTClip)([]byte,string,error){
    if err:=ctx.Err();err!=nil{return nil,"",err}
    if clip.Duration==0||int64(clip.Start)<1577836800||int64(clip.Start)+int64(clip.Duration)>time.Now().Add(-5*time.Minute).Unix(){return nil,"",errors.New("rdt clip not completed")}
    started:=time.Now()
    p.timing.FileFirstMS=-1
    defer func(){p.timing.FileMS=time.Since(started).Milliseconds()}()
    payload:=make([]byte,12)
    binary.LittleEndian.PutUint32(payload,clip.Start)
    if err:=p.send(rdtFileCommand,payload);err!=nil{return nil,"",err}
    until:=started.Add(45*time.Second)
    return p.readFile(func(deadline time.Time)([]byte,error){
        b,err:=p.chunk(ctx,deadline)
        if err==nil&&p.timing.FileFirstMS<0{p.timing.FileFirstMS=time.Since(started).Milliseconds()}
        return b,err
    },until,ctx)
}

func(p *HomeCamRDT) readFile(next func(time.Time)([]byte,error),until time.Time,ctx context.Context)([]byte,string,error){
    var data []byte
    want:=-1
    var boundaryErr error
    for{
        deadline:=until
        if (want==0&&len(data)>64)||(want>0&&len(data)>=want){
            idle:=time.Now().Add(3*time.Second)
            if idle.Before(deadline){deadline=idle}
        }
        b,err:=next(deadline)
        if err!=nil{
            if want<0&&errors.Is(err,errRDTShortEncrypted){p.skipped++;continue}
            var ne net.Error
            if ctx.Err()==nil&&errors.As(err,&ne)&&ne.Timeout()&&deadline.Before(until){
                if want==0{return p.inspectFile(data,"idle-unverified",0)}
                if want>0&&len(data)==want{
                    if boundaryErr!=nil{return nil,"",boundaryErr}
                    return p.inspectFile(data,"declared-length",want)
                }
            }
            return nil,"",err
        }
        if want<0{
            if len(b)<8{p.skipped++;continue}
            if binary.LittleEndian.Uint32(b)!=rdtFileCommand{p.skipped++;continue}
            declared:=binary.LittleEndian.Uint32(b[4:])
            p.fileExpected=int(declared)
            if declared>rdtLimit{return nil,"",errors.New("rdt file limit")}
            want=int(declared)
            b=b[8:]
            if want<=16{want=0}
        }
        p.fileReceived=len(data)+len(b)
        if p.fileReceived>rdtLimit{return nil,"",errors.New("rdt file limit")}
        if want>0&&p.fileReceived>want+4{return nil,"",errors.New("rdt file excess")}
        data=append(data,b...)
        if want>0&&len(data)>=want{
            body,mode,e:=p.inspectFile(data,"declared-length",want)
            if len(data)==want+4{return body,mode,e}
            if len(data)==want{
                // A valid exact-length, unprefixed file can finish now.
                // Otherwise wait briefly for the observed final four bytes;
                // do not let an incomplete final box look like end of file.
                if e==nil&&p.shape.Prefix==0&&!p.shape.EOFBox{return body,mode,nil}
                boundaryErr=e
            }
        }
    }
}

// Only fixed box categories and numeric offsets/sizes; never log payload,
// filenames, timestamps, arbitrary box names, or camera addresses.
type HomeCamRDTFileShape struct{
    Prefix, Boxes, Parsed, BoxSize int
    Last string
    Moov, Mdat, EOFBox bool
}

func checkedHomeCamMP4(b []byte,mode string)([]byte,string,error){
    p:=&HomeCamRDT{}
    declared:=0
    if mode=="declared-length"{declared=len(b)}
    return p.inspectFile(b,mode,declared)
}

func zeroBytes(b []byte)bool{
    for _,v:=range b{if v!=0{return false}}
    return true
}

// The reference strips a short zero prefix before ftyp. Only accept a
// bounded zero prefix (up to 64 bytes). A four-byte surplus is acceptable
// only as that prefix or a zero protocol trailer, and only if all MP4 boxes
// validate. Never discard unknown bytes or re-encode media.
func(p *HomeCamRDT) inspectFile(raw []byte,mode string,declared int)([]byte,string,error){
    p.shape=HomeCamRDTFileShape{Last:"none"}
    i:=bytes.Index(raw[:min(len(raw),72)],[]byte("ftyp"))
    if i<4||i>68{return nil,"",errors.New("rdt missing MP4 header")}
    prefix:=i-4
    p.shape.Prefix=prefix
    if !zeroBytes(raw[:prefix]){return nil,"",errors.New("rdt MP4 prefix")}
    b:=raw[prefix:]
    excess:=declared>0&&len(raw)==declared+4
    if declared>0&&len(raw)!=declared&&!excess{return nil,"",errors.New("rdt file excess")}
    if excess&&prefix<4{
        // No leading four-byte envelope: test a zero trailer separately.
        // Do not truncate arbitrary bytes or allow an EOF-sized mdat to
        // hide a suffix that is not separately bounded by the box layout.
        if len(b)<4||!zeroBytes(b[len(b)-4:]){return nil,"",errors.New("rdt MP4 envelope")}
        b=b[:len(b)-4]
        if e:=p.inspectBoxes(b,false);e!=nil{return nil,"",e}
        return b,mode,nil
    }
    if e:=p.inspectBoxes(b,mode=="declared-length");e!=nil{return nil,"",e}
    return b,mode,nil
}
func(p *HomeCamRDT) inspectBoxes(b []byte,allowEOF bool)error{
    for off:=0;off<len(b);{
        p.shape.Parsed=off
        if len(b)-off<8{return errors.New("rdt partial MP4 box")}
        size:=uint64(binary.BigEndian.Uint32(b[off:]))
        header:=8
        typ:=string(b[off+4:off+8])
        switch typ{case "ftyp","moov","mdat","moof","free","skip","wide","sidx","styp","mfra","uuid","pdin":p.shape.Last=typ;default:p.shape.Last="other"}
        if size==1{
            if len(b)-off<16{return errors.New("rdt partial MP4 size")}
            size=binary.BigEndian.Uint64(b[off+8:]);header=16
        }
        // ISO BMFF size zero extends to EOF. Only allow a terminal mdat
        // when the transfer has a declared boundary, never on idle alone.
        if size==0{
            if typ!="mdat"||!allowEOF{return errors.New("rdt MP4 zero size")}
            p.shape.EOFBox=true
            size=uint64(len(b)-off)
        }
        p.shape.BoxSize=int(min(size,uint64(rdtLimit+1)))
        if size<uint64(header){return errors.New("rdt invalid MP4 size")}
        if size>uint64(len(b)-off){return errors.New("rdt MP4 box exceeds file")}
        if off==0&&(typ!="ftyp"||size<16){return errors.New("rdt invalid ftyp")}
        if typ=="moov"&&size>uint64(header){p.shape.Moov=true}
        if typ=="mdat"&&size>uint64(header){p.shape.Mdat=true}
        p.shape.Boxes++
        off+=int(size)
        p.shape.Parsed=off
    }
    if !p.shape.Moov||!p.shape.Mdat{return errors.New("rdt missing MP4 boxes")}
    return nil
}


// HomeCamRDTSelectCompleted selects whole clips overlapping the half-open
// UTC interval [from,to), oldest first, without issuing any camera request.
// Only complete clips older than the existing five-minute safety margin
// are eligible. The caller must obtain the catalogue from the registered
// camera and revalidate its identity before requesting a selected file.
// A limit is mandatory; callers can advance their cursor using Start.
func HomeCamRDTSelectCompleted(clips []HomeCamRDTClip, from, to, now time.Time, limit int) ([]HomeCamRDTClip, error) {
    if !from.Before(to) || limit < 1 || limit > 1000 {
        return nil, errors.New("rdt selection range or limit")
    }
    result := make([]HomeCamRDTClip, 0, min(len(clips),limit))
    // The parser returns a sorted, de-duplicated catalogue. Sort a copy
    // defensively to keep selection deterministic for other callers.
    ordered := append([]HomeCamRDTClip(nil), clips...)
    sort.SliceStable(ordered,func(i,j int)bool{return ordered[i].Start<ordered[j].Start})
    cutoff := now.Add(-5*time.Minute)
    seen := make(map[uint32]bool)
    for _, clip := range ordered {
        if clip.Duration == 0 || seen[clip.Start] { continue }
        start := time.Unix(int64(clip.Start),0)
        end := start.Add(time.Duration(clip.Duration)*time.Second)
        if end.After(cutoff) || !start.Before(to) || !end.After(from) { continue }
        seen[clip.Start]=true
        result=append(result,clip)
        if len(result)==limit { break }
    }
    return result,nil
}

// HomeCamArchiveGate serializes one explicit archive operation against all
// live producer intents. It is intentionally not wired into runtime routes
// yet. Every live start path (including warm/native) must use the same gate
// before archive admission is enabled. A lease covers the entire lifetime
// of its producer, not just the dial.
type HomeCamArchiveGate struct {
    mu sync.Mutex
    archive *homeCamArchiveLease
    live int
}

type homeCamArchiveLease struct {
    cancel context.CancelFunc
    done chan struct{}
}

var errHomeCamArchiveBusy = errors.New("archive or live work active")

// TryArchive never queues or retries. The caller must release only after
// confirmed socket teardown and all camera work has returned. Cancellation
// alone does not release the lease, including cancellation during a dial.
func (g *HomeCamArchiveGate) TryArchive(parent context.Context) (context.Context, func(), error) {
    g.mu.Lock()
    defer g.mu.Unlock()
    if err := parent.Err(); err != nil {
        return nil, nil, err
    }
    if g.live != 0 || g.archive != nil {
        return nil, nil, errHomeCamArchiveBusy
    }
    ctx, cancel := context.WithCancel(parent)
    lease := &homeCamArchiveLease{cancel: cancel, done: make(chan struct{})}
    g.archive = lease
    var once sync.Once
    release := func() {
        once.Do(func() {
            cancel()
            g.mu.Lock()
            defer g.mu.Unlock()
            g.archive = nil
            close(lease.done)
        })
    }
    return ctx, release, nil
}

// BeginLive reserves priority before cancelling archive work. It admits live
// only after the archive owner acknowledges teardown. A timeout is an error,
// not permission to overlap. The three-second bound limits waiting, not the
// camera's actual teardown time. Callers must not dial on error.
func (g *HomeCamArchiveGate) BeginLive(parent context.Context) (func(), error) {
    ctx, cancel := context.WithTimeout(parent, 3*time.Second)
    defer cancel()
    g.mu.Lock()
    if err := ctx.Err(); err != nil {
        g.mu.Unlock()
        return nil, err
    }
    g.live++
    archive := g.archive
    g.mu.Unlock()
    var once sync.Once
    release := func() {
        once.Do(func() {
            g.mu.Lock()
            defer g.mu.Unlock()
            g.live--
        })
    }
    if archive != nil {
        archive.cancel()
        select {
        case <-archive.done:
        case <-ctx.Done():
            release()
            return nil, ctx.Err()
        }
    }
    if err := ctx.Err(); err != nil {
        release()
        return nil, err
    }
    return release, nil
}

// HomeCamRDTCandidate describes an original, structurally checked clip.
// SHA256 describes these local bytes, not a source-side hash or proof of
// playback completeness. Idle-only boundaries are deliberately ineligible.
type HomeCamRDTCandidate struct {
    Bytes int
    SHA256 string
}

func HomeCamRDTStrictCandidate(body []byte,mode string)(HomeCamRDTCandidate,error){
    if mode!="declared-length"||len(body)==0||len(body)>rdtLimit{return HomeCamRDTCandidate{},errors.New("rdt candidate boundary unverified")}
    checked,_,err:=checkedHomeCamMP4(body,mode)
    if err!=nil||len(checked)!=len(body){return HomeCamRDTCandidate{},errors.New("rdt candidate structure")}
    sum:=sha256.Sum256(body)
    return HomeCamRDTCandidate{Bytes:len(body),SHA256:hex.EncodeToString(sum[:])},nil
}
