package xiaomi

import (
    "net/url"
    "testing"
    "context"
    "net/http/httptest"
    "encoding/binary"
    "encoding/json"
    "github.com/AlexxIT/go2rtc/pkg/xiaomi/miss"
    "time"
    "strings"
)

func TestHomeCamRegistryIdentity(t *testing.T) {
    a,_:=url.Parse("xiaomi://123:i2@192.168.1.9?did=one&model=test.camera.one&client_private=untrusted")
    b,_:=url.Parse("xiaomi://123:i2@192.168.1.10?did=one&model=test.camera.one")
    c,_:=url.Parse("xiaomi://123:i2@192.168.1.10?did=two&model=test.camera.one")
    if cameraID(a)!=cameraID(b)||cameraID(a)==cameraID(c){t.Fatal("unstable camera identity")}
    hd,sd:=cameraProfiles(a)
    if strings.Contains(hd,"untrusted")||!strings.Contains(hd,"subtype=hd")||!strings.Contains(sd,"subtype=sd"){t.Fatal("invalid camera profile")}
    if !cameraStreamMatches("hc_"+cameraID(a)+"_hd",a)||cameraStreamMatches("hc_"+cameraID(c)+"_hd",a){t.Fatal("camera identity crossed")}
}

func TestHomeCamRegistryQualityVariants(t *testing.T) {
    u,_:=url.Parse("xiaomi://123:i2@192.168.1.9?did=one&model=test.camera.one&subtype=hd")
    v,_:=url.Parse(u.String())
    q:=v.Query();q.Set("vendor","cs2");q.Set("client_private","secret");v.RawQuery=q.Encode()
    variants:=qualityVariants(u,v.String())
    if len(variants)!=2{t.Fatal("expected two MISS quality options")}
    for _,suffix:=range []string{"q3","qauto"}{
        name:="hc_"+cameraID(u)+"_"+suffix
        raw:=variants[name];parsed,e:=url.Parse(raw)
        if e!=nil||!cameraStreamMatches(name,parsed)||strings.Contains(raw,"secret")||strings.Contains(raw,"vendor"){t.Fatal("unsafe profile alias")}
        want:="3";if suffix=="qauto"{want="auto"}
        if parsed.Query().Get("subtype")!=want{t.Fatal("wrong quality")}
    }
    if qualityVariants(u,u.String())!=nil{t.Fatal("numeric quality allowed on legacy")}
    q.Set("did","other");v.RawQuery=q.Encode()
    if qualityVariants(u,v.String())!=nil{t.Fatal("cross-camera credentials accepted")}
}

func TestHomeCamDiagnosticSlots(t *testing.T){
    var d diagnosticSlots
    a,_:=url.Parse("xiaomi://123:i2@192.168.1.9?did=one&model=test.camera.one&subtype=sd")
    alias,_:=url.Parse("xiaomi://123:i2@192.168.1.10?did=one&model=test.camera.one&subtype=3")
    b,_:=url.Parse("xiaomi://123:i2@192.168.1.9?did=two&model=test.camera.one")
    if d.slot(cameraID(a))!=1||d.slot(cameraID(b))!=2||d.slot(cameraID(alias))!=1{t.Fatal("camera labels differ across profile or address")}
    var another diagnosticSlots
    if another.slot(cameraID(b))!=1{t.Fatal("slots should be scoped to engine generation")}
    d.slots=make(map[string]int)
    for i:=0;i<9999;i++{d.slots[strings.Repeat("x",i/100)+string(rune(100+i%100))]=i+1}
    if d.slot("overflow")!=0||d.slot(string(rune(100)))!=1{t.Fatal("slot cap or existing slot lookup")}
}

