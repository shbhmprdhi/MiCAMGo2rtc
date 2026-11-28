package api

import "net/http"

// The legacy WebView needs static assets and one media WebSocket. All
// configuration, account, discovery and preparation APIs are Unix-only.
func homecamMediaOnly(next http.Handler, base string) http.Handler {
    return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
        if r.Method != http.MethodGet || r.URL.RawPath != "" {
            http.NotFound(w, r)
            return
        }
        switch r.URL.Path {
        case base + "/homecam.html", base + "/homecam.js", base + "/video-rtc.js":
            if r.URL.RawQuery == "" {
                next.ServeHTTP(w, r)
                return
            }
        case base + "/api/ws":
            q := r.URL.Query()
            if len(q) == 1 && len(q["src"]) == 1 && (q.Get("src") == "homecam_hd" || q.Get("src") == "homecam_sd") &&
                r.Header.Get("Origin") == "http://" + r.Host {
                next.ServeHTTP(w, r)
                return
            }
        }
        http.NotFound(w, r)
    })
}
