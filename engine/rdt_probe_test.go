package miss
import("encoding/json";"strings";"errors";"crypto/sha256";"encoding/hex";"encoding/binary";"testing";"time";"io";"context";"bytes";"os";"image";"image/jpeg")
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

func TestHomeCamRDTIndexLength(t *testing.T){
    now:=time.Unix(1800000000,0)
    // These are synthetic bodies of the exact lengths observed on the two
    // cameras, not captured recordings or a hardware test.
    for _,declared:=range []uint32{81432,92224,81436,92228,0,4}{
        total,e:=homeCamRDTIndexLength(declared)
        if e!=nil{t.Fatal(declared,e)}
        body:=make([]byte,4)
        for i:=0;i<(total-4)/8;i++{
            body=binary.LittleEndian.AppendUint32(body,uint32(now.Unix()-600-int64(i)*60))
            body=binary.LittleEndian.AppendUint32(body,60)
        }
        header:=binary.LittleEndian.AppendUint32(nil,rdtIndexCommand)
        header=binary.LittleEndian.AppendUint32(header,declared)
        data:=append(header,body...)
        // Split the last four bytes into their own chunk so the parser must
        // not finish at the declared entry-only length.
        var chunks [][]byte
        for len(data)>4{
            n:=min(2048,len(data)-4)
            chunks=append(chunks,data[:n]);data=data[n:]
        }
        chunks=append(chunks,data)
        run:=func(in [][]byte)([]HomeCamRDTClip,error){
            p:=&HomeCamRDT{}
            return p.readIndex(func()([]byte,error){
                if len(in)==0{return nil,io.EOF}
                b:=in[0];in=in[1:];return b,nil
            },now)
        }
        clips,e:=run(chunks)
        if e!=nil||len(clips)!=(total-4)/8{t.Fatalf("declared %d: %d clips, %v",declared,len(clips),e)}
        if _,e=run(chunks[:len(chunks)-1]);e==nil{t.Fatal("missing final bytes accepted")}
        excess:=append([][]byte(nil),chunks...)
        excess[len(excess)-1]=append(append([]byte(nil),excess[len(excess)-1]...),0)
        if _,e=run(excess);e==nil{t.Fatal("arbitrary excess accepted")}
        if total>=12{
            bad:=append([]byte(nil),body...);bad[0]=1
            if _,e=run([][]byte{append(append([]byte(nil),header...),bad...)});e==nil{t.Fatal("invalid header accepted")}
        }
    }
    for _,n:=range []uint32{1,2,7,rdtIndexLimit,rdtIndexLimit+1,^uint32(0)}{
        if _,e:=homeCamRDTIndexLength(n);e==nil{t.Fatal("invalid length accepted",n)}
    }
}

func TestHomeCamRDTFileEnvelope(t *testing.T){
    body:=append(rdtTestBox("ftyp",[]byte("iso50000")),rdtTestBox("moov",[]byte{1,2,3,4})...)
    body=append(body,rdtTestBox("mdat",bytes.Repeat([]byte{42},4000))...)
    run:=func(declared int,raw []byte,split bool)([]byte,error){
        h:=binary.LittleEndian.AppendUint32(nil,rdtFileCommand)
        h=binary.LittleEndian.AppendUint32(h,uint32(declared))
        var chunks [][]byte
        if split{chunks=[][]byte{append(h,raw[:len(raw)-4]...),raw[len(raw)-4:]}}else{chunks=[][]byte{append(h,raw...)}}
        p:=&HomeCamRDT{}
        got,_,e:=p.readFile(func(time.Time)([]byte,error){
            if len(chunks)==0{return nil,os.ErrDeadlineExceeded}
            b:=chunks[0];chunks=chunks[1:];return b,nil
        },time.Now().Add(time.Minute),context.Background())
        return got,e
    }
    prefixed:=append(make([]byte,4),body...)
    for _,split:=range []bool{false,true}{
        for _,v:=range []struct{declared int;raw []byte}{
            {len(body),body},{len(body),prefixed},{len(prefixed),prefixed},
            {len(body),append(append([]byte(nil),body...),0,0,0,0)},
        }{
            got,e:=run(v.declared,v.raw,split)
            if e!=nil||!bytes.Equal(got,body){t.Fatalf("declared %d raw %d split %v: %v",v.declared,len(v.raw),split,e)}
        }
    }
    bad:=append([]byte{1,0,0,0},body...)
    if _,e:=run(len(body),bad,false);e==nil{t.Fatal("nonzero prefix accepted")}
    bad=append(append([]byte(nil),body...),1,2,3,4)
    if _,e:=run(len(body),bad,false);e==nil{t.Fatal("arbitrary suffix accepted")}
    if _,e:=run(len(body),body[:len(body)-4],false);e==nil{t.Fatal("short file accepted")}
    if _,e:=run(len(body),append(append([]byte(nil),body...),0,0,0,0,0),false);e==nil{t.Fatal("oversize accepted")}
}
func TestHomeCamRDTMP4EOF(t *testing.T){
    b:=append(rdtTestBox("ftyp",[]byte("iso50000")),rdtTestBox("moov",[]byte{1})...)
    b=append(b,0,0,0,0,'m','d','a','t',1,2,3)
    if _,_,e:=checkedHomeCamMP4(b,"declared-length");e!=nil{t.Fatal(e)}
    if _,_,e:=checkedHomeCamMP4(b,"idle-unverified");e==nil{t.Fatal("idle EOF-sized box accepted")}
}