func TestHomeCamRegistryArchiveCachedSource(t *testing.T){
    now:=time.Now()
    u,_:=url.Parse("xiaomi://123:i2@192.168.1.9?did=one&model=chuangmi.camera.029b06&subtype=hd&client_private=untrusted")
    id:=cameraID(u)
    hd,sd:=cameraProfiles(u)
    key:=offlineKey(u)
    v,_:=url.Parse(key)
    q:=v.Query();q.Set("vendor","cs2");q.Set("client_private","cached");v.RawQuery=q.Encode()
    entry:=preparedCamera{source:v.String(),expires:now.Add(time.Hour)}
    cache:=map[string]preparedCamera{key:entry}
    all:=map[string][]string{"hc_"+id+"_hd":{hd},"hc_"+id+"_sd":{sd}}
    got,err:=homeCamArchiveCachedSource(id,all,cache,now)
    if err!=nil||!strings.Contains(got,"client_private=cached")||strings.Contains(got,"untrusted"){t.Fatal("cached source not resolved")}
    for _,bad:=range []string{"",hd,id+"_q3",strings.Repeat("a",32)}{
        if _,err=homeCamArchiveCachedSource(bad,all,cache,now);err==nil{t.Fatal("nonregistered identity accepted")}
    }
    for _,bad:=range []preparedCamera{
        {source:entry.source,expires:now},
        {source:entry.source,expires:entry.expires,blocked:true},
        {source:entry.source,expires:entry.expires,rejected:true},
        {source:entry.source,expires:entry.expires,checking:true},
        {source:entry.source,expires:entry.expires,recoverable:true},
        {source:strings.Replace(entry.source,"192.168.1.9","192.168.1.10",1),expires:entry.expires},
        {source:strings.Replace(entry.source,"vendor=cs2","vendor=tutk",1),expires:entry.expires},
    }{
        cache[key]=bad
        if _,err=homeCamArchiveCachedSource(id,all,cache,now);err==nil{t.Fatal("unsafe retained entry accepted")}
    }
    cache[key]=entry
    all["hc_"+id+"_sd"]=[]string{strings.Replace(sd,"192.168.1.9","192.168.1.10",1)}
    if _,err=homeCamArchiveCachedSource(id,all,cache,now);err==nil{t.Fatal("cross-address alias accepted")}
    legacy:=map[string][]string{"homecam_hd":{hd},"homecam_sd":{sd}}
    if _,err=homeCamArchiveCachedSource(id,legacy,cache,now);err!=nil{t.Fatal("legacy registration rejected")}
    legacy["hc_"+id+"_hd"]=[]string{}
    if _,err=homeCamArchiveCachedSource(id,legacy,cache,now);err==nil{t.Fatal("invalid canonical registration fell back")}
}

func TestHomeCamRegistryArchivePrivateFrame(t *testing.T){
    id:=strings.Repeat("a",32)
    token:=strings.Repeat("b",32)
    request:=strings.Repeat("c",32)
    calls:=0
    index:=func(context.Context,string)miss.HomeCamRDTLabResult{calls++;return miss.HomeCamRDTLabResult{Report:miss.HomeCamRDTLabReport{Outcome:"ok"},Selection:token}}
    download:=func(context.Context,string,string)miss.HomeCamRDTLabResult{calls++;return miss.HomeCamRDTLabResult{Report:miss.HomeCamRDTLabReport{Outcome:"ok",Candidate:miss.HomeCamRDTCandidate{Bytes:3}},Body:[]byte{1,2,3}}}
    for _,tc:=range []struct{method,path,body string;want int}{
        {"GET","/archive","",400},
        {"POST","/archive?x=1","op=index&camera="+id,400},
        {"POST","/archive","op=index&camera="+id+"&source=private",400},
        {"POST","/archive","op=index&camera="+id+"&camera="+id,400},
        {"POST","/archive","op=download&camera="+id+"&selection=bad",400},
        {"POST","/archive","op=index&camera="+id,200},
        {"POST","/archive","op=download&camera="+id+"&selection="+token,200},
    }{
        body:=tc.body
        if body!=""{body+="&request="+request}
        r:=httptest.NewRequest(tc.method,tc.path,strings.NewReader(body))
        r.Header.Set("Content-Type","application/x-www-form-urlencoded")
        w:=httptest.NewRecorder()
        serveHomeCamArchiveLab(w,r,index,download)
        if w.Code!=tc.want{t.Fatal("archive request status",w.Code,tc.want)}
        if w.Code==200{
            b:=w.Body.Bytes()
            n:=int(binary.BigEndian.Uint32(b))
            var meta archiveLabMetadata
            if n>len(b)-4||json.Unmarshal(b[4:4+n],&meta)!=nil{t.Fatal("invalid frame")}
            if strings.Contains(tc.body,"download"){
                if len(b[4+n:])!=3||meta.Selection!=""{t.Fatal("invalid candidate frame")}
            }else if len(b[4+n:])!=0||meta.Selection!=token{t.Fatal("invalid index frame")}
        }
    }
    if calls!=2{t.Fatal("invalid requests invoked runner")}
}

