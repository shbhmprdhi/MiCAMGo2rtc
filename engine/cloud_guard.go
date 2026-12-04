package xiaomi

import (
    "encoding/json"
    "errors"
    "net/http"
    "net/http/httptest"
    "os"
    "path/filepath"
    "strconv"
    "strings"
    "sync"
    "time"
)

type guardState struct {
    Until time.Time
    Security bool
    WindowStart time.Time
    Count int
}

type cloudGuard struct {
    mu sync.Mutex
    path string
    challenge string
    challengeUntil time.Time
}

var protection = cloudGuard{path:"homecam-cloud-guard.json"}

// No fixed delay after success; bound bursts across process restarts.
const cloudWindow = 10*time.Minute
const cloudBudget = 12
const errorCooldown = 15*time.Minute
const securityCooldown = 24*time.Hour

func (g *cloudGuard) read() (guardState,error) {
    var v guardState
    b,err:=os.ReadFile(g.path)
    if errors.Is(err,os.ErrNotExist) { return v,nil }
    if err!=nil {return v,err}
    err=json.Unmarshal(b,&v)
    return v,err
}
func (g *cloudGuard) save(v guardState) error {
    b,err:=json.Marshal(v);if err!=nil{return err}
    f,err:=os.CreateTemp(filepath.Dir(g.path),".homecam-guard-");if err!=nil{return err}
    defer os.Remove(f.Name())
    if _,err=f.Write(b);err!=nil{f.Close();return err}
    if err=f.Sync();err!=nil{f.Close();return err}
    if err=f.Close();err!=nil{return err}
    return os.Rename(f.Name(),g.path)
}
func securityFailure(s string) bool {
    s=strings.ToLower(s)
    for _,v:=range []string{"http 401","http 403","http 429","401 unauthorized","403 forbidden","429 too many","too many requests","too many attempts","rate limit","risk control","security warning","security response","account locked","account suspended","account disabled","account banned","token rejected","invalid token","token expired","illegal access","access denied","abnormal activity","account abnormal"} {
        if strings.Contains(s,v){return true}
    }
    return false
}
func blockCloud(w http.ResponseWriter,status int,remaining time.Duration) {
    if remaining>0 {w.Header().Set("Retry-After",strconv.FormatInt(int64(remaining/time.Second)+1,10))}
    http.Error(w,"Xiaomi cloud requests paused for account protection",status)
}
func (g *cloudGuard) run(w http.ResponseWriter,r *http.Request,op string,handler http.HandlerFunc) {
    if !g.mu.TryLock(){http.Error(w,"cloud request already in progress",409);return}
    defer g.mu.Unlock()
    now:=time.Now()
    state,err:=g.read()
    if err!=nil {blockCloud(w,423,securityCooldown);return}
    if now.Before(state.Until) {
        status:=429
        if state.Security {status=423}
        blockCloud(w,status,state.Until.Sub(now));return
    }
    step:=""
    if op=="auth" {
        if err=r.ParseForm();err!=nil{http.Error(w,"invalid login request",400);return}
        switch {
        case r.Form.Get("captcha")!="": step="captcha"
        case r.Form.Get("verify")!="": step="verify"
        case r.Form.Get("username")!="" && r.Form.Get("password")!="": step="login"
        default: http.Error(w,"invalid login request",400);return
        }
        if step!="login" && (g.challenge!=step || now.After(g.challengeUntil)) {
            http.Error(w,"verification session not available",409);return
        }
        if step=="login" && g.challenge!="" && now.Before(g.challengeUntil) {
            http.Error(w,"complete the existing verification challenge",409);return
        }
    } else if g.challenge!="" && now.Before(g.challengeUntil) {
        http.Error(w,"complete the existing verification challenge",409);return
    }
    if state.WindowStart.IsZero() || !now.Before(state.WindowStart.Add(cloudWindow)) {
        state.WindowStart=now;state.Count=0
    }
    if state.Count>=cloudBudget {blockCloud(w,429,state.WindowStart.Add(cloudWindow).Sub(now));return}
    state.Count++
    // A crash or restart during a cloud action leaves a durable conservative cooldown.
    state.Until=now.Add(errorCooldown);state.Security=false
    if err=g.save(state);err!=nil {
        blockCloud(w,423,securityCooldown);return
    }
    rec:=httptest.NewRecorder()
    handler(rec,r)
    code:=rec.Code
    next:=guardState{WindowStart:state.WindowStart,Count:state.Count}
    if op=="auth" && code==401 {
        var challenge struct{Captcha []byte; VerifyPhone string `json:"verify_phone"`; VerifyEmail string `json:"verify_email"`}
        if json.Unmarshal(rec.Body.Bytes(),&challenge)==nil {
            if len(challenge.Captcha)>0 {g.challenge="captcha"} else if challenge.VerifyPhone!="" || challenge.VerifyEmail!="" {g.challenge="verify"} else {g.challenge=""}
            if g.challenge!="" {g.challengeUntil=time.Now().Add(5*time.Minute)} else {code=502}
        } else {code=502;g.challenge=""}
    } else if op=="auth" {g.challenge=""}
    if code>=400 && !(op=="auth" && code==401) {
        next.Until=time.Now().Add(errorCooldown)
        if securityFailure(rec.Body.String()) || code==403 || code==429 {
            next.Security=true
            next.Until=time.Now().Add(securityCooldown)
        }
        g.challenge=""
        if err=g.save(next);err!=nil {blockCloud(w,423,securityCooldown);return}
        if next.Security {log.Info().Msg("homecam_cloud_guard_locked");blockCloud(w,423,securityCooldown)} else {log.Info().Msg("homecam_cloud_guard_cooldown");blockCloud(w,429,errorCooldown)}
        return
    }
    if err=g.save(next);err!=nil {blockCloud(w,423,securityCooldown);return}
    for k,values:=range rec.Header() {for _,v:=range values{w.Header().Add(k,v)}}
    w.WriteHeader(code)
    _,_=w.Write(rec.Body.Bytes())
}
func guardedXiaomi(w http.ResponseWriter,r *http.Request) {
    if r.Method==http.MethodGet && r.URL.Query().Get("id")=="" {apiXiaomi(w,r);return}
    if r.Method==http.MethodGet {protection.run(w,r,"discover",apiXiaomi);return}
    if r.Method==http.MethodPost {protection.run(w,r,"auth",apiXiaomi);return}
    http.Error(w,"method not allowed",405)
}
func guardedPrepare(w http.ResponseWriter,r *http.Request) {
    if r.Method==http.MethodGet {apiPrepareOffline(w,r);return}
    if r.Method==http.MethodPost {protection.run(w,r,"prepare",apiPrepareOffline);return}
    http.Error(w,"method not allowed",405)
}


// Read-only status; does not reset cooldown or initiate a cloud request.
func(g *cloudGuard) remaining()(seconds int,security,busy bool){
    if !g.mu.TryLock(){return 0,false,true}
    defer g.mu.Unlock()
    state,err:=g.read()
    if err!=nil{return int(securityCooldown/time.Second),true,false}
    if g.challenge!=""&&time.Now().Before(g.challengeUntil){return 0,false,true}
    if left:=time.Until(state.Until);left>0{return int(left/time.Second)+1,state.Security,false}
    if state.Count>=cloudBudget {if left:=time.Until(state.WindowStart.Add(cloudWindow));left>0{return int(left/time.Second)+1,false,false}}
    return 0,false,false
}
