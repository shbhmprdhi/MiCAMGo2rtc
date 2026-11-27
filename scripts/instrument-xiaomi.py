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
p.write_text(s.replace(old, old+'\n\tapi.HandleFunc("api/homecam/prepare", apiPrepareOffline)'))
# CS2 media must come from the camera peer selected in the LAN handshake.
p = p.parent.parent.parent / "pkg/xiaomi/miss/cs2/conn.go"
s = p.read_text()
old = 'if string(addr.IP) == string(c.addr.IP) || n >= 8 {'
assert s.count(old) == 1
p.write_text(s.replace(old,'if addr.IP.Equal(c.addr.IP) && addr.Port == c.addr.Port && n >= 4 {'))