func TestHomeCamRegistryArchiveDisconnectedReport(t *testing.T){
    id:=strings.Repeat("a",32)
    req:=strings.Repeat("c",32)
    ctx,cancel:=context.WithCancel(context.Background())
    calls:=0
    index:=func(ctx context.Context,_ string)miss.HomeCamRDTLabResult{
        calls++;cancel()
        return miss.HomeCamRDTLabResult{Report:miss.HomeCamRDTLabReport{Schema:1,Operation:"index",Outcome:"cancelled",LocalTeardown:"local-closed"}}
    }
    download:=func(context.Context,string,string)miss.HomeCamRDTLabResult{t.Fatal("unexpected download");return miss.HomeCamRDTLabResult{}}
    r:=httptest.NewRequest("POST","/archive",strings.NewReader("op=index&camera="+id+"&request="+req)).WithContext(ctx)
    r.Header.Set("Content-Type","application/x-www-form-urlencoded")
    w:=httptest.NewRecorder();serveHomeCamArchiveLab(w,r,index,download)
    if w.Body.Len()!=0||calls!=1{t.Fatal("disconnected response wrote bytes")}
    for _,tc:=range []struct{id string;want int}{{req,200},{strings.Repeat("d",32),404}}{
        r:=httptest.NewRequest("POST","/archive",strings.NewReader("op=report&request="+tc.id))
        r.Header.Set("Content-Type","application/x-www-form-urlencoded")
        w:=httptest.NewRecorder();serveHomeCamArchiveLab(w,r,index,download)
        if w.Code!=tc.want||calls!=1{t.Fatal("report read caused camera work or wrong status")}
        if tc.want==200&&(!strings.Contains(w.Body.String(),"cancelled")||strings.Contains(w.Body.String(),req)||strings.Contains(w.Body.String(),id)){t.Fatal("unsafe report")}
    }
}

func TestHomeCamRegistryArchiveCataloguePrivateFrame(t *testing.T){
    id:=strings.Repeat("a",32);token:=strings.Repeat("b",32);req:=strings.Repeat("c",32)
    index:=func(context.Context,string)miss.HomeCamRDTLabResult{t.Fatal("index");return miss.HomeCamRDTLabResult{}}
    download:=func(context.Context,string,string)miss.HomeCamRDTLabResult{t.Fatal("download");return miss.HomeCamRDTLabResult{}}
    catalogue:=func(context.Context,string)miss.HomeCamRDTLabResult{
        return miss.HomeCamRDTLabResult{Report:miss.HomeCamRDTLabReport{Schema:1,Outcome:"ok",Operation:"catalogue"},Catalogue:[]miss.HomeCamRDTCatalogueEntry{{Start:1799999000,Duration:60,RawFlags:3,Token:token}}}
    }
    call:=func(body string)*httptest.ResponseRecorder{
        r:=httptest.NewRequest("POST","/archive",strings.NewReader(body));r.Header.Set("Content-Type","application/x-www-form-urlencoded")
        w:=httptest.NewRecorder();serveHomeCamArchiveLab(w,r,index,download,catalogue);return w
    }
    w:=call("op=catalogue&camera="+id+"&request="+req)
    if w.Code!=200{t.Fatal("catalogue status",w.Code)}
    b:=w.Body.Bytes();n:=int(binary.BigEndian.Uint32(b));var meta archiveLabMetadata
    if n!=len(b)-4||json.Unmarshal(b[4:],&meta)!=nil||len(meta.Catalogue)!=1||meta.Catalogue[0].Token!=token{t.Fatal("catalogue frame")}
    w=call("op=report&request="+req)
    if w.Code!=200||strings.Contains(w.Body.String(),token)||strings.Contains(w.Body.String(),"1799999000"){t.Fatal("catalogue leaked into report")}
    if w=call("op=catalogue&camera="+id+"&request="+req+"&start=1799999000");w.Code!=400{t.Fatal("arbitrary timestamp accepted")}
}

