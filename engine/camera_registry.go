package xiaomi

import (
    "context"
    "encoding/binary"
    "encoding/json"
    "io"
    "strconv"
    "errors"
    "crypto/sha256"
    "encoding/hex"
    "net/http"
    "net/url"
    "sort"
    "strings"
    "sync"
    "time"
    "unicode/utf8"

    "github.com/AlexxIT/go2rtc/internal/api"
    "github.com/AlexxIT/go2rtc/internal/app"
    "github.com/AlexxIT/go2rtc/internal/streams"
    "github.com/AlexxIT/go2rtc/pkg/xiaomi/miss"
)

type cameraCard struct {
    ID string `json:"id"`
    DiagnosticSlot int `json:"diagnosticSlot"`
    Name string `json:"name"`
    Model string `json:"model"`
    HD string `json:"hd"`
    SD string `json:"sd"`
    Ready bool `json:"ready"`
    SessionState string `json:"sessionState"`
    Candidates []string `json:"candidates"`
    MotorCandidate bool `json:"motorCandidate"`
}

var registryMu sync.Mutex
var cameraNames = map[string]string{}

// Anonymous process-local ordinals. Never emit the actual identity, and never
// recycle a slot during an engine generation (including cache pruning).
type diagnosticSlots struct { mu sync.Mutex; slots map[string]int }
var cameraDiagnosticSlots diagnosticSlots
func (d *diagnosticSlots) slot(id string) int {
    d.mu.Lock(); defer d.mu.Unlock()
    if n,ok:=d.slots[id];ok{return n}
    if len(d.slots)>=9999{return 0}
    if d.slots==nil{d.slots=make(map[string]int)}
    n:=len(d.slots)+1;d.slots[id]=n;return n
}

func InitHomeCamRegistry() {
    var cfg struct {
        Names map[string]string `yaml:"homecam"`
        Sessions map[string]savedSession `yaml:"homecam_sessions"`
    }
    app.LoadConfig(&cfg)
    if cfg.Names!=nil {cameraNames=cfg.Names}
    now:=time.Now()
    restoreOfflineSessions(cfg.Sessions,streams.GetAllSources(),now)
    // Prune malformed or over-retention records, not simply one-hour-old keys.
    for id,entry:=range cfg.Sessions {
        if _,ok:=decodeSavedSession(entry,nil,now);!ok&&app.IsHomeCamRegistrationStream("hc_"+id+"_hd") {
            if err:=app.SaveHomeCamSession(id,nil);err!=nil {log.Warn().Msg("homecam expired session cleanup failed")}
        }
    }
    api.HandleFunc("api/homecam/cameras", apiHomeCamCameras)
    api.HandleFunc("api/homecam/motor", apiHomeCamMotor)
    api.HandleFunc("api/homecam/protocol", apiHomeCamProtocol)
    api.HandleFunc("api/homecam/warm", apiHomeCamWarm)
    api.HandleFunc("api/homecam/native", apiHomeCamNative)
    api.HandleFunc("api/homecam/benchmark-memory", apiHomeCamBenchmarkMemory)
    api.HandleFunc("api/homecam/session-retry", apiHomeCamSessionRetry)
    api.HandleFunc("api/homecam/archive-lab", apiHomeCamArchiveLab)
}

// Identity does not include the mutable LAN address or selected stream quality.
func cameraID(u *url.URL) string {
    region,_:=u.User.Password()
    sum:=sha256.Sum256([]byte(u.User.Username()+"\x00"+region+"\x00"+u.Query().Get("did")+"\x00"+u.Query().Get("model")))
    return hex.EncodeToString(sum[:16])
}

func cameraStreamMatches(name string,u *url.URL) bool {
    if name=="homecam_hd" || name=="homecam_sd" {return true}
    prefix:="hc_"+cameraID(u)+"_"
    return name==prefix+"hd" || name==prefix+"sd" || name==prefix+"q3" || name==prefix+"qauto"
}

func cameraProfiles(u *url.URL) (string,string) {
    identity,_:=url.Parse(offlineKey(u))
    q:=identity.Query()
    q.Set("subtype","hd");identity.RawQuery=q.Encode();hd:=identity.String()
    q.Set("subtype","sd");identity.RawQuery=q.Encode();return hd,identity.String()
}

