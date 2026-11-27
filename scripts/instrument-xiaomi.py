"""Patch pinned upstream: cloud only in explicit prepare, never in stream dialing."""
import sys
from pathlib import Path
p = Path(sys.argv[1])
s = p.read_text()
old = '''		if u.User != nil {
			rawURL, err = getCameraURL(u)
			if err != nil {
				return nil, err
			}
		}

		log.Debug().Msgf("xiaomi: dial %s", rawURL)

		return xiaomi.Dial(rawURL)'''
new = '''		rawURL, err = offlineSource(u)
		if err != nil {
			log.Info().Msg("homecam_offline_blocked")
			return nil, err
		}
		log.Info().Msg("homecam_offline_cache_hit")
		log.Info().Msg("homecam_camera_begin")
		producer, err := xiaomi.Dial(rawURL)
		if err != nil {
			log.Info().Msg("homecam_camera_failed")
		} else {
			log.Info().Msg("homecam_camera_ok")
		}
		return producer, err'''
assert s.count(old) == 1
s = s.replace(old, new)
old = '	api.HandleFunc("api/xiaomi", apiXiaomi)'
assert s.count(old) == 1
s = s.replace(old, '\tapi.HandleFunc("api/xiaomi", guardedXiaomi)\n\tapi.HandleFunc("api/homecam/prepare", guardedPrepare)')
# Never reuse an old cloud client after a successful manual sign-in.
old = '\t\tcloudsMu.Lock()\n\t\tif tokens == nil {'
assert s.count(old) == 1
s = s.replace(old, '\t\tcloudsMu.Lock()\n\t\tdelete(clouds, userID)\n\t\tif tokens == nil {')
p.write_text(s)
# CS2 media must come from the camera peer selected in the LAN handshake.
p = p.parent.parent.parent / "pkg/xiaomi/miss/cs2/conn.go"
s = p.read_text()
old = 'if string(addr.IP) == string(c.addr.IP) || n >= 8 {'
assert s.count(old) == 1
p.write_text(s.replace(old,'if addr.IP.Equal(c.addr.IP) && addr.Port == c.addr.Port && n >= 4 {'))

# Stop immediately on explicit HTTP security/rate-limit responses, including redirects.
p = Path(sys.argv[1]).parent.parent.parent / "pkg/xiaomi/cloud.go"
s = p.read_text()
old = 'client: &http.Client{Timeout: 15 * time.Second},'
assert s.count(old) == 1
s = s.replace(old, 'client: &http.Client{Timeout: 15 * time.Second, Transport: homecamCloudTransport{}},')
# Reject incomplete token login instead of making another HTTP request.
old = '\treturn c.finishAuth(v1.Location)'
# LoginWithVerify also has this expression; patch only LoginWithToken.
i = s.index('func (c *Cloud) LoginWithToken')
tail = s[i:]
assert tail.count(old) == 1
s = s[:i]+tail.replace(old, '\tif v1.Location == "" { return errors.New("xiaomi: token rejected") }\n'+old)
s += '''
// HomeCam never retries explicit security or rate-limit responses.
type homecamCloudTransport struct{}
func (homecamCloudTransport) RoundTrip(r *http.Request) (*http.Response,error) {
    res,err := http.DefaultTransport.RoundTrip(r)
    if err != nil { return nil,err }
    if res.StatusCode == 401 || res.StatusCode == 403 || res.StatusCode == 429 {
        res.Body.Close()
        return nil,fmt.Errorf("xiaomi cloud security response HTTP %d",res.StatusCode)
    }
    return res,nil
}
'''
p.write_text(s)
