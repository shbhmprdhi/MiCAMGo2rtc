package xiaomi

import (
    "net/http"
    "net/url"
    "sync"
    "runtime/metrics"
    "github.com/AlexxIT/go2rtc/internal/api"
    "time"
    "github.com/AlexxIT/go2rtc/internal/app"
    "github.com/AlexxIT/go2rtc/pkg/core"
    "github.com/AlexxIT/go2rtc/pkg/mp4"
)

type warmLease struct { release func(); timer *time.Timer }
var warmMu sync.Mutex
var warmLeases=map[string]*warmLease{}

func releaseWarm(name string,lease *warmLease) {
    warmMu.Lock()
    if warmLeases[name]!=lease{warmMu.Unlock();return}
    delete(warmLeases,name)
    warmMu.Unlock()
    lease.release()
}

func apiHomeCamWarm(w http.ResponseWriter,r *http.Request){
    q,err:=url.ParseQuery(r.URL.RawQuery)
    if err!=nil||r.Method!=http.MethodPost||r.ContentLength!=0||len(q)!=1||r.URL.RawPath!=""{http.Error(w,"invalid warm request",400);return}
    if len(q["release"])==1&&q.Get("release")=="all"{
        warmMu.Lock()
        old:=warmLeases;warmLeases=map[string]*warmLease{}
        warmMu.Unlock()
        for _,lease:=range old{lease.timer.Stop();go lease.release()}
        w.WriteHeader(204);return
    }
    src:=q.Get("src")
    if len(q["src"])!=1||!app.IsHomeCamStreamName(src){http.Error(w,"invalid stream",400);return}
    stream:=registeredMotorStream(src)
    if stream==nil{http.Error(w,"camera unavailable",404);return}
    warmMu.Lock()
    defer warmMu.Unlock()
    if warmLeases[src]!=nil {w.WriteHeader(204);return}
    if len(warmLeases)>=8{http.Error(w,"warm limit",409);return}
    release,err:=stream.HomeCamHold()
    if err!=nil{http.Error(w,"stream inactive",409);return}
    lease:=&warmLease{release:release}
    warmLeases[src]=lease
    lease.timer=time.AfterFunc(20*time.Second,func(){releaseWarm(src,lease)})
    w.WriteHeader(204)
}

type flushWriter struct {w http.ResponseWriter}
func(f flushWriter) Write(b []byte)(int,error){
    n,err:=f.w.Write(b)
    if err==nil{if flusher,ok:=f.w.(http.Flusher);ok{flusher.Flush()}}
    return n,err
}

// Only registered local sources, video only, private Unix HTTP/1.0.
// Native experiment is deliberately bounded in duration and concurrency.
var nativeSlot=make(chan struct{},1)
func apiHomeCamNative(w http.ResponseWriter,r *http.Request){
    q,err:=url.ParseQuery(r.URL.RawQuery)
    if err!=nil||r.Method!=http.MethodGet||r.ContentLength!=0||r.URL.RawPath!=""||len(q)!=1||len(q["src"])!=1||!app.IsHomeCamStreamName(q.Get("src")){http.Error(w,"invalid native request",400);return}
    stream:=registeredMotorStream(q.Get("src"))
    if stream==nil{http.Error(w,"camera unavailable",404);return}
    select{case nativeSlot<-struct{}{}:default:http.Error(w,"native busy",409);return}
    defer func(){<-nativeSlot}()
    cons:=mp4.NewConsumer([]*core.Media{{Kind:core.KindVideo,Direction:core.DirectionSendonly,Codecs:[]*core.Codec{{Name:core.CodecH264},{Name:core.CodecH265}}}})
    if err:=stream.AddConsumer(cons);err!=nil{http.Error(w,"video unavailable",503);return}
    defer stream.RemoveConsumer(cons)
    done:=make(chan struct{});defer close(done)
    go func(){
        timer:=time.NewTimer(90*time.Second);defer timer.Stop()
        select{case <-r.Context().Done():case <-timer.C:case <-done:return}
        _=cons.Stop()
    }()
    w.Header().Set("Content-Type","video/mp4")
    w.Header().Set("Cache-Control","no-store")
    _,_=cons.WriteTo(flushWriter{w})
}

 // Private, read-only runtime counter; no stream or camera interaction.
func apiHomeCamBenchmarkMemory(w http.ResponseWriter,r *http.Request){
    if r.Method!=http.MethodGet||r.URL.RawQuery!=""||r.URL.RawPath!=""||r.ContentLength!=0{http.Error(w,"invalid metrics request",400);return}
    samples:=[]metrics.Sample{{Name:"/memory/classes/heap/objects:bytes"}}
    metrics.Read(samples)
    if samples[0].Value.Kind()!=metrics.KindUint64{http.Error(w,"metrics unavailable",503);return}
    api.ResponseJSON(w,map[string]uint64{"goHeapKiB":samples[0].Value.Uint64()/1024})
}
