package xiaomi

import (
    "net/http"
    "net/http/httptest"
    "path/filepath"
    "strings"
    "testing"
    "time"
)
func TestHomeCamCloudGuard(t *testing.T) {
    p:=filepath.Join(t.TempDir(),"guard.json")
    g:=cloudGuard{path:p}
    calls:=0
    request:=func(g *cloudGuard,handler http.HandlerFunc)*httptest.ResponseRecorder {
        w:=httptest.NewRecorder()
        g.run(w,httptest.NewRequest("POST","/prepare",nil),"prepare",handler)
        return w
    }
    ok:=func(w http.ResponseWriter,r *http.Request){calls++;w.WriteHeader(200)}
    if request(&g,ok).Code!=200 {t.Fatal("initial request failed")}
    restarted:=cloudGuard{path:p}
    if request(&restarted,ok).Code!=200 || calls!=2 {t.Fatal("successful request imposed a delay")}
    if err:=g.save(guardState{Until:time.Now().Add(-time.Second)});err!=nil{t.Fatal(err)}
    fail:=func(w http.ResponseWriter,r *http.Request){calls++;http.Error(w,"HTTP 403 forbidden synthetic-secret",502)}
    w:=request(&g,fail)
    if w.Code!=423 || strings.Contains(w.Body.String(),"synthetic-secret"){t.Fatal("security block or redaction failed")}
    if request(&restarted,ok).Code!=423 || calls!=3 {t.Fatal("security lock not persistent")}
    state,err:=g.read();if err!=nil||!state.Security||time.Until(state.Until)<23*time.Hour{t.Fatal("security duration")}
    if err=g.save(guardState{});err!=nil{t.Fatal(err)}
    w=request(&g,func(w http.ResponseWriter,r *http.Request){http.Error(w,"network error",502)})
    if w.Code!=429 {t.Fatal("generic failure must cool down")}
    state,err=g.read();if err!=nil||state.Security||time.Until(state.Until)<14*time.Minute{t.Fatal("failure duration")}
}

func TestHomeCamCloudGuardBudget(t *testing.T) {
    p:=filepath.Join(t.TempDir(),"guard.json")
    calls:=0
    request:=func() *httptest.ResponseRecorder {
        g:=cloudGuard{path:p}
        w:=httptest.NewRecorder()
        g.run(w,httptest.NewRequest("POST","/prepare",nil),"prepare",func(w http.ResponseWriter,r *http.Request){calls++;w.WriteHeader(200)})
        return w
    }
    for i:=0;i<cloudBudget;i++ {if request().Code!=200 {t.Fatal("normal burst blocked")}}
    if w:=request();w.Code!=429||w.Header().Get("Retry-After")==""||calls!=cloudBudget {t.Fatal("durable burst budget not enforced")}
    g:=cloudGuard{path:p}
    if err:=g.save(guardState{WindowStart:time.Now().Add(-cloudWindow),Count:cloudBudget});err!=nil{t.Fatal(err)}
    if request().Code!=200||calls!=cloudBudget+1 {t.Fatal("budget did not reset")}
}
