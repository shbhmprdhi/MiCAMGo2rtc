package xiaomi

import(
    "context"
    "crypto/sha256"
    "encoding/hex"
    "errors"
    "fmt"
    "io"
    "net"
    "net/http"
    "net/url"
    "os"
    "path/filepath"
    "sync"
    "time"

    "github.com/AlexxIT/go2rtc/internal/api"
    "github.com/AlexxIT/go2rtc/internal/app"
    "github.com/AlexxIT/go2rtc/internal/streams"
    "github.com/AlexxIT/go2rtc/pkg/core"
    "github.com/AlexxIT/go2rtc/pkg/xiaomi/miss"
)

var rdtMu sync.Mutex
var rdtLast time.Time

type rdtProbeProducer struct{core.Connection; p *miss.HomeCamRDT}
func(p *rdtProbeProducer) Start()error{return errors.New("rdt live disabled")}
func(p *rdtProbeProducer) Stop()error{p.p.Close();return nil}

type rdtResult struct{
    Stage string `json:"stage"`
    Clips int `json:"clips"`
    IndexMS int64 `json:"indexMs"`
    Bytes int `json:"bytes"`
    FileMS int64 `json:"fileMs"`
    Mode string `json:"mode"`
    Reason string `json:"reason"`
    SHA256 string `json:"sha256"`
}

