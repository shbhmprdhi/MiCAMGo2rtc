package app

import "regexp"

var homeCamStreamName = regexp.MustCompile("^hc_[0-9a-f]{32}_(hd|sd|q3|qauto)$")

func IsHomeCamStreamName(name string) bool {
    return name=="homecam_hd" || name=="homecam_sd" || homeCamStreamName.MatchString(name)
}

func IsHomeCamRegistrationStream(name string) bool {
    return IsHomeCamStreamName(name) && (len(name)>3 && (name[len(name)-3:]=="_hd" || name[len(name)-3:]=="_sd"))
}