// Numeric quality overrides are only meaningful on the standard MISS path.
// Derive the variants from the validated identity, never from caller-provided credentials.
func qualityVariants(u *url.URL, resolved string) map[string]string {
    v,err:=url.Parse(resolved)
    if err!=nil || !localCamera(v) || offlineKey(v)!=offlineKey(u) {return nil}
    switch v.Query().Get("vendor") {case "cs2","tutk","mtp": default:return nil}
    switch u.Query().Get("model") {case "isa.camera.df3","isa.camera.isc5c1":return nil}
    variants:=make(map[string]string,2)
    identity,_:=url.Parse(offlineKey(u))
    for _,profile:=range []struct{suffix,quality string}{{"q3","3"},{"qauto","auto"}} {
        q:=identity.Query();q.Set("subtype",profile.quality);identity.RawQuery=q.Encode()
        variants["hc_"+cameraID(u)+"_"+profile.suffix]=identity.String()
    }
    return variants
}

func ensureQualityVariant(name,source string) bool {
    if existing:=streams.Get(name);existing!=nil {
        old:=existing.Sources()
        if len(old)==1&&old[0]==source{return true}
    }
    _,err:=streams.New(name,source)
    return err==nil
}

func registeredCameraCards() []cameraCard {
    all:=streams.GetAllSources()
    cards:=make([]cameraCard,0)
    ids:=make(map[string]bool)
    add:=func(hd,sd string){
        src:=all[hd];if len(src)!=1{return}
        u,err:=url.Parse(src[0]);if err!=nil||!localCamera(u)||!cameraStreamMatches(hd,u){return}
        id:=cameraID(u);if ids[id]{return}
        if len(all[sd])!=1 {sd=""} else {
            other,e:=url.Parse(all[sd][0])
            if e!=nil||!localCamera(other)||offlineKey(other)!=offlineKey(u){sd=""}
        }
        name:=cameraNames[id];if name==""{name="Camera"}
        resolved,err:=offlineSource(u)
        candidates:=make([]string,0,4)
        motorCandidate:=false
        if err==nil {
            variants:=qualityVariants(u,resolved)
            if v,e:=url.Parse(resolved);e==nil&&len(variants)>0 {vendor:=v.Query().Get("vendor");motorCandidate=vendor=="cs2"||vendor=="tutk"}
            high:="hc_"+id+"_q3"
            if source,ok:=variants[high];ok&&ensureQualityVariant(high,source){candidates=append(candidates,high)}
            candidates=append(candidates,hd)
            auto:="hc_"+id+"_qauto"
            if source,ok:=variants[auto];ok&&ensureQualityVariant(auto,source){candidates=append(candidates,auto)}
            if sd!=""{candidates=append(candidates,sd)}
        }
        cards=append(cards,cameraCard{ID:id,DiagnosticSlot:cameraDiagnosticSlots.slot(id),Name:name,Model:u.Query().Get("model"),HD:hd,SD:sd,Ready:err==nil,SessionState:localSessionStatus(u,time.Now()),Candidates:candidates,MotorCandidate:motorCandidate})
        ids[id]=true
    }
    keys:=make([]string,0,len(all))
    for name:=range all {if strings.HasPrefix(name,"hc_")&&strings.HasSuffix(name,"_hd")&&app.IsHomeCamStreamName(name){keys=append(keys,name)}}
    sort.Strings(keys)
    for _,name:=range keys {add(name,strings.TrimSuffix(name,"_hd")+"_sd")}
    add("homecam_hd","homecam_sd")
    return cards
}

