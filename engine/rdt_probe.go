package miss

// RDT wire format and index layout based on Xiaomi Camera Viewer (MIT),
// revision 0024ebe8a550f8bbcf7f2ec8c96ee48878409a49. See RDT-NOTICE.txt.
// No decoder, remuxer, or playback request is used.
import(
    "bytes"
    "context"
    "crypto/sha256"
    "crypto/rand"
    "encoding/hex"
    "encoding/binary"
    "errors"
    "image/jpeg"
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
const rdtEventCommand uint32=11
const rdtThumbnailCommand uint32=5
const rdtEventLimit=256<<10

type HomeCamRDT struct{
    conn *cs2.HomeCamRDTConn
    key []byte
    timing HomeCamRDTTiming
    fileStarted time.Time
    skipped, expected, received int
    fileExpected, fileReceived int
    shape HomeCamRDTFileShape
    commandAttempted uint32
    indexShape HomeCamRDTIndexShape
}
type HomeCamRDTStats struct{
    Wire cs2.HomeCamRDTWireStats
    Skipped, Expected, Received int
    FileExpected, FileReceived int
    Shape HomeCamRDTFileShape
    Timing HomeCamRDTTiming
    CommandAttempted uint32
    IndexShape HomeCamRDTIndexShape
}
func(p *HomeCamRDT) Stats()HomeCamRDTStats{return HomeCamRDTStats{Wire:p.conn.WireStats(),Skipped:p.skipped,Expected:p.expected,Received:p.received,FileExpected:p.fileExpected,FileReceived:p.fileReceived,Shape:p.shape,Timing:p.timing,CommandAttempted:p.commandAttempted,IndexShape:p.indexShape}}
// Monotonic elapsed milliseconds only; -1 means unobserved, not zero.
type HomeCamRDTTiming struct{
    HandshakeMS, AuthMS, IndexMS, IndexFirstMS, FileMS, FileFirstMS, FileBodyFirstMS int64
}

var errRDTShortEncrypted=errors.New("rdt encrypted chunk too short")

type HomeCamRDTClip struct{Start uint32; Duration uint32; RawFlags uint32}

func unknownHomeCamRDTTiming() HomeCamRDTTiming {
    return HomeCamRDTTiming{HandshakeMS:-1,AuthMS:-1,IndexMS:-1,IndexFirstMS:-1,FileMS:-1,FileFirstMS:-1,FileBodyFirstMS:-1}
}

func OpenHomeCamRDT(ctx context.Context,raw string)(*HomeCamRDT,error){
    session,_,_,err:=openHomeCamRDTObserved(ctx,raw)
    return session,err
}

// Even an unsuccessful open returns fixed stage and elapsed measurements.
// No raw URL, protocol response, or error text enters the report.
func openHomeCamRDTObserved(ctx context.Context,raw string)(*HomeCamRDT,HomeCamRDTStats,string,error){
    stats:=HomeCamRDTStats{Timing:unknownHomeCamRDTTiming()}
    if err:=ctx.Err();err!=nil{return nil,stats,"validate",err}
    u,err:=url.Parse(raw)
    if err!=nil||u==nil||u.Scheme!="xiaomi"||u.Host!=u.Hostname()||u.User==nil||u.Path!=""||u.Fragment!=""{return nil,stats,"validate",ErrHomeCamTransport}
    ip:=net.ParseIP(u.Host)
    if ip==nil||ip.To4()==nil||!ip.IsPrivate(){return nil,stats,"validate",ErrHomeCamTransport}
    q:=u.Query()
    if q.Get("did")==""||q.Get("vendor")!="cs2"||q.Get("model")!=HomeCamRDTModel{return nil,stats,"validate",ErrHomeCamTransport}
    if len(q.Get("device_public"))!=64||len(q.Get("client_private"))!=64{return nil,stats,"validate",ErrHomeCamKeyMaterial}
    key,err:=crypto.CalcSharedKey(q.Get("device_public"),q.Get("client_private"))
    if err!=nil{return nil,stats,"validate",ErrHomeCamKeyMaterial}
    started:=time.Now()
    conn,err:=cs2.DialHomeCamRDT(ctx,u.Host)
    stats.Timing.HandshakeMS=time.Since(started).Milliseconds()
    if err!=nil{clear(key);return nil,stats,"handshake",errors.Join(ErrHomeCamTransport,err)}
    p:=&HomeCamRDT{conn:conn,key:key,timing:stats.Timing}
    authStarted:=time.Now()
    until:=time.Now().Add(5*time.Second)
    if d,ok:=ctx.Deadline();ok&&d.Before(until){until=d}
    if err=conn.SetDeadline(until);err==nil{err=login(conn,q.Get("client_public"),q.Get("sign"))}
    if err==nil{err=ctx.Err()}
    p.timing.AuthMS=time.Since(authStarted).Milliseconds()
    if err!=nil{p.Close();return nil,p.Stats(),"auth",err}
    return p,p.Stats(),"auth",nil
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
    p.commandAttempted=rdtIndexCommand
    p.indexShape=HomeCamRDTIndexShape{}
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
        if len(data)==want{
            clips,shape,err:=parseHomeCamRDTIndexObserved(data,now)
            p.indexShape=shape
            return clips,err
        }
    }
}
// Aggregate shape only. No recording times, raw records or event type inference.
// Parsed distinguishes a valid empty catalogue from an unparsed response.
// Rejection buckets are mutually exclusive, in validation order.
type HomeCamRDTIndexShape struct {
    Parsed bool
    Records, Accepted, RawBit8Set, RawBit8Clear int
    RejectedUnknownFlags, RejectedZeroDuration, RejectedTimeRange, RejectedDuplicate int
}
func parseHomeCamRDTIndex(b []byte,now time.Time)([]HomeCamRDTClip,error){
    clips,_,err:=parseHomeCamRDTIndexObserved(b,now)
    return clips,err
}
func parseHomeCamRDTIndexObserved(b []byte,now time.Time)([]HomeCamRDTClip,HomeCamRDTIndexShape,error){
    var shape HomeCamRDTIndexShape
    if len(b)<4||len(b)>rdtIndexLimit||(len(b)-4)%8!=0||binary.LittleEndian.Uint32(b)!=0{return nil,shape,errors.New("rdt index format")}
    shape.Parsed=true
    shape.Records=(len(b)-4)/8
    clips:=make([]HomeCamRDTClip,0,shape.Records)
    seen:=map[uint32]bool{}
    for i:=4;i<len(b);i+=8{
        start:=binary.LittleEndian.Uint32(b[i:])
        flags:=binary.LittleEndian.Uint32(b[i+4:])
        duration:=flags&255
        switch {
        case flags &^ uint32(0x1ff)!=0: shape.RejectedUnknownFlags++;continue
        case duration==0: shape.RejectedZeroDuration++;continue
        case int64(start)<1577836800||int64(start)>now.Unix()+300: shape.RejectedTimeRange++;continue
        case seen[start]: shape.RejectedDuplicate++;continue
        }
        seen[start]=true
        shape.Accepted++
        if flags&0x100!=0{shape.RawBit8Set++}else{shape.RawBit8Clear++}
        clips=append(clips,HomeCamRDTClip{Start:start, Duration:duration, RawFlags:flags})
    }
    sort.Slice(clips,func(i,j int)bool{return clips[i].Start<clips[j].Start})
    return clips,shape,nil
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
    p.timing.FileBodyFirstMS=-1
    p.fileStarted=started
    defer func(){p.timing.FileMS=time.Since(started).Milliseconds()}()
    payload:=make([]byte,12)
    binary.LittleEndian.PutUint32(payload,clip.Start)
    p.commandAttempted=rdtFileCommand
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
        if len(b)>0&&!p.fileStarted.IsZero()&&p.timing.FileBodyFirstMS<0{p.timing.FileBodyFirstMS=time.Since(p.fileStarted).Milliseconds()}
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
    uncertain bool
    uncertaintyReason string
}

