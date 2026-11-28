package api

import (
    "net/http"
    "net/http/httptest"
    "testing"
)

func TestHomeCamMediaOnly(t *testing.T) {
    next := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { w.WriteHeader(204) })
    handler := homecamMediaOnly(next, "/private")
    for _, tc := range []struct{ method, path, origin string; want int }{
        {"GET", "/private/homecam.html", "", 204},
        {"GET", "/private/video-rtc.js", "", 204},
        {"GET", "/private/api/ws?src=homecam_hd", "http://127.0.0.1:1234", 204},
        {"GET", "/private/api/ws?src=homecam_sd", "http://127.0.0.1:1234", 204},
        {"GET", "/private/api/ws?src=homecam_hd", "", 404},
        {"GET", "/private/api/ws?src=other", "http://127.0.0.1:1234", 404},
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
        r := httptest.NewRequest(tc.method, "http://127.0.0.1:1234"+tc.path, nil)
        if tc.origin != "" { r.Header.Set("Origin", tc.origin) }
        w := httptest.NewRecorder()
        handler.ServeHTTP(w,r)
        if w.Code != tc.want { t.Errorf("%s %s: got %d, want %d",tc.method,tc.path,w.Code,tc.want) }
    }
}