// Synthetic catalogue; this is not hardware evidence.
func TestHomeCamRDTSelectCompleted(t *testing.T) {
    now := time.Unix(1800000000,0)
    clips := []HomeCamRDTClip{
        {Start:1799999700, Duration:60},
        {Start:1799999460, Duration:60, RawFlags:316},
        {Start:1799999400, Duration:60, RawFlags:60},
        {Start:1799999460, Duration:60, RawFlags:316},
        {Start:1799999520, Duration:60},
        {Start:1799999640, Duration:60},
    }
    got,e := HomeCamRDTSelectCompleted(clips,time.Unix(1799999430,0),time.Unix(1799999520,0),now,10)
    if e!=nil || len(got)!=2 || got[0].Start!=1799999400 || got[1].RawFlags!=316 {
        t.Fatalf("overlap, order, duplicate or flags: %v %v",got,e)
    }
    got,e=HomeCamRDTSelectCompleted(clips,time.Unix(1799999400,0),now,now,1)
    if e!=nil || len(got)!=1 || got[0].Start!=1799999400 {t.Fatal("batch limit")}
    got,e=HomeCamRDTSelectCompleted(clips,time.Unix(1799999640,0),now,now,10)
    if e!=nil || len(got)!=1 || got[0].Start!=1799999640 {t.Fatal("completed cutoff")}
    if _,e=HomeCamRDTSelectCompleted(clips,now,now,now,10);e==nil {t.Fatal("invalid range")}
    if _,e=HomeCamRDTSelectCompleted(clips,now.Add(-time.Hour),now,now,0);e==nil {t.Fatal("unbounded selection")}
    b:=make([]byte,4)
    b=binary.LittleEndian.AppendUint32(b,1799999460)
    b=binary.LittleEndian.AppendUint32(b,316)
    parsed,e:=parseHomeCamRDTIndex(b,now)
    if e!=nil || len(parsed)!=1 || parsed[0].RawFlags!=316 || parsed[0].Duration!=60 {t.Fatal("raw flags not preserved")}
}

func TestHomeCamRDTGateLivePriority(t *testing.T) {
    var g HomeCamArchiveGate
    ctx, finish, err := g.TryArchive(context.Background())
    if err != nil { t.Fatal(err) }
    if _, _, err := g.TryArchive(context.Background()); err == nil { t.Fatal("second archive admitted") }
    type result struct { release func(); err error }
    ready := make(chan result, 1)
    go func() { release, err := g.BeginLive(context.Background()); ready <- result{release, err} }()
    select {
    case <-ctx.Done():
    case <-time.After(time.Second): t.Fatal("archive not cancelled")
    }
    select {
    case <-ready: t.Fatal("live admitted before teardown")
    default:
    }
    if _, _, err := g.TryArchive(context.Background()); err == nil { t.Fatal("archive admitted during teardown") }
    finish()
    finish() // stale/double completion must not clear another lease
    var live result
    select {
    case live = <-ready:
    case <-time.After(time.Second): t.Fatal("live not admitted after teardown")
    }
    if live.err != nil { t.Fatal(live.err) }
    second, err := g.BeginLive(context.Background())
    if err != nil { t.Fatal(err) }
    live.release()
    live.release()
    if _, _, err := g.TryArchive(context.Background()); err == nil { t.Fatal("archive admitted while second live active") }
    second()
    _, next, err := g.TryArchive(context.Background())
    if err != nil { t.Fatal(err) }
    defer next()
    finish()
    if _, _, err := g.TryArchive(context.Background()); err == nil { t.Fatal("stale release cleared next lease") }
}

func TestHomeCamRDTGateTimeoutFailsClosed(t *testing.T) {
    var g HomeCamArchiveGate
    archive, finish, err := g.TryArchive(context.Background())
    if err != nil { t.Fatal(err) }
    defer finish()
    deadline, cancel := context.WithTimeout(context.Background(), 20*time.Millisecond)
    defer cancel()
    if release, err := g.BeginLive(deadline); err == nil || release != nil { t.Fatal("live admitted without teardown") }
    if archive.Err() == nil { t.Fatal("archive not cancelled") }
    if _, _, err := g.TryArchive(context.Background()); err == nil { t.Fatal("timeout cleared archive lease") }
    finish()
    release, err := g.BeginLive(context.Background())
    if err != nil { t.Fatal(err) }
    release()
    _, next, err := g.TryArchive(context.Background())
    if err != nil { t.Fatal(err) }
    next()
}