func TestHomeCamRegistryArchiveEventProbe(t *testing.T){
    id:=strings.Repeat("a",32);token:=strings.Repeat("b",32);req:=strings.Repeat("c",32)
    calls:=0
    index:=func(context.Context,string)miss.HomeCamRDTLabResult{t.Fatal("index");return miss.HomeCamRDTLabResult{}}
    download:=func(context.Context,string,string)miss.HomeCamRDTLabResult{t.Fatal("download");return miss.HomeCamRDTLabResult{}}
    probe:=func(_ context.Context,c,s string)miss.HomeCamRDTLabResult{
        calls++;if c!=id||s!=token{t.Fatal("selection")}
        return miss.HomeCamRDTLabResult{Report:miss.HomeCamRDTLabReport{Schema:1,Operation:"event-probe",Outcome:"disk-shape-observed"}}
    }
    for _,extra:=range []string{"&hour=2020010101",""}{
        r:=httptest.NewRequest("POST","/archive",strings.NewReader("op=event-probe&camera="+id+"&selection="+token+"&request="+req+extra))
        r.Header.Set("Content-Type","application/x-www-form-urlencoded")
        w:=httptest.NewRecorder();serveHomeCamArchiveLabWithProbe(w,r,index,download,probe)
        want:=200;if extra!=""{want=400}
        if w.Code!=want{t.Fatal(w.Code,want)}
    }
    if calls!=1{t.Fatal("unexpected probe calls")}
}

func TestHomeCamRegistryThumbnailProbe(t *testing.T){
    id:=strings.Repeat("a",32);token:=strings.Repeat("b",32);req:=strings.Repeat("c",32)
    calls:=0
    thumb:=func(_ context.Context,c,s string)miss.HomeCamRDTLabResult{
        calls++;if c!=id||s!=token{t.Fatal("selection")}
        return miss.HomeCamRDTLabResult{Report:miss.HomeCamRDTLabReport{Schema:1,Operation:"thumbnail-probe",Outcome:"empty-or-error-response"}}
    }
    for _,extra:=range []string{"&path=foo.jpeg",""}{
        r:=httptest.NewRequest("POST","/archive",strings.NewReader("op=thumbnail-probe&camera="+id+"&selection="+token+"&request="+req+extra))
        r.Header.Set("Content-Type","application/x-www-form-urlencoded")
        w:=httptest.NewRecorder();serveHomeCamArchiveLabWithProbes(w,r,nil,nil,nil,thumb)
        want:=200;if extra!=""{want=400}
        if w.Code!=want{t.Fatal(w.Code,want)}
    }
    if calls!=1{t.Fatal("unexpected probe calls")}
}

func TestHomeCamRegistryThumbnailBodyRequired(t *testing.T){
    id:=strings.Repeat("a",32);token:=strings.Repeat("b",32);req:=strings.Repeat("d",32)
    thumb:=func(context.Context,string,string)miss.HomeCamRDTLabResult{
        return miss.HomeCamRDTLabResult{Report:miss.HomeCamRDTLabReport{Schema:1,Operation:"thumbnail-probe",Outcome:"jpeg-observed"}}
    }
    r:=httptest.NewRequest("POST","/archive",strings.NewReader("op=thumbnail-probe&camera="+id+"&selection="+token+"&request="+req))
    r.Header.Set("Content-Type","application/x-www-form-urlencoded")
    w:=httptest.NewRecorder();serveHomeCamArchiveLabWithProbes(w,r,nil,nil,nil,thumb)
    if w.Code!=500{t.Fatal(w.Code)}
}

func TestHomeCamPairRequest(t *testing.T){
    c:=strings.Repeat("a",32)
    a,b:=strings.Repeat("b",32),strings.Repeat("c",32)
    for _,sel:=range []string{a,b+a,a+a,a+b+"&op=download",a+b+"f"}{
        r:=httptest.NewRequest("POST","/archive",strings.NewReader("op=thumbnail-pair&camera="+c+"&selection="+sel+"&request="+c))
        r.Header.Set("Content-Type","application/x-www-form-urlencoded")
        _,_,_,_,ok:=archiveLabRequest(r)
        if ok!=(sel==b+a){t.Fatal("pair selection check")}
    }
}
