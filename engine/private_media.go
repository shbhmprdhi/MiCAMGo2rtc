package xiaomi

import (
    "net/http"
    "net/url"
    "sync"
    "syscall"
    "runtime/metrics"
    "io"
    "os"
    "strconv"
    "strings"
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

// Only registered local sources, private Unix HTTP/1.0. Automated tests
// request video only; explicit manual native viewing may negotiate audio.
func nativeMedias(audio bool) []*core.Media {
    medias:=[]*core.Media{{Kind:core.KindVideo,Direction:core.DirectionSendonly,Codecs:[]*core.Codec{{Name:core.CodecH264},{Name:core.CodecH265}}}}
    if audio {
        // Use the pinned MP4 muxer's existing AAC/Opus and G.711 to FLAC paths.
        medias=append(medias,&core.Media{Kind:core.KindAudio,Direction:core.DirectionSendonly,Codecs:[]*core.Codec{{Name:core.CodecAAC},{Name:core.CodecOpus},{Name:core.CodecPCMA},{Name:core.CodecPCMU}}})
    }
    return medias
}
// Native experiment is deliberately bounded in duration and concurrency.
var nativeSlot=make(chan struct{},1)
func apiHomeCamNative(w http.ResponseWriter,r *http.Request){
    q,err:=url.ParseQuery(r.URL.RawQuery)
    audio:=len(q)==2&&len(q["audio"])==1&&q.Get("audio")=="1"
    if err!=nil||r.Method!=http.MethodGet||r.ContentLength!=0||r.URL.RawPath!=""||(len(q)!=1&&!audio)||len(q["src"])!=1||!app.IsHomeCamStreamName(q.Get("src")){http.Error(w,"invalid native request",400);return}
    stream:=registeredMotorStream(q.Get("src"))
    if stream==nil{http.Error(w,"camera unavailable",404);return}
    select{case nativeSlot<-struct{}{}:default:http.Error(w,"native busy",409);return}
    defer func(){<-nativeSlot}()
    cons:=mp4.NewConsumer(nativeMedias(audio))
    if err:=stream.AddConsumer(cons);err!=nil{http.Error(w,"video unavailable",503);return}
    defer stream.RemoveConsumer(cons)
    video:=false
    for _,codec:=range cons.Codecs(){if codec.Name==core.CodecH264||codec.Name==core.CodecH265{video=true}}
    if !video{http.Error(w,"video unavailable",503);return}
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

// Read only the engine process itself. No PID discovery, other-process access,
// raw proc data or new camera interaction. Missing/unsupported metrics stay -1.
func procMemoryField(data,key string) int64 {
    for _,line:=range strings.Split(data,"\n") {
        fields:=strings.Fields(line)
        if len(fields)!=3||fields[0]!=key+":"||fields[2]!="kB"{continue}
        value,err:=strconv.ParseInt(fields[1],10,64)
        if err!=nil||value<=0||value>99999999{return -1}
        return value
    }
    return -1
}
func readOwnMemory(path string) string {
    const limit=64*1024
    f,err:=os.Open(path);if err!=nil{return ""};defer f.Close()
    b,err:=io.ReadAll(io.LimitReader(f,limit+1));if err!=nil||len(b)>limit{return ""}
    return string(b)
}
func engineProcessMemory() (int64,int64) {
    rollup:=readOwnMemory("/proc/self/smaps_rollup")
    pss,rss:=procMemoryField(rollup,"Pss"),procMemoryField(rollup,"Rss")
    if rss<0{rss=procMemoryField(readOwnMemory("/proc/self/status"),"VmRSS")}
    return pss,rss
}

// Private, read-only runtime counter; no stream or camera interaction.
func apiHomeCamBenchmarkMemory(w http.ResponseWriter,r *http.Request){
    if r.Method!=http.MethodGet||r.URL.RawQuery!=""||r.URL.RawPath!=""||r.ContentLength!=0{http.Error(w,"invalid metrics request",400);return}
    samples:=[]metrics.Sample{{Name:"/memory/classes/heap/objects:bytes"}}
    metrics.Read(samples)
    if samples[0].Value.Kind()!=metrics.KindUint64{http.Error(w,"metrics unavailable",503);return}
    pss,rss:=engineProcessMemory()
    cpu:=int64(-1)
    var usage syscall.Rusage
    if syscall.Getrusage(syscall.RUSAGE_SELF,&usage)==nil{cpu=usage.Utime.Nano()/1000000+usage.Stime.Nano()/1000000}
    api.ResponseJSON(w,map[string]any{"goHeapKiB":samples[0].Value.Uint64()/1024,"enginePssKiB":pss,"engineRssKiB":rss,"engineCpuMs":cpu})
}