func TestHomeCamRDTGateParentCancellation(t *testing.T) {
    var g HomeCamArchiveGate
    parent, cancel := context.WithCancel(context.Background())
    ctx, finish, err := g.TryArchive(parent)
    if err != nil { t.Fatal(err) }
    defer finish()
    cancel()
    <-ctx.Done()
    if _, _, err := g.TryArchive(context.Background()); err == nil { t.Fatal("parent cancel released archive before teardown") }
    if release, err := g.BeginLive(parent); err == nil || release != nil { t.Fatal("cancelled live intent admitted") }
    finish()
    if _, _, err := g.TryArchive(parent); err == nil { t.Fatal("cancelled archive admitted") }
    _, release, err := g.TryArchive(context.Background())
    if err != nil { t.Fatal(err) }
    release()
}

func TestHomeCamRDTStrictCandidate(t *testing.T){
    b:=append(rdtTestBox("ftyp",[]byte("iso50000")),rdtTestBox("moov",[]byte{1})...)
    b=append(b,rdtTestBox("mdat",[]byte{1,2,3,4})...)
    result,err:=HomeCamRDTStrictCandidate(b,"declared-length")
    want:=sha256.Sum256(b)
    if err!=nil||result.Bytes!=len(b)||result.SHA256!=hex.EncodeToString(want[:]){t.Fatal("candidate checksum",err)}
    if _,err=HomeCamRDTStrictCandidate(b,"idle-unverified");err==nil{t.Fatal("idle candidate promoted")}
    if _,err=HomeCamRDTStrictCandidate(b[:len(b)-1],"declared-length");err==nil{t.Fatal("truncated candidate promoted")}
    if _,err=HomeCamRDTStrictCandidate(append([]byte{0,0,0,0},b...),"declared-length");err==nil{t.Fatal("unexpected envelope in candidate")}
}