func apiHomeCamCameras(w http.ResponseWriter,r *http.Request) {
    registryMu.Lock();defer registryMu.Unlock()
    switch r.Method {
    case http.MethodGet:
        api.ResponseJSON(w,registeredCameraCards())
    case http.MethodPost:
        r.Body=http.MaxBytesReader(w,r.Body,64*1024)
        if err:=r.ParseForm();err!=nil {http.Error(w,"invalid camera registration",400);return}
        u,err:=url.Parse(r.PostForm.Get("source"))
        name:=strings.TrimSpace(r.PostForm.Get("name"))
        if err!=nil||!localCamera(u)||name==""||!utf8.ValidString(name)||len([]rune(name))>80 {http.Error(w,"invalid camera registration",400);return}
        id:=cameraID(u)
        cards:=registeredCameraCards()
        exists:=false
        for _,card:=range cards {if card.ID==id {exists=true}}
        if !exists&&len(cards)>=maxCameraSessions {http.Error(w,"camera limit reached",409);return}
        hd,sd:=cameraProfiles(u)
        if !streams.HasProducer(hd)||!streams.HasProducer(sd)||streams.Validate(hd)!=nil||streams.Validate(sd)!=nil {http.Error(w,"camera source rejected",400);return}
        if err=app.SaveHomeCamCamera(id,name,hd,sd);err!=nil {http.Error(w,"camera persistence failed",500);return}
        if _,err=streams.New("hc_"+id+"_hd",hd);err!=nil {http.Error(w,"camera registration failed",500);return}
        if _,err=streams.New("hc_"+id+"_sd",sd);err!=nil {http.Error(w,"camera registration failed",500);return}
        cameraNames[id]=name
        api.ResponseJSON(w,registeredCameraCards())
    default:
        http.Error(w,"method not allowed",405)
    }
}

// No runtime route yet. The only archive source is a current registered
// identity with its exact retained local credentials; never a caller URL.
var homeCamArchiveLab = miss.NewHomeCamRDTLab(&homeCamArchiveGate, resolveHomeCamArchiveSource)

func resolveHomeCamArchiveSource(ctx context.Context,id string)(string,error){
    if err:=ctx.Err();err!=nil{return "",err}
    registryMu.Lock()
    defer registryMu.Unlock()
    all:=streams.GetAllSources()
    offlineMu.RLock()
    defer offlineMu.RUnlock()
    if err:=ctx.Err();err!=nil{return "",err}
    return homeCamArchiveCachedSource(id,all,offlineCache,time.Now())
}

func homeCamArchiveCachedSource(id string,all map[string][]string,cache map[string]preparedCamera,now time.Time)(string,error){
    unavailable:=errors.New("archive source unavailable")
    name:="hc_"+id+"_hd"
    if !app.IsHomeCamRegistrationStream(name){return "",unavailable}
    sources,exists:=all[name]
    if !exists{name="homecam_hd";sources=all[name]}
    if len(sources)!=1{return "",unavailable}
    u,err:=url.Parse(sources[0])
    if err!=nil||!localCamera(u)||!cameraStreamMatches(name,u)||cameraID(u)!=id||u.Query().Get("model")!=miss.HomeCamRDTModel{return "",unavailable}
    key:=offlineKey(u)
    // If a registered SD alias exists it must describe the same exact
    // account/model/DID/address. No quality alias is an archive identity.
    sd:=strings.TrimSuffix(name,"_hd")+"_sd"
    if aliases,exists:=all[sd];exists{
        if len(aliases)!=1{return "",unavailable}
        v,e:=url.Parse(aliases[0])
        if e!=nil||!localCamera(v)||offlineKey(v)!=key{return "",unavailable}
    }
    cached,ok:=cache[key]
    if !ok||!now.Before(cached.expires)||cached.blocked||cached.rejected||cached.checking||cached.recoverable{return "",unavailable}
    raw,err:=resolvedSource(u,cached)
    if err!=nil{return "",unavailable}
    v,err:=url.Parse(raw)
    if err!=nil||v.Query().Get("vendor")!="cs2"||v.Query().Get("model")!=miss.HomeCamRDTModel{return "",unavailable}
    // Return the existing cached material, never credential parameters
    // supplied by registration or request. The archive transport is TCP only.
    return raw,nil
}

