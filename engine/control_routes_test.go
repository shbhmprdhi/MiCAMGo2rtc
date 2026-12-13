package api

import (
    "net/http"
    "net/http/httptest"
    "testing"
)

func TestHomeCamMediaOnly(t *testing.T) {
    HomeCamMediaTicket="0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
    defer func(){HomeCamMediaTicket=""}()
    next := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { if r.URL.Query().Has("ticket"){t.Error("ticket forwarded")};w.WriteHeader(204) })
    HomeCamRegisteredStream=func(name string)bool{return name=="homecam_hd"||name=="homecam_sd"||name=="hc_0123456789abcdef0123456789abcdef_hd"||name=="hc_0123456789abcdef0123456789abcdef_q3"}
    defer func(){HomeCamRegisteredStream=nil}()
    handler := homecamMediaOnly(next, "/private", "127.0.0.1:1234")
    for _, tc := range []struct{ method, path, origin string; want int }{
        {"GET", "/private/homecam.html", "", 204},
        {"GET", "/private/video-rtc.js", "", 204},
        {"GET", "/private/session-policy.js", "", 204},
        {"GET", "/private/api/homecam/cameras", "", 404},
        {"GET", "/private/api/homecam/archive-lab", "", 404},
        {"POST", "/private/api/homecam/archive-lab", "http://127.0.0.1:1234", 404},
        {"GET", "/private/api/homecam/benchmark-memory", "", 404},
        {"GET", "/private/api/homecam/protocol?src=homecam_hd", "", 404},
        {"GET", "/private/api/homecam/protocol?src=homecam_hd&view=state", "http://127.0.0.1:1234", 404},
        {"GET", "/private/api/homecam/protocol?src=homecam_hd", "http://127.0.0.1:1234", 404},
        {"GET", "/private/api/homecam/native?src=homecam_hd", "", 404},
        {"POST", "/private/api/homecam/warm?src=homecam_hd", "", 404},
        {"POST", "/private/api/homecam/session-retry?src=homecam_hd", "", 404},
        {"POST", "/private/api/homecam/motor?src=homecam_hd&direction=left", "http://127.0.0.1:1234", 404},
        {"GET", "/private/api/homecam/motor?src=homecam_hd&direction=left", "", 404},
        {"GET", "/private/api/homecam/motor?src=homecam_hd", "http://127.0.0.1:1234", 404},
        {"GET", "/private/api/ws?src=homecam_hd", "http://127.0.0.1:1234", 204},
        {"GET", "/private/api/ws?src=homecam_sd", "http://127.0.0.1:1234", 204},
        {"GET", "/private/api/ws?src=homecam_hd", "", 404},
        {"GET", "/private/api/ws?src=other", "http://127.0.0.1:1234", 404},
        {"GET", "/private/api/ws?src=hc_0123456789abcdef0123456789abcdef_hd", "http://127.0.0.1:1234", 204},
        {"GET", "/private/api/ws?src=hc_0123456789abcdef0123456789abcdef_sd", "http://127.0.0.1:1234", 404},
        {"GET", "/private/api/ws?src=hc_0123456789abcdef0123456789abcdef_q3", "http://127.0.0.1:1234", 204},
        {"GET", "/private/api/ws?src=hc_0123456789abcdef0123456789abcdef_qauto", "http://127.0.0.1:1234", 404},
        {"GET", "/private/api/ws?src=hc_0123456789abcdef0123456789abcdef_q9", "http://127.0.0.1:1234", 404},
        {"GET", "/private/api/ws?src=hc_0123456789abcdef0123456789abcdef_hd&dst=other", "http://127.0.0.1:1234", 404},
        {"GET", "/private/api/ws?src=homecam_hd&dst=other", "http://127.0.0.1:1234", 404},
        {"GET", "/private/api", "", 404},
        {"GET", "/private/api/xiaomi?id=1", "", 404},
        {"POST", "/private/api/xiaomi", "", 404},
        {"PUT", "/private/api/streams", "", 404},
        {"GET", "/private/api/preload", "", 404},
        {"POST", "/private/api/homecam/prepare", "", 404},
        {"GET", "/private/api/config", "", 404},
        {"GET", "/private/%61pi/xiaomi", "", 404},
        {"GET", "/private/../private/api/xiaomi", "", 404},
    } {
        path:=tc.path
        if tc.want==204 && tc.origin!="" {path+="&ticket="+HomeCamMediaTicket}
        r := httptest.NewRequest(tc.method, "http://127.0.0.1:1234"+path, nil)
        if tc.origin != "" { r.Header.Set("Origin", tc.origin) }
        w := httptest.NewRecorder()
        handler.ServeHTTP(w,r)
        if w.Code != tc.want { t.Errorf("%s %s: got %d, want %d",tc.method,tc.path,w.Code,tc.want) }
    }
}