type homeCamRDTLabFake struct {
    clips []HomeCamRDTClip
    body []byte
    mode string
    stats HomeCamRDTStats
    indexCalls,fileCalls,closeCalls,eventCalls int
    file func(context.Context)([]byte,string,error)
    closeHook func()
    pictureHook func()
    pictureCalls int
}
func(f *homeCamRDTLabFake) Index(context.Context)([]HomeCamRDTClip,error){f.indexCalls++;return f.clips,nil}
func(f *homeCamRDTLabFake) File(ctx context.Context,_ HomeCamRDTClip)([]byte,string,error){
    f.fileCalls++
    if f.file!=nil{return f.file(ctx)}
    return f.body,f.mode,nil
}
func(f *homeCamRDTLabFake) ThumbnailProbe(context.Context,HomeCamRDTClip)(HomeCamRDTThumbnailProbe,error){
    f.pictureCalls++
    if f.pictureHook!=nil{f.pictureHook()}
    return HomeCamRDTThumbnailProbe{Format:"jpeg-observed",JPEG:HomeCamRDTThumbnailShape{Bytes:123,Width:640,Height:360},body:make([]byte,123)},nil
}
func(f *homeCamRDTLabFake) EventProbe(context.Context,HomeCamRDTClip)(HomeCamRDTEventShape,error){
    f.eventCalls++
    return HomeCamRDTEventShape{Format:"disk-shape-observed",Records:2,Raw0:1,Raw1:1},nil
}
func(f *homeCamRDTLabFake) Stats()HomeCamRDTStats{return f.stats}
func(f *homeCamRDTLabFake) Close(){f.closeCalls++;if f.closeHook!=nil{f.closeHook()}}
func homeCamRDTLabFixture()(*HomeCamRDTLab,*homeCamRDTLabFake,*int,*time.Time){
    now:=time.Unix(1800000000,0)
    b:=append(rdtTestBox("ftyp",[]byte("iso50000")),rdtTestBox("moov",[]byte{1})...)
    b=append(b,rdtTestBox("mdat",[]byte{1,2,3,4})...)
    f:=&homeCamRDTLabFake{body:b,mode:"declared-length",clips:[]HomeCamRDTClip{{Start:1799999500,Duration:60},{Start:1799999900,Duration:60}}}
    f.stats.Timing=unknownHomeCamRDTTiming()
    f.stats.Timing.FileMS=10
    resolves:=0
    l:=NewHomeCamRDTLab(&HomeCamArchiveGate{},func(context.Context,string)(string,error){resolves++;return "private-source",nil})
    l.now=func()time.Time{return now}
    l.open=func(context.Context,string)(homeCamRDTLabSession,HomeCamRDTStats,string,error){return f,f.stats,"auth",nil}
    return l,f,&resolves,&now
}
func TestHomeCamRDTLabSeparateOperations(t *testing.T){
    l,f,resolves,_:=homeCamRDTLabFixture()
    ctx:=context.Background()
    index:=l.Index(ctx,"private-camera")
    if index.Report.Outcome!="ok"||index.Report.IndexCount!=2||index.Report.CompletedCount!=1||index.Selection==""||len(index.Body)!=0||f.indexCalls!=1||f.fileCalls!=0||f.closeCalls!=1{t.Fatal("index performed unexpected work",index.Report)}
    if r:=l.Download(ctx,"other-camera",index.Selection);r.Report.Outcome!="invalid-selection"||*resolves!=1{t.Fatal("cross-camera selection accepted")}
    got:=l.Download(ctx,"private-camera",index.Selection)
    if got.Report.Outcome!="ok"||got.Report.LocalTeardown!="local-closed"||len(got.Body)!=len(f.body)||got.Report.BytesPerSecond<=0||f.indexCalls!=1||f.fileCalls!=1||f.closeCalls!=2||*resolves!=2{t.Fatal("download unexpected work",got.Report)}
    if r:=l.Download(ctx,"private-camera",index.Selection);r.Report.Outcome!="invalid-selection"||*resolves!=2{t.Fatal("selection replay")}
    encoded,err:=json.Marshal(index)
    if err!=nil||strings.Contains(string(encoded),index.Selection)||strings.Contains(string(encoded),"private-camera")||strings.Contains(string(encoded),"private-source"){t.Fatal("report leaked private data")}
    encoded,err=json.Marshal(got)
    if err!=nil||strings.Contains(string(encoded),"\"Body\"")||strings.Contains(string(encoded),"\"Selection\""){t.Fatal("report serialized private body or selection")}
}
func TestHomeCamRDTLabExpiredAndUnverified(t *testing.T){
    l,f,resolves,now:=homeCamRDTLabFixture()
    ctx:=context.Background()
    index:=l.Index(ctx,"camera")
    *now=now.Add(5*time.Minute)
    if r:=l.Download(ctx,"camera",index.Selection);r.Report.Outcome!="invalid-selection"||*resolves!=1{t.Fatal("expired selection dialed")}
    index=l.Index(ctx,"camera")
    f.mode="idle-unverified"
    got:=l.Download(ctx,"camera",index.Selection)
    if got.Report.Outcome!="candidate-unverified"||len(got.Body)!=0||got.Report.Candidate.SHA256!=""{t.Fatal("unverified body published")}
    if r:=l.Download(ctx,"camera",index.Selection);r.Report.Outcome!="invalid-selection"{t.Fatal("failure allowed retry")}
}
func TestHomeCamRDTLabFailuresAndBusy(t *testing.T){
    l,_,resolves,_:=homeCamRDTLabFixture()
    ctx:=context.Background()
    release,err:=l.gate.BeginLive(ctx)
    if err!=nil{t.Fatal(err)}
    if r:=l.Index(ctx,"camera");r.Report.Outcome!="busy"||*resolves!=0{t.Fatal("live did not block archive")}
    release()
    l.open=func(context.Context,string)(homeCamRDTLabSession,HomeCamRDTStats,string,error){
        stats:=HomeCamRDTStats{Timing:unknownHomeCamRDTTiming()}
        stats.Timing.HandshakeMS=17
        stats.Timing.AuthMS=22
        return nil,stats,"auth",errors.Join(ErrHomeCamAuthUnknown,errors.New("secret-detail"))
    }
    r:=l.Index(ctx,"camera")
    encoded,_:=json.Marshal(r)
    if r.Report.Outcome!="auth-unknown"||r.Report.Stage!="auth"||r.Report.Stats.Timing.AuthMS!=22||strings.Contains(string(encoded),"secret-detail"){t.Fatal("failed auth report",r.Report)}
    if r.Selection!=""||len(r.Body)!=0{t.Fatal("failed open published result")}
}
func TestHomeCamRDTLabCancellationWaitsForTeardown(t *testing.T){
    l,f,_,_:=homeCamRDTLabFixture()
    ctx:=context.Background()
    index:=l.Index(ctx,"camera")
    entered:=make(chan struct{})
    closing:=make(chan struct{})
    finish:=make(chan struct{})
    f.file=func(c context.Context)([]byte,string,error){close(entered);<-c.Done();return nil,"",c.Err()}
    f.closeHook=func(){close(closing);<-finish}
    done:=make(chan HomeCamRDTLabResult,1)
    go func(){done<-l.Download(ctx,"camera",index.Selection)}()
    select{case <-entered:case <-time.After(time.Second):t.Fatal("download not entered")}
    live:=make(chan func(),1)
    go func(){r,_:=l.gate.BeginLive(ctx);live<-r}()
    select{case <-closing:case <-time.After(time.Second):t.Fatal("cancel did not reach close")}
    select{case <-live:t.Fatal("live admitted before teardown");default:}
    close(finish)
    select{case r:=<-done:if r.Report.Outcome!="cancelled"||r.Report.LocalTeardown!="local-closed"||len(r.Body)!=0{t.Fatal("cancelled result",r.Report)};case <-time.After(time.Second):t.Fatal("download not finished")}
    select{case release:=<-live:if release==nil{t.Fatal("live not admitted")};release();case <-time.After(time.Second):t.Fatal("live blocked after close")}
}

