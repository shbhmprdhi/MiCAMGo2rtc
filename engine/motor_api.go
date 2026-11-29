package xiaomi

import (
    "errors"
    "net/http"
    "net/url"
    "sync"
    "time"

    "github.com/AlexxIT/go2rtc/internal/app"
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
    src,op,ok:=validMotorRequest(r)
    if !ok{http.Error(w,"invalid motor request",400);return}
    if !motorMu.TryLock(){http.Error(w,"motor busy",409);return}
    defer motorMu.Unlock()
    if time.Since(motorLast)<650*time.Millisecond{http.Error(w,"motor cooldown",429);return}
    stream:=streams.Get(src)
    if stream==nil{http.Error(w,"camera unavailable",404);return}
    // Only registered, validated local Xiaomi sources may move.
    sources:=stream.Sources()
    if len(sources)!=1{http.Error(w,"camera unavailable",404);return}
    u,err:=url.Parse(sources[0])
    if err!=nil||!localCamera(u)||!cameraStreamMatches(src,u){http.Error(w,"camera unavailable",404);return}
    motorLast=time.Now()
    err=stream.HomeCamMotor(op)
    switch {
    case err==nil:w.WriteHeader(http.StatusNoContent)
    case errors.Is(err,streams.ErrHomeCamMotorBusy),errors.Is(err,streams.ErrHomeCamMotorInactive):
        http.Error(w,"camera not ready",409)
    case errors.Is(err,streams.ErrHomeCamMotorUnsupported):
        http.Error(w,"motor unsupported",422)
    default:http.Error(w,"motor command failed",503)
    }
}