func apiHomeCamRDT(w http.ResponseWriter,r *http.Request){
    q,err:=url.ParseQuery(r.URL.RawQuery)
    if err!=nil||r.Method!=http.MethodPost||r.ContentLength!=0||r.URL.RawPath!=""||len(q)!=1||len(q["src"])!=1||!app.IsHomeCamRegistrationStream(q.Get("src")){http.Error(w,"invalid RDT request",400);return}
    src:=q.Get("src")
    stream:=streams.Get(src)
    if stream==nil{http.Error(w,"camera unavailable",404);return}
    sources:=stream.Sources()
    if len(sources)!=1{http.Error(w,"camera unavailable",404);return}
    u,err:=url.Parse(sources[0])
    if err!=nil||!localCamera(u)||!cameraStreamMatches(src,u)||u.Query().Get("model")!=miss.HomeCamRDTModel{http.Error(w,"unsupported local model",422);return}
    if !rdtMu.TryLock(){http.Error(w,"RDT busy",409);return}
    defer rdtMu.Unlock()
    if time.Since(rdtLast)<time.Minute{http.Error(w,"RDT cooldown",429);return}
    raw,err:=offlineSource(u)
    if err!=nil{http.Error(w,"cached credentials unavailable",409);return}
    resolved,err:=url.Parse(raw)
    if err!=nil||resolved.Query().Get("vendor")!="cs2"{http.Error(w,"unsupported transport",422);return}
    // Require ordinary live playback to have accepted this cache entry in
    // this generation. The probe is not a stale-key test or renewal path.
    offlineMu.RLock()
    c,ok:=offlineCache[offlineKey(u)]
    ready:=ok&&c.validated&&!c.checking&&!c.blocked&&!c.rejected
    offlineMu.RUnlock()
    if !ready{http.Error(w,"view camera first",409);return}
    // The dedicated cache directory is supplied only by the native host.
    dir:=os.Getenv("HOMECAM_RDT_DIR")
    if dir==""||!filepath.IsAbs(dir){http.Error(w,"test storage unavailable",503);return}
    rdtLast=time.Now()
    ctx,cancel:=context.WithTimeout(r.Context(),75*time.Second);defer cancel()
    result:=rdtResult{Stage:"auth-failed",Mode:"none",Reason:"none"}
    producer,err:=dialCached(u,raw,func(s string)(core.Producer,error){
        p,e:=miss.OpenHomeCamRDT(ctx,s)
        if e!=nil{return nil,e}
        return &rdtProbeProducer{p:p},nil
    },app.SaveHomeCamSession)
    if err!=nil{result.Reason=rdtReason(err);rdtReport(w,result);return}
    defer producer.Stop()
    p:=producer.(*rdtProbeProducer).p
    defer func(){
        s:=p.Stats()
        fmt.Printf("homecam_rdt_wire frames %d rdt %d wirebytes %d messages %d variants %d skipped %d expected %d received %d file-expected %d file-received %d\n",s.Wire.Frames,s.Wire.RDTFrames,s.Wire.RDTBytes,s.Wire.Messages,s.Wire.HeaderVariants,s.Skipped,s.Expected,s.Received,s.FileExpected,s.FileReceived)
        if s.FileReceived>0{
            f:=s.Shape
            last:=f.Last;if last==""{last="none"}
            fmt.Printf("homecam_rdt_file prefix %d boxes %d parsed %d size %d last %s moov %t mdat %t eof %t\n",f.Prefix,f.Boxes,f.Parsed,f.BoxSize,last,f.Moov,f.Mdat,f.EOFBox)
        }
    }()
    started:=time.Now()
    clips,err:=p.Index(ctx)
    result.IndexMS=time.Since(started).Milliseconds()
    if err!=nil{result.Stage="index-failed";result.Reason=rdtReason(err);rdtReport(w,result);return}
    result.Clips=len(clips)
    clip,ok:=miss.HomeCamRDTCompleted(clips,time.Now())
    if !ok{result.Stage="no-completed-clip";rdtReport(w,result);return}
    started=time.Now()
    b,mode,err:=p.File(ctx,clip)
    result.FileMS=time.Since(started).Milliseconds()
    if err!=nil{result.Stage="file-failed";result.Reason=rdtReason(err);rdtReport(w,result);return}
    result.Bytes=len(b);result.Mode=mode
    if err=saveRDTProbe(dir,b);err!=nil{result.Stage="save-failed";result.Reason="storage";rdtReport(w,result);return}
    sum:=sha256.Sum256(b);result.SHA256=hex.EncodeToString(sum[:])
    result.Stage="candidate-saved"
    rdtReport(w,result)
}
func saveRDTProbe(dir string,b []byte)error{
    if err:=os.MkdirAll(dir,0700);err!=nil{return err}
    f,err:=os.CreateTemp(dir,"sample-*.part")
    if err!=nil{return err}
    name:=f.Name();defer os.Remove(name);defer f.Close()
    if _,err=f.Write(b);err!=nil{return err}
    if err=f.Sync();err!=nil{return err}
    if err=f.Close();err!=nil{return err}
    // Fixed app-private test slot; only replaces a previous test candidate.
    return os.Rename(name,filepath.Join(dir,"sample.mp4"))
}
// Fixed categories only. Never propagate wire text, host, or credential errors.
func rdtReason(err error)string{
    if err==nil{return "none"}
    if errors.Is(err,context.Canceled){return "cancelled"}
    if errors.Is(err,context.DeadlineExceeded){return "timeout"}
    var ne net.Error
    if errors.As(err,&ne)&&ne.Timeout(){return "timeout"}
    if errors.Is(err,io.EOF){return "closed"}
    switch err.Error(){
    case "rdt truncated frame","rdt truncated payload","rdt partial MP4 box","rdt partial MP4 size":return "truncated"
    case "rdt message limit","rdt buffer limit","rdt index size","rdt file limit","rdt request limit":return "limit"
    case "rdt invalid TCP frame":return "tcp-frame"
    case "rdt invalid frame":return "cs2-frame"
    case "rdt invalid data":return "cs2-data"
    case "rdt short command":return "short-command"
    case "rdt encrypted chunk too short":return "short-encrypted"
    case "rdt short index header":return "short-index"
    case "rdt short file header":return "short-file"
    case "rdt index excess":return "index-excess"
    case "rdt file excess":return "file-excess"
    case "rdt index format":return "index-format"
    case "rdt missing MP4 header":return "mp4-header"
    case "rdt MP4 prefix":return "mp4-prefix"
    case "rdt MP4 envelope":return "mp4-envelope"
    case "rdt invalid MP4 size","rdt MP4 zero size":return "mp4-size"
    case "rdt MP4 box exceeds file":return "mp4-truncated"
    case "rdt invalid ftyp":return "mp4-ftyp"
    case "rdt missing MP4 boxes":return "mp4-boxes"
    }
    stage,_:=sessionFailure(err)
    switch stage{case "key-material","transport","auth-write","auth-read","auth-unknown","auth-rejected":return stage}
    return "other"
}
func rdtReport(w http.ResponseWriter,v rdtResult){
    fmt.Printf("homecam_rdt %s clips %d index %d ms bytes %d file %d ms mode %s reason %s\n",v.Stage,v.Clips,v.IndexMS,v.Bytes,v.FileMS,v.Mode,v.Reason)
    api.ResponseJSON(w,v)
}