func TestHomeCamRDTLabSourceValidation(t *testing.T){
    for _,raw:=range []string{
        "xiaomi://192.168.1.2?did=1&vendor=cs2&model=chuangmi.camera.029b06",
        "xiaomi://account@8.8.8.8?did=1&vendor=cs2&model=chuangmi.camera.029b06",
        "xiaomi://account@192.168.1.2?vendor=cs2&model=chuangmi.camera.029b06",
    }{
        session,stats,stage,err:=openHomeCamRDTObserved(context.Background(),raw)
        if session!=nil||err==nil||stage!="validate"||stats.Timing.HandshakeMS!=-1{t.Fatal("invalid source reached dial")}
    }
    // Match the existing offline cache contract: userinfo and exact DID are
    // required, but absent key material must still stop before any dial.
    session,stats,stage,err:=openHomeCamRDTObserved(context.Background(),"xiaomi://account@192.168.1.2?did=1&vendor=cs2&model=chuangmi.camera.029b06")
    if session!=nil||!errors.Is(err,ErrHomeCamKeyMaterial)||stage!="validate"||stats.Timing.HandshakeMS!=-1{t.Fatal("valid identity did not reach key validation")}
}

func TestHomeCamRDTCatalogueSelection(t *testing.T){
    l,f,resolves,now:=homeCamRDTLabFixture()
    ctx:=context.Background()
    f.clips=[]HomeCamRDTClip{{Start:1799999000,Duration:60,RawFlags:3},{Start:1799999100,Duration:60},{Start:1799999200,Duration:60},{Start:1799999300,Duration:60},{Start:1799999400,Duration:60},{Start:1799999500,Duration:60},{Start:1799999900,Duration:60}}
    cat:=l.Catalogue(ctx,"a")
    if cat.Report.Outcome!="ok"||len(cat.Catalogue)!=6||f.fileCalls!=0||cat.Catalogue[0].Start!=1799999500{t.Fatal("catalogue",cat.Report)}
    raw,_:=json.Marshal(cat);if strings.Contains(string(raw),cat.Catalogue[0].Token)||strings.Contains(string(raw),"1799999300"){t.Fatal("private metadata in report")}
    other:=l.Catalogue(ctx,"b")
    if l.Download(ctx,"b",cat.Catalogue[0].Token).Report.Outcome!="invalid-selection"||*resolves!=2{t.Fatal("wrong camera")}
    for i:=0;i<5;i++{if l.Download(ctx,"a",cat.Catalogue[i].Token).Report.Outcome!="ok"{t.Fatal("valid distinct clip")}}
    if l.Download(ctx,"a",cat.Catalogue[0].Token).Report.Outcome!="invalid-selection"||l.Download(ctx,"a",cat.Catalogue[5].Token).Report.Outcome!="invalid-selection"{t.Fatal("replay or quota")}
    for i:=0;i<5;i++{if l.Download(ctx,"b",other.Catalogue[i].Token).Report.Outcome!="ok"{t.Fatal("second camera snapshot lost")}}
    if l.Download(ctx,"b",other.Catalogue[5].Token).Report.Outcome!="invalid-selection"||f.fileCalls!=10{t.Fatal("second camera quota or unexpected download")}
    cat=l.Catalogue(ctx,"a")
    *now=now.Add(15*time.Minute)
    if l.Download(ctx,"a",cat.Catalogue[0].Token).Report.Outcome!="invalid-selection"{t.Fatal("expiry")}
    cat=l.Catalogue(ctx,"a")
    l.resolve=func(context.Context,string)(string,error){return "changed-source",nil}
    if l.Download(ctx,"a",cat.Catalogue[0].Token).Report.Outcome!="source-changed"{t.Fatal("stale source")}
}

