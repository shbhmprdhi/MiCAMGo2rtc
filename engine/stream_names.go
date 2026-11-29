package app

import "regexp"

var homeCamStreamName = regexp.MustCompile("^hc_[0-9a-f]{32}_(hd|sd)$")

func IsHomeCamStreamName(name string) bool {
    return name=="homecam_hd" || name=="homecam_sd" || homeCamStreamName.MatchString(name)
}