// Private native-only HTTP/1.0 frame: 4-byte big-endian JSON length,
// bounded JSON {report, selection}, then the original candidate bytes.
// Selection is private control data, never part of the diagnostic report.
var archiveReplySlot=make(chan struct{},1)
// The one most recent report survives client disconnect. No clip bytes,
// camera identity or selection token are retained here.
var archiveReportCache struct{
    sync.Mutex
    request string
    report *miss.HomeCamRDTLabReport
    expires time.Time
}
func archiveReportStart(id string){
    archiveReportCache.Lock();defer archiveReportCache.Unlock()
    archiveReportCache.request=id;archiveReportCache.report=nil
    archiveReportCache.expires=time.Now().Add(2*time.Minute)
}
func archiveReportFinish(id string,report miss.HomeCamRDTLabReport){
    archiveReportCache.Lock();defer archiveReportCache.Unlock()
    if archiveReportCache.request==id{archiveReportCache.report=&report}
}
func archiveReportRead(w http.ResponseWriter,id string){
    archiveReportCache.Lock()
    if archiveReportCache.request!=id||time.Now().After(archiveReportCache.expires){archiveReportCache.Unlock();http.Error(w,"report unavailable",404);return}
    report:=archiveReportCache.report
    archiveReportCache.Unlock()
    if report==nil{http.Error(w,"report pending",409);return}
    _=http.NewResponseController(w).SetWriteDeadline(time.Now().Add(time.Second))
    w.Header().Set("Cache-Control","no-store")
    api.ResponseJSON(w,report)
}
type archiveLabMetadata struct {
    Report miss.HomeCamRDTLabReport `json:"report"`
    Selection string `json:"selection,omitempty"`
    Catalogue []miss.HomeCamRDTCatalogueEntry `json:"catalogue,omitempty"`
}
func validArchiveHex(s string)bool{
    if len(s)!=32{return false}
    for _,c:=range s{if !(c>='0'&&c<='9'||c>='a'&&c<='f'){return false}}
    return true
}
func archiveLabRequest(r *http.Request)(op,id,selection,request string,ok bool){
    if r.Method!=http.MethodPost||r.URL.RawQuery!=""||r.URL.RawPath!=""||r.ContentLength<1||r.ContentLength>256||r.Header.Get("Content-Type")!="application/x-www-form-urlencoded"{return}
    b,e:=io.ReadAll(io.LimitReader(r.Body,257))
    if e!=nil||len(b)>256||int64(len(b))!=r.ContentLength{return}
    q,e:=url.ParseQuery(string(b))
    if e!=nil||len(q["op"])!=1||len(q["request"])!=1{return}
    op,request=q.Get("op"),q.Get("request")
    if !validArchiveHex(request){return}
    if op=="report"{ok=len(q)==2;return}
    if len(q["camera"])!=1{return}
    id=q.Get("camera")
    if !validArchiveHex(id){return}
    switch op{
    case "index","catalogue":ok=len(q)==3
    case "thumbnail-pair":
        selection=q.Get("selection")
        ok=len(q)==4&&len(q["selection"])==1&&len(selection)==64&&validArchiveHex(selection[:32])&&validArchiveHex(selection[32:])&&selection[:32]!=selection[32:]
    case "download","event-probe","thumbnail-probe":selection=q.Get("selection");ok=len(q)==4&&len(q["selection"])==1&&validArchiveHex(selection)
    }
    return
}
func apiHomeCamArchiveLab(w http.ResponseWriter,r *http.Request){
    serveHomeCamArchiveLabWithProbes(w,r,homeCamArchiveLab.Index,homeCamArchiveLab.Download,homeCamArchiveLab.EventProbe,homeCamArchiveLab.ThumbnailProbe,homeCamArchiveLab.Catalogue)
}
func serveHomeCamArchiveLab(w http.ResponseWriter,r *http.Request,index func(context.Context,string)miss.HomeCamRDTLabResult,download func(context.Context,string,string)miss.HomeCamRDTLabResult,catalogue ...func(context.Context,string)miss.HomeCamRDTLabResult){
    serveHomeCamArchiveLabWithProbe(w,r,index,download,nil,catalogue...)
}
func serveHomeCamArchiveLabWithProbe(w http.ResponseWriter,r *http.Request,index func(context.Context,string)miss.HomeCamRDTLabResult,download,probe func(context.Context,string,string)miss.HomeCamRDTLabResult,catalogue ...func(context.Context,string)miss.HomeCamRDTLabResult){
    serveHomeCamArchiveLabWithProbes(w,r,index,download,probe,nil,catalogue...)
}
func serveHomeCamArchiveLabWithProbes(w http.ResponseWriter,r *http.Request,index func(context.Context,string)miss.HomeCamRDTLabResult,download,probe,thumb func(context.Context,string,string)miss.HomeCamRDTLabResult,catalogue ...func(context.Context,string)miss.HomeCamRDTLabResult){
    op,id,selection,request,ok:=archiveLabRequest(r)
    if !ok{http.Error(w,"invalid archive lab request",400);return}
    if op=="report"{archiveReportRead(w,request);return}
    if (op=="thumbnail-probe"||op=="thumbnail-pair")&&thumb==nil{http.Error(w,"unavailable",400);return}
    if op=="event-probe"&&probe==nil{http.Error(w,"unavailable",400);return}
    if op=="catalogue"&&len(catalogue)!=1{http.Error(w,"unavailable",400);return}
    select{case archiveReplySlot<-struct{}{}:default:http.Error(w,"archive lab busy",409);return}
    defer func(){<-archiveReplySlot}()
    archiveReportStart(request)
    var result miss.HomeCamRDTLabResult
    if op=="index"{result=index(r.Context(),id)}else if op=="catalogue"{result=catalogue[0](r.Context(),id)}else if op=="thumbnail-probe"||op=="thumbnail-pair"{result=thumb(r.Context(),id,selection)}else if op=="event-probe"{result=probe(r.Context(),id,selection)}else{result=download(r.Context(),id,selection)}
    archiveReportFinish(request,result.Report)
    if r.Context().Err()!=nil{return}
    if op=="thumbnail-pair"{
        if result.Report.Operation!=op||len(result.Body)!=0||result.Report.Candidate.Bytes!=0{http.Error(w,"unexpected comparison data",500);return}
    }else if op=="thumbnail-probe"{
        t:=result.Report.ThumbnailShape
        valid:=len(result.Body)==0&&result.Report.Outcome!="jpeg-observed"
        if result.Report.Outcome=="jpeg-observed"&&len(result.Body)>0&&len(result.Body)<=256<<10&&len(result.Body)==t.JPEG.Bytes&&t.JPEG.Width==640&&t.JPEG.Height==360&&t.PrefixZero&&t.Declared==len(result.Body)&&t.Received==len(result.Body)+4{
            sum:=sha256.Sum256(result.Body)
            valid=hex.EncodeToString(sum[:])==t.SHA256
        }
        if !valid||result.Report.Candidate.Bytes!=0||result.Report.Candidate.SHA256!=""{http.Error(w,"invalid thumbnail result",500);return}
    }else if len(result.Body)>16<<20||len(result.Body)!=result.Report.Candidate.Bytes||len(result.Body)>0&&(op!="download"||result.Report.Outcome!="ok"){http.Error(w,"invalid archive result",500);return}
    if result.Selection!=""&&(op!="index"||result.Report.Outcome!="ok"||!validArchiveHex(result.Selection)){http.Error(w,"invalid archive selection",500);return}
    if len(result.Catalogue)>20000||len(result.Catalogue)>0&&(op!="catalogue"||result.Report.Outcome!="ok"){http.Error(w,"invalid catalogue",500);return}
    meta,err:=json.Marshal(archiveLabMetadata{Report:result.Report,Selection:result.Selection,Catalogue:result.Catalogue})
    maxMeta:=32768;if op=="catalogue"{maxMeta=2<<20}
    if err!=nil||len(meta)>maxMeta{http.Error(w,"invalid archive report",500);return}
    // A stalled native reader must not retain a candidate indefinitely.
    _=http.NewResponseController(w).SetWriteDeadline(time.Now().Add(10*time.Second))
    w.Header().Set("Cache-Control","no-store")
    w.Header().Set("Content-Type","application/octet-stream")
    w.Header().Set("Content-Length",strconv.Itoa(4+len(meta)+len(result.Body)))
    if _,err=w.Write(binary.BigEndian.AppendUint32(nil,uint32(len(meta))));err!=nil{return}
    if _,err=w.Write(meta);err!=nil{return}
    if len(result.Body)>0{_,_=w.Write(result.Body)}
}