type homeCamArchiveLease struct {
    cancel context.CancelFunc
    done chan struct{}
}

var errHomeCamArchiveBusy = errors.New("archive or live work active")
var errHomeCamArchiveUnsafe = errors.New("live closure unconfirmed")

// Unknown live teardown blocks archive for this engine generation, never
// ordinary live viewing. Only engine restart can clear this uncertainty.
func(g *HomeCamArchiveGate) BlockArchive(){g.BlockArchiveAt("unknown")}
func(g *HomeCamArchiveGate) BlockArchiveAt(reason string){
    switch reason{
    case "failed-dial-auth-rejected","failed-dial-auth-unknown","failed-dial-auth-write","failed-dial-auth-read","failed-dial-transport","failed-dial-media-start","failed-dial-media-probe","failed-dial-other","failed-dial-none","live-close-error","missing-close-hook":
    default:reason="unknown"
    }
    g.mu.Lock()
    defer g.mu.Unlock()
    if !g.uncertain{g.uncertaintyReason=reason}
    g.uncertain=true
}
// The first cause is retained for this generation; no raw errors or identity.
func(g *HomeCamArchiveGate) ArchiveBlockReason()string{g.mu.Lock();defer g.mu.Unlock();return g.uncertaintyReason}

// TryArchive never queues or retries. The caller must release only after
// confirmed socket teardown and all camera work has returned. Cancellation
// alone does not release the lease, including cancellation during a dial.
func (g *HomeCamArchiveGate) TryArchive(parent context.Context) (context.Context, func(), error) {
    g.mu.Lock()
    defer g.mu.Unlock()
    if err := parent.Err(); err != nil {
        return nil, nil, err
    }
    if g.uncertain {return nil,nil,errHomeCamArchiveUnsafe}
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

// Lab operation runner. Not registered as a runtime route: the integration
// must supply the same gate used by ALL live producer lifetimes and a
// resolver that accepts only exact registered identities and cached local
// credentials. Resolver must never prepare, renew, or contact the cloud.
type HomeCamRDTLab struct {
    gate *HomeCamArchiveGate
    resolve func(context.Context,string)(string,error)
    open func(context.Context,string)(homeCamRDTLabSession,HomeCamRDTStats,string,error)
    now func()time.Time
    // Access only while holding the global archive lease.
    selection homeCamRDTLabSelection
    catalogues map[string]homeCamRDTCatalogue
}
type homeCamRDTLabSession interface {
    Index(context.Context)([]HomeCamRDTClip,error)
    File(context.Context,HomeCamRDTClip)([]byte,string,error)
    Stats()HomeCamRDTStats
    Close()
}
type homeCamRDTLabSelection struct {
    camera, token string
    clip HomeCamRDTClip
    expires time.Time
    source [32]byte
}
const homeCamCatalogueLimit=20000
const homeCamCatalogueAttempts=5
// Foreground gallery: up to one normal hour plus day cover images; independent of video quota.
const homeCamThumbnailAttempts=96
const homeCamCatalogueLifetime=15*time.Minute
// Catalogue metadata and capabilities are PRIVATE, never report fields.
type HomeCamRDTCatalogueEntry struct {
    Start uint32 `json:"start"`
    Duration uint32 `json:"duration"`
    RawFlags uint32 `json:"flags"`
    Token string `json:"token"`
}
type homeCamRDTCatalogue struct {
    expires time.Time
    source [32]byte
    clips map[string]HomeCamRDTClip
    remaining int
    eventProbed bool
    thumbnailProbed map[string]bool
}
type HomeCamRDTLabReport struct {
    Schema int
    Operation, Stage, Outcome string
    TotalMS, TeardownMS, BytesPerSecond int64
    IndexCount, CompletedCount int
    LocalTeardown, TransferMode string
    Stats HomeCamRDTStats
    Candidate HomeCamRDTCandidate
    EventShape HomeCamRDTEventShape
    ThumbnailShape HomeCamRDTThumbnailProbe
    SecondThumbnail *HomeCamRDTThumbnailProbe `json:",omitempty"`
    PairSameJPEG bool `json:",omitempty"`
    AdmissionBlockReason string
}
// Private result fields are never serialized into a diagnostic report.
// Body is an original candidate, not yet persisted or playback-verified.
type HomeCamRDTLabResult struct {
    Report HomeCamRDTLabReport
    Selection string `json:"-"`
    Body []byte `json:"-"`
    Catalogue []HomeCamRDTCatalogueEntry `json:"-"`
}
func NewHomeCamRDTLab(gate *HomeCamArchiveGate,resolve func(context.Context,string)(string,error))*HomeCamRDTLab{
    return &HomeCamRDTLab{gate:gate,resolve:resolve,now:time.Now,
        open:func(ctx context.Context,raw string)(homeCamRDTLabSession,HomeCamRDTStats,string,error){
            p,stats,stage,err:=openHomeCamRDTObserved(ctx,raw)
            if p==nil{return nil,stats,stage,err}
            return p,stats,stage,err
        }}
}

// One explicit index only; never fetch footage. Returns an opaque one-use
// selection for the newest completed clip, valid for five minutes.
func(l *HomeCamRDTLab) Index(ctx context.Context,camera string)HomeCamRDTLabResult{
    return l.run(ctx,camera,"",false,false,false,false)
}
// One separately requested clip, same registered identity and selection.
// The cached source is re-resolved; no catalogue refresh or arbitrary time.
func(l *HomeCamRDTLab) Download(ctx context.Context,camera,selection string)HomeCamRDTLabResult{
    return l.run(ctx,camera,selection,true,false,false,false)
}
// Explicit index-only catalogue, no media read. Snapshots are bounded,
 // camera-bound, short-lived and allow at most five distinct attempts.
func(l *HomeCamRDTLab) Catalogue(ctx context.Context,camera string)HomeCamRDTLabResult{
    return l.run(ctx,camera,"",false,true,false,false)
}
// Explicit one-hour compatibility test. The selected completed clip is
// camera-bound, and the separate event allowance does not consume a download.
func(l *HomeCamRDTLab) EventProbe(ctx context.Context,camera,selection string)HomeCamRDTLabResult{
    return l.run(ctx,camera,selection,false,false,true,false)
}
func(l *HomeCamRDTLab) ThumbnailProbe(ctx context.Context,camera,selection string)HomeCamRDTLabResult{
    return l.run(ctx,camera,selection,false,false,false,true)
}
func homeCamRDTLabOutcome(ctx context.Context,err error)string{
    if errors.Is(ctx.Err(),context.Canceled)||errors.Is(err,context.Canceled){return "cancelled"}
    if errors.Is(ctx.Err(),context.DeadlineExceeded)||errors.Is(err,context.DeadlineExceeded){return "timeout"}
    var ne net.Error
    if errors.As(err,&ne)&&ne.Timeout(){return "timeout"}
    for _,v:=range []struct{err error;name string}{
        {errHomeCamArchiveBusy,"busy"},{errHomeCamArchiveUnsafe,"live-closure-unconfirmed"},{ErrHomeCamAuthRejected,"auth-rejected"},
        {ErrHomeCamAuthUnknown,"auth-unknown"},{ErrHomeCamAuthWrite,"auth-write"},
        {ErrHomeCamAuthRead,"auth-read"},{ErrHomeCamKeyMaterial,"key-material"},
        {ErrHomeCamTransport,"transport"},
    }{if errors.Is(err,v.err){return v.name}}
    if err==nil{return "ok"}
    return "failed"
}
func(l *HomeCamRDTLab) run(parent context.Context,camera,token string,download,catalogue,eventProbe,thumbnailProbe bool)(out HomeCamRDTLabResult){
    started:=time.Now()
    op:="index"
    if thumbnailProbe{op="thumbnail-probe"}else if eventProbe{op="event-probe"}else if download{op="download"}else if catalogue{op="catalogue"}
    // A comparison has two one-use capabilities, no media output and no command selector.
    var secondToken string
    var secondClip HomeCamRDTClip
    if thumbnailProbe&&len(token)==64{
        op="thumbnail-pair"
        token,secondToken=token[:32],token[32:]
    }
    out.Report=HomeCamRDTLabReport{Schema:1,Operation:op,Stage:"admission",Outcome:"unavailable",
        TeardownMS:-1,BytesPerSecond:-1,IndexCount:-1,CompletedCount:-1,LocalTeardown:"not-started",TransferMode:"none",
        Stats:HomeCamRDTStats{Timing:unknownHomeCamRDTTiming()}}
    report:=&out.Report
    defer func(){report.TotalMS=time.Since(started).Milliseconds()}()
    if l==nil||l.gate==nil||l.resolve==nil||l.open==nil||camera==""{return}
    limit,cancel:=context.WithTimeout(parent,60*time.Second)
    defer cancel()
    ctx,release,err:=l.gate.TryArchive(limit)
    if err!=nil{report.Outcome=homeCamRDTLabOutcome(limit,err);if errors.Is(err,errHomeCamArchiveUnsafe){report.AdmissionBlockReason=l.gate.ArchiveBlockReason()};return}
    defer release()
    var proposed homeCamRDTLabSelection
    var proposedCatalogue homeCamRDTCatalogue
    var expectedSource [32]byte
    var session homeCamRDTLabSession
    defer func(){
        if session!=nil{
            closeStarted:=time.Now()
            session.Close()
            report.TeardownMS=time.Since(closeStarted).Milliseconds()
            report.LocalTeardown="local-closed"
            report.Stats=session.Stats()
        }
        // Cancellation during teardown also invalidates unpublished results.
        if ctx.Err()!=nil{
            report.Outcome=homeCamRDTLabOutcome(ctx,ctx.Err())
            out.Body=nil
            out.Selection=""
            out.Catalogue=nil
            report.Candidate=HomeCamRDTCandidate{}
            return
        }
        if report.Outcome=="ok"&&proposed.token!=""{
            proposed.expires=l.now().Add(5*time.Minute)
            l.selection=proposed
            out.Selection=proposed.token
        }
        if report.Outcome=="ok"&&catalogue&&len(out.Catalogue)>0{
            if l.catalogues==nil{l.catalogues=make(map[string]homeCamRDTCatalogue)}
            // Keep at most two camera snapshots, removing the oldest.
            if len(l.catalogues)>=2{
                oldest:="";var deadline time.Time
                for id,s:=range l.catalogues{if oldest==""||s.expires.Before(deadline){oldest=id;deadline=s.expires}}
                delete(l.catalogues,oldest)
            }
            proposedCatalogue.expires=l.now().Add(homeCamCatalogueLifetime)
            l.catalogues[camera]=proposedCatalogue
        }
    }()
    report.Stage="selection"
    var clip HomeCamRDTClip
    if eventProbe||thumbnailProbe{
        snapshot,exists:=l.catalogues[camera]
        selected,found:=snapshot.clips[token]
        if !exists||!found||(eventProbe&&snapshot.eventProbed)||(thumbnailProbe&&(len(snapshot.thumbnailProbed)>=homeCamThumbnailAttempts||snapshot.thumbnailProbed[token]))||!l.now().Before(snapshot.expires){report.Outcome="invalid-selection";return}
        clip=selected
        expectedSource=snapshot.source
        if clip.Duration==0||int64(clip.Start)+int64(clip.Duration)>l.now().Add(-5*time.Minute).Unix(){report.Outcome="invalid-selection";return}
        if thumbnailProbe{
            if secondToken!=""{
                second,ok:=snapshot.clips[secondToken]
                if !ok||second.Start==clip.Start||snapshot.thumbnailProbed[secondToken]||len(snapshot.thumbnailProbed)+2>homeCamThumbnailAttempts||
                    second.Duration==0||int64(second.Start)+int64(second.Duration)>l.now().Add(-5*time.Minute).Unix(){
                    report.Outcome="invalid-selection";return
                }
                secondClip=second
            }
            if snapshot.thumbnailProbed==nil{snapshot.thumbnailProbed=make(map[string]bool)}
            snapshot.thumbnailProbed[token]=true
            if secondToken!=""{snapshot.thumbnailProbed[secondToken]=true}
        }else{snapshot.eventProbed=true}
        l.catalogues[camera]=snapshot
    }else if download{
        saved:=l.selection
        if token!=""&&token==saved.token&&camera==saved.camera&&l.now().Before(saved.expires){
            l.selection=homeCamRDTLabSelection{}
            clip=saved.clip
            expectedSource=saved.source
        }else{
            snapshot,exists:=l.catalogues[camera]
            selected,found:=snapshot.clips[token]
            if !exists||!found||snapshot.remaining<=0||!l.now().Before(snapshot.expires){
                report.Outcome="invalid-selection";return
            }
            // Consume before resolve/open, including failed/cancelled attempts.
            delete(snapshot.clips,token)
            snapshot.remaining--
            l.catalogues[camera]=snapshot
            clip=selected
            expectedSource=snapshot.source
        }
        if clip.Duration==0||int64(clip.Start)+int64(clip.Duration)>l.now().Add(-5*time.Minute).Unix(){
            report.Outcome="invalid-selection";return
        }
    }else if catalogue{
        delete(l.catalogues,camera)
    }else{
        l.selection=homeCamRDTLabSelection{}
    }
    report.Stage="resolve"
    raw,err:=l.resolve(ctx,camera)
    if err!=nil||raw==""{report.Outcome="source-unavailable";return}
    if ctx.Err()!=nil{report.Outcome=homeCamRDTLabOutcome(ctx,ctx.Err());return}
    source:=sha256.Sum256([]byte(raw))
    if (download||eventProbe||thumbnailProbe)&&source!=expectedSource{report.Outcome="source-changed";return}
    session,report.Stats,report.Stage,err=l.open(ctx,raw)
    if err!=nil||session==nil{
        if report.Stage=="handshake"||report.Stage=="auth"{report.LocalTeardown="local-closed"}
        report.Outcome=homeCamRDTLabOutcome(ctx,err)
        if err==nil{report.Outcome="failed"}
        return
    }
    if thumbnailProbe{
        report.Stage="thumbnail-response"
        probe,ok:=session.(interface{ ThumbnailProbe(context.Context,HomeCamRDTClip)(HomeCamRDTThumbnailProbe,error) })
        if !ok{report.Outcome="unavailable";return}
        report.ThumbnailShape,err=probe.ThumbnailProbe(ctx,clip)
        body:=report.ThumbnailShape.body
        report.ThumbnailShape.body=nil
        if err!=nil{report.Outcome=homeCamRDTLabOutcome(ctx,err);return}
        report.Stage="complete"
        report.Outcome=report.ThumbnailShape.Format
        if secondToken!=""{
            // Reuse only a fully framed successful response. Do not publish either
            // image to the gallery, since order alone cannot prove image identity.
            if report.Outcome!="jpeg-observed"{return}
            if ctx.Err()!=nil{report.Outcome=homeCamRDTLabOutcome(ctx,ctx.Err());return}
            if !l.now().Before(l.catalogues[camera].expires){report.Outcome="invalid-selection";return}
            report.Stage="second-thumbnail"
            other,e:=probe.ThumbnailProbe(ctx,secondClip)
            other.body=nil
            report.SecondThumbnail=&other
            if e!=nil{report.Outcome=homeCamRDTLabOutcome(ctx,e);return}
            if other.Format!="jpeg-observed"{report.Outcome=other.Format;return}
            report.PairSameJPEG=other.SHA256!=""&&other.SHA256==report.ThumbnailShape.SHA256
            report.Outcome="pair-observed"
            report.Stage="complete"
            return
        }
        if report.Outcome=="jpeg-observed"{out.Body=body}
        return
    }else if eventProbe{
        report.Stage="event-response"
        probe,ok:=session.(interface{ EventProbe(context.Context,HomeCamRDTClip)(HomeCamRDTEventShape,error) })
        if !ok{report.Outcome="unavailable";return}
        report.EventShape,err=probe.EventProbe(ctx,clip)
        if err!=nil{report.Outcome=homeCamRDTLabOutcome(ctx,err);return}
        report.Stage="complete"
        report.Outcome=report.EventShape.Format
        return
    }else if download{
        report.Stage="file"
        body,mode,err:=session.File(ctx,clip)
        if mode=="declared-length"||mode=="idle-unverified"{report.TransferMode=mode}
        if err!=nil{report.Outcome=homeCamRDTLabOutcome(ctx,err);return}
        report.Stage="candidate"
        candidate,err:=HomeCamRDTStrictCandidate(body,mode)
        if err!=nil{report.Outcome="candidate-unverified";return}
        report.Candidate=candidate
        if ms:=session.Stats().Timing.FileMS;ms>0{report.BytesPerSecond=int64(candidate.Bytes)*1000/ms}
        out.Body=body
    }else{
        report.Stage="index"
        clips,err:=session.Index(ctx)
        if err!=nil{report.Outcome=homeCamRDTLabOutcome(ctx,err);return}
        report.IndexCount=len(clips)
        report.CompletedCount=0
        now:=l.now()
        for _,c:=range clips{
            if c.Duration>0&&int64(c.Start)+int64(c.Duration)<=now.Add(-5*time.Minute).Unix(){report.CompletedCount++}
        }
        if catalogue{
            proposedCatalogue=homeCamRDTCatalogue{source:source,clips:make(map[string]HomeCamRDTClip),remaining:homeCamCatalogueAttempts}
            for i:=len(clips)-1;i>=0&&len(out.Catalogue)<homeCamCatalogueLimit;i--{
                c:=clips[i]
                if c.Duration==0||int64(c.Start)<1577836800||int64(c.Start)+int64(c.Duration)>now.Add(-5*time.Minute).Unix(){continue}
                if ctx.Err()!=nil{report.Outcome=homeCamRDTLabOutcome(ctx,ctx.Err());out.Catalogue=nil;return}
                var entropy [16]byte
                if _,err:=rand.Read(entropy[:]);err!=nil{report.Outcome="failed";out.Catalogue=nil;return}
                token:=hex.EncodeToString(entropy[:])
                proposedCatalogue.clips[token]=c
                out.Catalogue=append(out.Catalogue,HomeCamRDTCatalogueEntry{c.Start,c.Duration,c.RawFlags,token})
            }
            if len(out.Catalogue)==0{report.Outcome="no-completed";return}
        }else{
            clip,ok:=HomeCamRDTCompleted(clips,now)
            if !ok{report.Outcome="no-completed";return}
            var entropy [16]byte
            if _,err:=rand.Read(entropy[:]);err!=nil{report.Outcome="failed";return}
            proposed=homeCamRDTLabSelection{camera:camera,token:hex.EncodeToString(entropy[:]),clip:clip,source:source}
        }
    }
    report.Stage="complete"
    report.Outcome="ok"
    return
}

 // Aggregate-only observation of the documented CW400-family command 11
 // request. The 029b06 wire reply is NOT established; never publish events
 // or interpret a zero-length reply as "no detections".
 type HomeCamRDTEventShape struct {
     Format string
     Declared, Received, Frames, Skipped int
     ElapsedMS, FirstMS int64
     Records, Raw0, Raw1, UnknownType, OutsideHour, ReservedNonzero int
     Envelope string
     PrefixZero, TrailerZero bool
     Layouts []HomeCamRDTEventLayout
 }
 // Two size-compatible hypotheses from Alpha60. These are observations,
 // not a wire decoder: timestamp offset 0 and candidate type offset 8.
 type HomeCamRDTEventLayout struct {
     HeaderBytes, RecordBytes, Records, InHour, PlausibleTime, Raw0, Raw1, Other int
 }
 // The owner-provided directory sample corroborates IST local hour naming.
 // Explicit reference-device test only; no UTC/offset guessing or fallback.
 // Truncate on a wall-clock hour, not a UTC hour (IST is +05:30).
 func homeCamRDTEventLocalHour(clip HomeCamRDTClip)time.Time{
     t:=time.Unix(int64(clip.Start),0).In(time.FixedZone("IST",19800))
     return time.Date(t.Year(),t.Month(),t.Day(),t.Hour(),0,0,0,t.Location())
 }
 func(p *HomeCamRDT) EventProbe(ctx context.Context,clip HomeCamRDTClip)(shape HomeCamRDTEventShape,err error){
     started:=time.Now()
     shape.FirstMS=-1
     defer func(){shape.ElapsedMS=time.Since(started).Milliseconds()}()
     if err=ctx.Err();err!=nil{return}
     hour:=homeCamRDTEventLocalHour(clip)
     p.commandAttempted=rdtEventCommand
     // Related firmware's read-only hourly JSON; encrypted LE RDT framing
     // already used by this model for commands 1 and 6. No variant sweep.
     if err=p.send(rdtEventCommand,[]byte(`{"time":"`+hour.Format("2006010215")+`"}`));err!=nil{return}
     until:=started.Add(12*time.Second)
     shape,err=readHomeCamRDTEvent(func()([]byte,error){return p.chunk(ctx,until)},hour,started)
     return
 }
 func readHomeCamRDTEvent(next func()([]byte,error),hour,started time.Time)(shape HomeCamRDTEventShape,err error){
     shape.FirstMS=-1
     var body []byte
     header:=false
     for shape.Frames<128 {
         b,e:=next()
         if e!=nil{
             if !header&&errors.Is(e,errRDTShortEncrypted){shape.Frames++;shape.Skipped++;continue}
             if header{shape.Format="incomplete-response"}else{shape.Format="no-matching-header"}
             return shape,e
         }
         shape.Frames++
         if shape.FirstMS<0{shape.FirstMS=time.Since(started).Milliseconds()}
         if !header{
             if len(b)<8||binary.LittleEndian.Uint32(b)!=rdtEventCommand{shape.Skipped++;continue}
             header=true
             declared:=binary.LittleEndian.Uint32(b[4:])
             if declared>rdtEventLimit{shape.Format="oversize-response";return shape,nil}
             shape.Declared=int(declared)
             b=b[8:]
         }
         shape.Received+=len(b)
         // Two physical replies had exactly four surplus bytes, like RDT1/6.
         // Keep the entire bounded response; never discard unknown status.
         if shape.Received>shape.Declared+4{shape.Format="length-mismatch";return shape,nil}
         body=append(body,b...)
         if shape.Received==shape.Declared||shape.Received==shape.Declared+4{
             observeHomeCamEventEnvelope(body,hour,&shape)
             return shape,nil
         }
     }
     shape.Format="frame-limit"
     return shape,nil
 }
 func observeHomeCamEventEnvelope(body []byte,hour time.Time,shape *HomeCamRDTEventShape){
     payload:=body
     shape.Envelope="exact"
     if len(body)==shape.Declared+4{
         shape.PrefixZero=zeroBytes(body[:4])
         shape.TrailerZero=zeroBytes(body[len(body)-4:])
         if !shape.PrefixZero{
             shape.Envelope="extra-four-prefix-nonzero"
             shape.Format="unrecognized-envelope"
             return
         }
         shape.Envelope="extra-four-zero-prefix"
         payload=body[4:]
     }
     if len(payload)==0{shape.Format="empty-envelope";return}
     shape.Format="unrecognized-response"
     observeHomeCamEventDiskShape(payload,hour,shape)
     if shape.Format=="disk-shape-observed"{return}
     // Counts only, never label or export individual candidate events.
     // 1900 and 2380 are divisible by 20 and both equal 12 + N*32.
     for _,layout:=range [][2]int{{0,20},{12,32}}{
         head,stride:=layout[0],layout[1]
         if len(payload)<=head||(len(payload)-head)%stride!=0{continue}
         observed:=HomeCamRDTEventLayout{HeaderBytes:head,RecordBytes:stride,Records:(len(payload)-head)/stride}
         for i:=head;i<len(payload);i+=stride{
             stamp:=int64(binary.LittleEndian.Uint32(payload[i:]))
             if stamp>=1577836800&&stamp<=hour.Add(24*time.Hour).Unix(){observed.PlausibleTime++}
             if stamp>=hour.Unix()&&stamp<hour.Add(time.Hour).Unix(){observed.InHour++}
             switch binary.LittleEndian.Uint32(payload[i+8:]){case 0:observed.Raw0++;case 1:observed.Raw1++;default:observed.Other++}
         }
         shape.Layouts=append(shape.Layouts,observed)
     }
     if len(shape.Layouts)>0{shape.Format="candidate-layout-observed"}
 }
 // A disk signature match is evidence only, not a verified RDT decoder.
 // No raw bytes, event timestamps or images leave this function.
 func observeHomeCamEventDiskShape(body []byte,hour time.Time,shape *HomeCamRDTEventShape){
     if len(body)<128||len(body)>rdtEventLimit||(len(body)-128)%32!=0||
        !bytes.Equal(body[:8],[]byte("IMIEVENT"))||binary.LittleEndian.Uint32(body[8:])!=1{return}
     shape.Format="disk-shape-observed"
     shape.Records=(len(body)-128)/32
     for i:=128;i<len(body);i+=32{
         ts:=int64(binary.LittleEndian.Uint32(body[i:]))
         typ:=binary.LittleEndian.Uint32(body[i+8:])
         if ts<hour.Unix()||ts>=hour.Add(time.Hour).Unix(){shape.OutsideHour++}
         switch typ{case 0:shape.Raw0++;case 1:shape.Raw1++;default:shape.UnknownType++}
         if !bytes.Equal(body[i+4:i+8],make([]byte,4))||!bytes.Equal(body[i+12:i+32],make([]byte,20)){shape.ReservedNonzero++}
     }
 }

 // Offline thumbnail payload validation for the exact observed 029b06
 // 640x360 JPEG format. No RDT5 request/response contract is assumed.
 // This helper takes an already delimited candidate, never a wire frame.
 const homeCamThumbnailLimit=256<<10
 type HomeCamRDTThumbnailShape struct{Bytes,Width,Height int}
 func inspectHomeCamRDTThumbnail(body []byte)(HomeCamRDTThumbnailShape,error){
     var shape HomeCamRDTThumbnailShape
     if len(body)<4||len(body)>homeCamThumbnailLimit||body[0]!=0xff||body[1]!=0xd8||body[len(body)-2]!=0xff||body[len(body)-1]!=0xd9{return shape,errors.New("thumbnail boundary or size")}
     config,err:=jpeg.DecodeConfig(bytes.NewReader(body))
     if err!=nil||config.Width!=640||config.Height!=360{return shape,errors.New("thumbnail dimensions or header")}
     decoded,err:=jpeg.Decode(bytes.NewReader(body))
     if err!=nil||decoded.Bounds().Dx()!=640||decoded.Bounds().Dy()!=360{return shape,errors.New("thumbnail decode")}
     return HomeCamRDTThumbnailShape{Bytes:len(body),Width:config.Width,Height:config.Height},nil
 }

 // C400 IPC039A04 5.1.5_0379 static evidence: cmd5 reads timestamp
 // at request+8, resolves same historical path as cmd1, substitutes .jpeg,
 // and invokes same read-only file sender. 029b06 compatibility unverified.
 type HomeCamRDTThumbnailProbe struct {
     Format string
     Declared, Received, Frames, Skipped int
     FirstMS, ElapsedMS int64
     PrefixZero bool
     JPEG HomeCamRDTThumbnailShape
     SHA256 string
     body []byte // never serialized; detached before report retention
 }
 func(p *HomeCamRDT) ThumbnailProbe(ctx context.Context,clip HomeCamRDTClip)(shape HomeCamRDTThumbnailProbe,err error){
     started:=time.Now()
     shape.FirstMS=-1
     defer func(){shape.ElapsedMS=time.Since(started).Milliseconds()}()
     if err=ctx.Err();err!=nil{return}
     if clip.Duration==0||int64(clip.Start)<1577836800||int64(clip.Start)+int64(clip.Duration)>time.Now().Add(-5*time.Minute).Unix(){return shape,errors.New("thumbnail selection")}
     payload:=make([]byte,12)
     binary.LittleEndian.PutUint32(payload,clip.Start)
     p.commandAttempted=rdtThumbnailCommand
     if err=p.send(rdtThumbnailCommand,payload);err!=nil{return}
     until:=started.Add(12*time.Second)
     return readHomeCamRDTThumbnail(func()([]byte,error){return p.chunk(ctx,until)},started)
 }
 // Known file envelope: command, declared JPEG bytes, four-byte zero
 // status, original bytes. No idle guess, no searching arbitrary data for JPEG.
 func readHomeCamRDTThumbnail(next func()([]byte,error),started time.Time)(shape HomeCamRDTThumbnailProbe,err error){
     shape.FirstMS=-1
     var body []byte
     header:=false
     for shape.Frames<256{
         b,e:=next()
         if e!=nil{
             if !header&&errors.Is(e,errRDTShortEncrypted){shape.Frames++;shape.Skipped++;continue}
             if header{shape.Format="incomplete-response"}else{shape.Format="no-matching-header"}
             return shape,e
         }
         shape.Frames++
         if !header{
             if len(b)<8||binary.LittleEndian.Uint32(b)!=rdtThumbnailCommand{shape.Skipped++;continue}
             header=true
             shape.FirstMS=time.Since(started).Milliseconds()
             n:=binary.LittleEndian.Uint32(b[4:])
             if n>homeCamThumbnailLimit{shape.Format="oversize-response";return shape,nil}
             shape.Declared=int(n);b=b[8:]
             if n==0{shape.Received=len(b);shape.Format="empty-or-error-response";return shape,nil}
         }
         shape.Received+=len(b)
         if shape.Received>shape.Declared+4{shape.Format="length-mismatch";return shape,nil}
         body=append(body,b...)
         if shape.Received==shape.Declared+4{
             shape.PrefixZero=zeroBytes(body[:4])
             if !shape.PrefixZero{shape.Format="unrecognized-envelope";return shape,nil}
             jpg:=body[4:]
             shape.JPEG,e=inspectHomeCamRDTThumbnail(jpg)
             if e!=nil{shape.Format="jpeg-unverified";return shape,nil}
             sum:=sha256.Sum256(jpg)
             shape.SHA256=hex.EncodeToString(sum[:])
             shape.Format="jpeg-observed"
             shape.body=jpg
             return shape,nil
         }
     }
     shape.Format="frame-limit";return shape,nil
 }