func TestHomeCamRDTIndexShape(t *testing.T) {
    now:=time.Unix(1800000000,0)
    b:=make([]byte,4)
    for _,v:=range [][2]uint32{
        {1799999500,60},{1799999600,316},{1799999600,60},
        {1799999700,0x23c},{1799999800,0},{1,60},{1800000301,60},
    } {
        b=binary.LittleEndian.AppendUint32(b,v[0])
        b=binary.LittleEndian.AppendUint32(b,v[1])
    }
    clips,shape,err:=parseHomeCamRDTIndexObserved(b,now)
    want:=HomeCamRDTIndexShape{Parsed:true,Records:7,Accepted:2,RawBit8Set:1,RawBit8Clear:1,RejectedUnknownFlags:1,RejectedZeroDuration:1,RejectedTimeRange:2,RejectedDuplicate:1}
    if err!=nil||shape!=want||len(clips)!=2||clips[1].RawFlags!=316{t.Fatalf("shape=%+v, err=%v",shape,err)}
    header:=binary.LittleEndian.AppendUint32(nil,rdtIndexCommand)
    header=binary.LittleEndian.AppendUint32(header,uint32(len(b)))
    p:=&HomeCamRDT{}
    _,err=p.readIndex(func()([]byte,error){return append(header,b...),nil},now)
    if err!=nil||p.indexShape!=want{t.Fatal("shape not carried to report")}
    raw,err:=json.Marshal(HomeCamRDTStats{IndexShape:p.indexShape,CommandAttempted:rdtIndexCommand})
    if err!=nil||strings.Contains(string(raw),"1799999500")||strings.Contains(string(raw),"1799999600")||!strings.Contains(string(raw),"\"RawBit8Set\":1"){t.Fatal("invalid aggregate report")}
    _,empty,err:=parseHomeCamRDTIndexObserved(make([]byte,4),now)
    if err!=nil||!empty.Parsed||empty.Records!=0{t.Fatal("valid empty index")}
    _,invalid,err:=parseHomeCamRDTIndexObserved([]byte{1,0,0,0},now)
    if err==nil||invalid.Parsed{t.Fatal("invalid index represented as parsed")}
}

func TestHomeCamRDTEventShape(t *testing.T){
    hour:=homeCamRDTEventLocalHour(HomeCamRDTClip{Start:1800000000})
    if hour.Minute()!=0||hour.Unix()>1800000000||hour.Add(time.Hour).Unix()<=1800000000{t.Fatal("local hour")}
    b:=make([]byte,128+3*32)
    copy(b,[]byte("IMIEVENT"));binary.LittleEndian.PutUint32(b[8:],1)
    for i,typ:=range []uint32{0,1,17}{
        binary.LittleEndian.PutUint32(b[128+i*32:],uint32(hour.Unix()+60))
        binary.LittleEndian.PutUint32(b[136+i*32:],typ)
    }
    header:=binary.LittleEndian.AppendUint32(nil,rdtEventCommand)
    header=binary.LittleEndian.AppendUint32(header,uint32(len(b)))
    chunks:=[][]byte{append(header,b[:50]...),b[50:]}
    shape,e:=readHomeCamRDTEvent(func()([]byte,error){if len(chunks)==0{return nil,io.EOF};c:=chunks[0];chunks=chunks[1:];return c,nil},hour,time.Now())
    if e!=nil||shape.Format!="disk-shape-observed"||shape.Records!=3||shape.Raw0!=1||shape.Raw1!=1||shape.UnknownType!=1||shape.OutsideHour!=0{t.Fatal(shape,e)}
    raw,_:=json.Marshal(shape)
    if strings.Contains(string(raw),"IMIEVENT")||strings.Contains(string(raw), "1800000000"){t.Fatal("raw data in report")}
    shape=HomeCamRDTEventShape{Format:"unrecognized-response"}
    observeHomeCamEventDiskShape(b[:len(b)-1],hour,&shape)
    if shape.Records!=0||shape.Format!="unrecognized-response"{t.Fatal("partial record accepted")}
    oversize:=binary.LittleEndian.AppendUint32(nil,rdtEventCommand)
    oversize=binary.LittleEndian.AppendUint32(oversize,rdtEventLimit+1)
    shape,e=readHomeCamRDTEvent(func()([]byte,error){return oversize,nil},hour,time.Now())
    if e!=nil||shape.Format!="oversize-response"{t.Fatal("size guard",shape,e)}
    chunks=[][]byte{append(header,b[:10]...)}
    shape,e=readHomeCamRDTEvent(func()([]byte,error){if len(chunks)==0{return nil,io.EOF};c:=chunks[0];chunks=chunks[1:];return c,nil},hour,time.Now())
    if e==nil||shape.Format!="incomplete-response"||shape.Received!=10||shape.Records!=0{t.Fatal("truncation",shape,e)}
}
func TestHomeCamRDTEventAdmission(t *testing.T){
    l,f,resolves,_:=homeCamRDTLabFixture()
    ctx:=context.Background()
    cat:=l.Catalogue(ctx,"a")
    token:=cat.Catalogue[0].Token
    if l.EventProbe(ctx,"b",token).Report.Outcome!="invalid-selection"||*resolves!=1{t.Fatal("cross-camera probe")}
    if got:=l.EventProbe(ctx,"a",token);got.Report.Outcome!="disk-shape-observed"||len(got.Body)!=0||got.Selection!=""||got.Report.EventShape.Records!=2{t.Fatal("event report",got.Report)}
    if l.EventProbe(ctx,"a",token).Report.Outcome!="invalid-selection"||f.eventCalls!=1{t.Fatal("probe replay")}
    if l.Download(ctx,"a",token).Report.Outcome!="ok"||f.fileCalls!=1{t.Fatal("probe consumed download")}
}

