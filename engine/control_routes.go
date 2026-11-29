package api

import (
    "net/http"
    "crypto/subtle"
    "net/url"
    "github.com/AlexxIT/go2rtc/internal/app"
)

// Set before listeners initialize; the callback only accepts registered streams.
var HomeCamRegisteredStream func(string) bool
var HomeCamMediaTicket string

// The legacy WebView needs static assets and one media WebSocket. All
// configuration, account, discovery and preparation APIs are Unix-only.
func homecamMediaOnly(next http.Handler, base string) http.Handler {
    return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
        if r.Method != http.MethodGet || r.URL.RawPath != "" {
            http.NotFound(w, r)
            return
        }
        switch r.URL.Path {
        case base + "/homecam.html", base + "/homecam.js", base + "/video-rtc.js", base + "/session-policy.js":
            if r.URL.RawQuery == "" {
                next.ServeHTTP(w, r)
                return
            }
        case base + "/api/ws":
            q, err := url.ParseQuery(r.URL.RawQuery)
            if err == nil && len(q) == 2 && len(q["src"]) == 1 && len(q["ticket"]) == 1 &&
                len(HomeCamMediaTicket)==64 && subtle.ConstantTimeCompare([]byte(q.Get("ticket")),[]byte(HomeCamMediaTicket))==1 &&
                app.IsHomeCamStreamName(q.Get("src")) &&
                HomeCamRegisteredStream != nil && HomeCamRegisteredStream(q.Get("src")) &&
                r.Header.Get("Origin") == "http://" + r.Host {
                // Strip the ticket before upstream dispatch or upstream request logging.
                q.Del("ticket")
                r = r.Clone(r.Context())
                r.URL.RawQuery = q.Encode()
                r.RequestURI = r.URL.RequestURI()
                next.ServeHTTP(w, r)
                return
            }
        }
        http.NotFound(w, r)
    })
}
