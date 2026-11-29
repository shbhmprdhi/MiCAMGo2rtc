package app

import (
    "errors"
    "github.com/AlexxIT/go2rtc/pkg/yaml"
)

var homecamConfig []byte
var homecamPersist func([]byte) error

// InitHomeCamConfig is called once before app.Init; configuration remains in RAM.
func InitHomeCamConfig(data []byte, persist func([]byte) error) error {
    if persist == nil { return errors.New("missing config persistence channel") }
    var parsed map[string]any
    if err := yaml.Unmarshal(data, &parsed); err != nil { return errors.New("invalid saved configuration") }
    // Only app-owned state is accepted, not listener or publishing overrides.
    for k := range parsed {
        switch k { case "xiaomi", "streams", "preload", "env", "homecam": default: return errors.New("unsupported saved configuration") }
    }
    homecamConfig = append([]byte(nil), data...)
    homecamPersist = persist
    return nil
}

func patchHomeCamConfig(path []string, value any) error {
    configMu.Lock()
    defer configMu.Unlock()
    if len(path) != 2 { return errors.New("invalid config update") }
    switch path[0] { case "xiaomi", "streams", "preload", "env": default: return errors.New("unsupported config update") }
    next, err := yaml.Patch(homecamConfig, path, value)
    if err != nil { return errors.New("configuration update failed") }
    if err = homecamPersist(next); err != nil { return errors.New("encrypted configuration write failed") }
    homecamConfig = next
    return nil
}

// SaveHomeCamCamera commits both profiles and display name in one acknowledged vault write.
func SaveHomeCamCamera(id, name, hd, sd string) error {
    configMu.Lock()
    defer configMu.Unlock()
    if homecamPersist==nil || !IsHomeCamStreamName("hc_"+id+"_hd") {return errors.New("invalid camera registration")}
    next,err:=yaml.Patch(homecamConfig,[]string{"streams","hc_"+id+"_hd"},[]string{hd})
    if err==nil {next,err=yaml.Patch(next,[]string{"streams","hc_"+id+"_sd"},[]string{sd})}
    if err==nil {next,err=yaml.Patch(next,[]string{"homecam",id},name)}
    if err!=nil{return errors.New("camera registration failed")}
    if err=homecamPersist(next);err!=nil{return errors.New("encrypted configuration write failed")}
    homecamConfig=next
    return nil
}