func TestHomeCamRDTEventFourByteEnvelope(t *testing.T){
    hour:=homeCamRDTEventLocalHour(HomeCamRDTClip{Start:1800000000})
    for _,size:=range []int{1900,2380}{
        // Synthetic 12+N*32 hypothesis, not captured camera contents.
        payload:=make([]byte,size)
        for i:=12;i<size;i+=32{binary.LittleEndian.PutUint32(payload[i:],uint32(hour.Unix()+60));binary.LittleEndian.PutUint32(payload[i+8:],1)}
        header:=binary.LittleEndian.AppendUint32(nil,rdtEventCommand)
        header=binary.LittleEndian.AppendUint32(header,uint32(size))
        makeBody:=func(prefix byte)[]byte{return append([]byte{prefix,0,0,0},payload...)}
        for _,prefix:=range []byte{0,7}{
            body:=makeBody(prefix)
            chunks:=[][]byte{append(append([]byte(nil),header...),body[:50]...),body[50:]}
            shape,e:=readHomeCamRDTEvent(func()([]byte,error){if len(chunks)==0{return nil,io.EOF};c:=chunks[0];chunks=chunks[1:];return c,nil},hour,time.Now())
            if e!=nil||shape.Received!=size+4||shape.Declared!=size||shape.Records!=0{t.Fatal(shape,e)}
            if prefix==0{
                if shape.Envelope!="extra-four-zero-prefix"||shape.Format!="candidate-layout-observed"||len(shape.Layouts)!=2||shape.Layouts[1].InHour!=shape.Layouts[1].Records||shape.Layouts[1].Raw1!=shape.Layouts[1].Records{t.Fatal(shape)}
            }else if shape.Format!="unrecognized-envelope"||len(shape.Layouts)!=0{t.Fatal("nonzero prefix accepted",shape)}
        }
        excess:=append(append(append([]byte(nil),header...),makeBody(0)...),0)
        shape,e:=readHomeCamRDTEvent(func()([]byte,error){return excess,nil},hour,time.Now())
        if e!=nil||shape.Format!="length-mismatch"{t.Fatal(shape,e)}
    }
}
func TestHomeCamRDTGateBlockReason(t *testing.T){
    l,_,resolves,_:=homeCamRDTLabFixture()
    l.gate.BlockArchiveAt("failed-dial-media-probe")
    l.gate.BlockArchiveAt("live-close-error")
    got:=l.Catalogue(context.Background(),"a").Report
    if got.Outcome!="live-closure-unconfirmed"||got.AdmissionBlockReason!="failed-dial-media-probe"||*resolves!=0{t.Fatal(got)}
    var g HomeCamArchiveGate
    g.BlockArchiveAt("private arbitrary value")
    if g.ArchiveBlockReason()!="unknown"{t.Fatal("unsafe reason")}
}

func TestHomeCamRDTThumbnailOffline(t *testing.T){
    var out bytes.Buffer
    if e:=jpeg.Encode(&out,image.NewRGBA(image.Rect(0,0,640,360)),nil);e!=nil{t.Fatal(e)}
    b:=out.Bytes()
    shape,e:=inspectHomeCamRDTThumbnail(b)
    if e!=nil||shape.Bytes!=len(b)||shape.Width!=640||shape.Height!=360{t.Fatal(shape,e)}
    for _,bad:=range [][]byte{nil,b[:len(b)-1],append([]byte{0},b...),append(append([]byte(nil),b...),0),make([]byte,homeCamThumbnailLimit+1),{0xff,0xd8,0xff,0xd9}}{
        if _,e=inspectHomeCamRDTThumbnail(bad);e==nil{t.Fatal("invalid candidate accepted")}
    }
    out.Reset()
    if e=jpeg.Encode(&out,image.NewRGBA(image.Rect(0,0,320,180)),nil);e!=nil{t.Fatal(e)}
    if _,e=inspectHomeCamRDTThumbnail(out.Bytes());e==nil{t.Fatal("unexpected dimensions accepted")}
}

