"""Add fixed, credential-free connection-stage events to the pinned upstream."""
import sys
from pathlib import Path
p = Path(sys.argv[1])
s = p.read_text()
old = '''		if u.User != nil {
			rawURL, err = getCameraURL(u)
			if err != nil {
				return nil, err
			}
		}'''
new = '''		if u.User != nil {
			log.Info().Msg("homecam_cloud_begin")
			rawURL, err = getCameraURL(u)
			if err != nil {
				log.Info().Msg("homecam_cloud_failed")
				return nil, err
			}
			log.Info().Msg("homecam_cloud_ok")
		}'''
assert s.count(old) == 1
s = s.replace(old, new)
old = "		return xiaomi.Dial(rawURL)"
new = '''		log.Info().Msg("homecam_camera_begin")
		producer, err := xiaomi.Dial(rawURL)
		if err != nil {
			log.Info().Msg("homecam_camera_failed")
		} else {
			log.Info().Msg("homecam_camera_ok")
		}
		return producer, err'''
assert s.count(old) == 1
p.write_text(s.replace(old,new))