func TestHomeCamMediaOnlyTicket(t *testing.T){
    HomeCamMediaTicket="0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
    HomeCamRegisteredStream=func(name string)bool{return name=="homecam_hd"}
    defer func(){HomeCamMediaTicket="";HomeCamRegisteredStream=nil}()
    handler:=homecamMediaOnly(http.HandlerFunc(func(w http.ResponseWriter,r *http.Request){w.WriteHeader(204)}),"/private","127.0.0.1:1234")
    for _,suffix:=range []string{"","&ticket=wrong","&ticket="+HomeCamMediaTicket+"&ticket="+HomeCamMediaTicket}{
        r:=httptest.NewRequest("GET","http://127.0.0.1:1234/private/api/ws?src=homecam_hd"+suffix,nil)
        r.Header.Set("Origin","http://127.0.0.1:1234")
        w:=httptest.NewRecorder();handler.ServeHTTP(w,r)
        if w.Code!=404{t.Fatal("unauthorized media accepted")}
    }
}

// Matching attacker-controlled Host/Origin or a different loopback port must
// not authenticate a media request, even if a ticket is known.
func TestHomeCamMediaOnlyListenerOrigin(t *testing.T) {
	HomeCamMediaTicket = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
	HomeCamRegisteredStream = func(name string) bool { return name == "homecam_hd" }
	defer func() { HomeCamMediaTicket = ""; HomeCamRegisteredStream = nil }()
	next := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { w.WriteHeader(204) })
	for _, tc := range []struct {
		listener, host string
		origins []string
		want int
	}{
		{"127.0.0.1:1234", "127.0.0.1:1234", []string{"http://127.0.0.1:1234"}, 204},
		{"127.0.0.1:1234", "rebind.invalid:1234", []string{"http://rebind.invalid:1234"}, 404},
		{"127.0.0.1:1234", "127.0.0.1:4321", []string{"http://127.0.0.1:4321"}, 404},
		{"127.0.0.1:1234", "127.0.0.1:1234", []string{"http://rebind.invalid:1234"}, 404},
		{"127.0.0.1:1234", "rebind.invalid:1234", []string{"http://127.0.0.1:1234"}, 404},
		{"127.0.0.1:1234", "127.0.0.1:1234", []string{"http://127.0.0.1:1234", "http://rebind.invalid:1234"}, 404},
		{"127.0.0.1:1234", "127.0.0.1:1234", []string{"null"}, 404},
		{"0.0.0.0:1234", "0.0.0.0:1234", []string{"http://0.0.0.0:1234"}, 404},
		{"127.0.0.1:0", "127.0.0.1:0", []string{"http://127.0.0.1:0"}, 404},
	} {
		handler := homecamMediaOnly(next, "/private", tc.listener)
		r := httptest.NewRequest("GET", "http://"+tc.host+"/private/api/ws?src=homecam_hd&ticket="+HomeCamMediaTicket, nil)
		for _, origin := range tc.origins { r.Header.Add("Origin", origin) }
		w := httptest.NewRecorder()
		handler.ServeHTTP(w, r)
		if w.Code != tc.want { t.Errorf("listener %s host %s: got %d want %d", tc.listener, tc.host, w.Code, tc.want) }
	}
	handler := homecamMediaOnly(next, "/private", "127.0.0.1:1234")
	r := httptest.NewRequest("GET", "http://rebind.invalid:1234/private/homecam.html", nil)
	w := httptest.NewRecorder()
	handler.ServeHTTP(w, r)
	if w.Code != 404 { t.Fatal("static asset accessible through wrong Host") }
}