func TestHomeCamRDTThumbnailWire(t *testing.T){
    var out bytes.Buffer
    if e:=jpeg.Encode(&out,image.NewRGBA(image.Rect(0,0,640,360)),nil);e!=nil{t.Fatal(e)}
    jpg:=out.Bytes()
    header:=binary.LittleEndian.AppendUint32(nil,rdtThumbnailCommand)
    header=binary.LittleEndian.AppendUint32(header,uint32(len(jpg)))
    frame:=append(append(header,0,0,0,0),jpg...)
    chunks:=[][]byte{frame[:24],frame[24:]}
    shape,e:=readHomeCamRDTThumbnail(func()([]byte,error){if len(chunks)==0{return nil,io.EOF};c:=chunks[0];chunks=chunks[1:];return c,nil},time.Now())
    sum:=sha256.Sum256(jpg)
    if e!=nil||shape.Format!="jpeg-observed"||shape.Received!=len(jpg)+4||shape.JPEG.Width!=640||shape.SHA256!=hex.EncodeToString(sum[:])||!bytes.Equal(shape.body,jpg){t.Fatal(shape,e)}
    for _,bad:=range [][]byte{append(append([]byte(nil),frame...),0),append(append([]byte(nil),frame[:8]...),append([]byte{1,0,0,0},jpg...)...)}{
        shape,e=readHomeCamRDTThumbnail(func()([]byte,error){return bad,nil},time.Now())
        if e!=nil||shape.SHA256!=""||shape.Format=="jpeg-observed"{t.Fatal("invalid reply",shape,e)}
    }
    chunks=[][]byte{frame[:len(frame)-1]}
    shape,e=readHomeCamRDTThumbnail(func()([]byte,error){if len(chunks)==0{return nil,io.EOF};c:=chunks[0];chunks=chunks[1:];return c,nil},time.Now())
    if e==nil||shape.Format!="incomplete-response"||shape.SHA256!=""{t.Fatal(shape,e)}
}
func TestHomeCamRDTThumbnailAdmission(t *testing.T){
    l,f,resolves,_:=homeCamRDTLabFixture()
    ctx:=context.Background()
    cat:=l.Catalogue(ctx,"a");token:=cat.Catalogue[0].Token
    if l.ThumbnailProbe(ctx,"b",token).Report.Outcome!="invalid-selection"||*resolves!=1{t.Fatal("cross camera")}
    got:=l.ThumbnailProbe(ctx,"a",token)
    if got.Report.Outcome!="jpeg-observed"||got.Report.ThumbnailShape.JPEG.Width!=640||len(got.Body)!=123||got.Report.ThumbnailShape.body!=nil||got.Selection!=""{t.Fatal(got.Report)}
    if l.ThumbnailProbe(ctx,"a",token).Report.Outcome!="invalid-selection"{t.Fatal("replay")}
    if l.EventProbe(ctx,"a",token).Report.Outcome!="disk-shape-observed"{t.Fatal("event allowance consumed")}
    if l.Download(ctx,"a",token).Report.Outcome!="ok"||f.fileCalls!=1{t.Fatal("download allowance consumed")}
}

func TestHomeCamRDTThumbnailBoundedBatch(t *testing.T){
    l,f,resolves,_:=homeCamRDTLabFixture()
    ctx:=context.Background()
    f.clips=nil
    for i:=0;i<=homeCamThumbnailAttempts;i++{f.clips=append(f.clips,HomeCamRDTClip{Start:1799989000+uint32(i)*60,Duration:60})}
    cat:=l.Catalogue(ctx,"a")
    if len(cat.Catalogue)!=homeCamThumbnailAttempts+1{t.Fatal("fixture",cat.Report)}
    for i:=0;i<homeCamThumbnailAttempts;i++{if got:=l.ThumbnailProbe(ctx,"a",cat.Catalogue[i].Token);got.Report.Outcome!="jpeg-observed"{t.Fatal("distinct preview",got.Report)}}
    before:=*resolves
    if got:=l.ThumbnailProbe(ctx,"a",cat.Catalogue[homeCamThumbnailAttempts].Token);got.Report.Outcome!="invalid-selection"||*resolves!=before{t.Fatal("preview quota",got.Report)}
    if got:=l.Download(ctx,"a",cat.Catalogue[homeCamThumbnailAttempts].Token);got.Report.Outcome!="ok"{t.Fatal("preview quota consumed download",got.Report)}
}

func TestHomeCamTwoPicturesOneSession(t *testing.T) {
    for _,cancelFirst:=range []bool{false,true}{
        l,f,resolves,_:=homeCamRDTLabFixture()
        f.clips=append(f.clips,HomeCamRDTClip{Start:1799999400,Duration:60})
        ctx,cancel:=context.WithCancel(context.Background())
        c:=l.Catalogue(ctx,"a").Catalogue
        if len(c)!=2{t.Fatal(len(c))}
        a,b:=c[0].Token,c[1].Token
        for _,bad:=range []string{a+a,a+"00000000000000000000000000000000"}{
            if l.ThumbnailProbe(ctx,"a",bad).Report.Outcome!="invalid-selection"{t.Fatal("admission")}
        }
        if cancelFirst{f.pictureHook=cancel}
        r:=l.ThumbnailProbe(ctx,"a",a+b)
        cancel()
        if *resolves!=2||f.closeCalls!=2||len(r.Body)!=0||r.Report.Operation!="thumbnail-pair"||r.Report.ThumbnailShape.body!=nil{t.Fatal("session or image leak",r.Report)}
        if cancelFirst{
            if f.pictureCalls!=1||r.Report.Outcome!="cancelled"{t.Fatal("continued",r.Report)}
        }else if f.pictureCalls!=2||r.Report.Outcome!="pair-observed"||r.Report.SecondThumbnail==nil||r.Report.SecondThumbnail.body!=nil{t.Fatal("pair",r.Report)}
        for _,used:=range []string{a,b}{
            if l.ThumbnailProbe(context.Background(),"a",used).Report.Outcome!="invalid-selection"{t.Fatal("replay")}
        }
    }
}
