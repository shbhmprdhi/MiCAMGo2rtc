package xiaomi

import (
    "errors"
    "net/http"
    "net/url"
    "sync"
    "time"

    "github.com/AlexxIT/go2rtc/internal/app"
    "github.com/AlexxIT/go2rtc/internal/api"
    "github.com/AlexxIT/go2rtc/internal/streams"
)

var motorMu sync.Mutex
var motorLast time.Time

func motorOperation(direction string) int {
    switch direction {
    case "left":return 1
    case "right":return 2
    case "up":return 3
    case "down":return 4
    }
    return 0
}

func validMotorRequest(r *http.Request) (string,int,bool) {
    if r.Method!=http.MethodPost || r.ContentLength!=0 || r.URL.RawPath!="" {return "",0,false}
    q,err:=url.ParseQuery(r.URL.RawQuery)
    if err!=nil||len(q)!=2||len(q["src"])!=1||len(q["direction"])!=1{return "",0,false}
    src,op:=q.Get("src"),motorOperation(q.Get("direction"))
    return src,op,app.IsHomeCamStreamName(src)&&op!=0
}

// Private Unix control API only. One discrete step per explicit request;
// no continuous movement, no retries, no cloud fallback.
func apiHomeCamMotor(w http.ResponseWriter,r *http.Request) {
    if r.Method==http.MethodGet {
        q,err:=url.ParseQuery(r.URL.RawQuery)
        if err!=nil||len(q)!=1||len(q["src"])!=1||r.ContentLength!=0||r.URL.RawPath!=""||!app.IsHomeCamStreamName(q.Get("src")){http.Error(w,"invalid motor status request",400);return}
        stream:=registeredMotorStream(q.Get("src"))
        if stream==nil{http.Error(w,"camera unavailable",404);return}
        motorReply(w,stream.HomeCamMotorStatus())
        return
    }
    src,op,ok:=validMotorRequest(r)
    if !ok{http.Error(w,"invalid motor request",400);return}
    if !motorMu.TryLock(){http.Error(w,"motor busy",409);return}
    defer motorMu.Unlock()
    if time.Since(motorLast)<650*time.Millisecond{http.Error(w,"motor cooldown",429);return}
    stream:=registeredMotorStream(src)
    if stream==nil{http.Error(w,"camera unavailable",404);return}
    motorLast=time.Now()
    motorReply(w,stream.HomeCamMotor(op))
}

func registeredMotorStream(src string) *streams.Stream {
    stream:=streams.Get(src)
    if stream==nil{return nil}
    // Only registered, validated local Xiaomi sources may move.
    sources:=stream.Sources()
    if len(sources)!=1{return nil}
    u,err:=url.Parse(sources[0])
    if err!=nil||!localCamera(u)||!cameraStreamMatches(src,u){return nil}
    return stream
}

func motorReply(w http.ResponseWriter,err error){
    switch {
    case err==nil:w.WriteHeader(http.StatusNoContent)
    case errors.Is(err,streams.ErrHomeCamMotorBusy),errors.Is(err,streams.ErrHomeCamMotorInactive):
        http.Error(w,"camera not ready",409)
    case errors.Is(err,streams.ErrHomeCamMotorUnsupported):
        http.Error(w,"motor unsupported",422)
    default:http.Error(w,"motor command failed",503)
    }
}

// No camera commands, new connections or raw producer JSON.
func apiHomeCamProtocol(w http.ResponseWriter,r *http.Request){
    q,err:=url.ParseQuery(r.URL.RawQuery)
    stateView:=len(q)==2&&len(q["view"])==1&&q.Get("view")=="state"
    if err!=nil||r.Method!=http.MethodGet||r.ContentLength!=0||r.URL.RawPath!=""||(len(q)!=1&&!stateView)||len(q["src"])!=1||!app.IsHomeCamStreamName(q.Get("src")){http.Error(w,"invalid protocol request",400);return}
    stream:=registeredMotorStream(q.Get("src"))
    if stream==nil{http.Error(w,"camera unavailable",404);return}
    if stateView{api.ResponseJSON(w,map[string]string{"state":stream.HomeCamProducerState()});return}
    protocol,scope,model,err:=stream.HomeCamProtocolInfo()
    if err!=nil{http.Error(w,"camera not ready",409);return}
    api.ResponseJSON(w,map[string]string{"protocol":protocol,"scope":scope,"model":model})
}
