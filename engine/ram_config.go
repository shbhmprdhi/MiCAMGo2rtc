package app

import (
    "errors"
    "encoding/binary"
    "io"
    "github.com/AlexxIT/go2rtc/pkg/yaml"
)

// ReadHomeCamBootstrap accepts only the initial private vault socket frame:
// HCV2, 64 lowercase ASCII hex ticket bytes, uint32 big-endian size, YAML.
// The ticket is a distinct runtime value, never part of saved configuration.
const HomeCamMaxConfig = 1024 * 1024

func ReadHomeCamBootstrap(r io.Reader) (string, []byte, error) {
    var header [68]byte
    defer clear(header[:])
    if _, err := io.ReadFull(r, header[:]); err != nil {
        return "", nil, errors.New("invalid vault bootstrap header")
    }
    if string(header[:4]) != "HCV2" {
        return "", nil, errors.New("unsupported vault bootstrap version")
    }
    for _, b := range header[4:] {
        if !(b >= '0' && b <= '9' || b >= 'a' && b <= 'f') {
            return "", nil, errors.New("invalid media ticket")
        }
    }
    var n uint32
    if err := binary.Read(r, binary.BigEndian, &n); err != nil || n > HomeCamMaxConfig {
        return "", nil, errors.New("invalid vault configuration size")
    }
    data := make([]byte, n)
    if _, err := io.ReadFull(r, data); err != nil {
        clear(data)
        return "", nil, errors.New("truncated vault configuration")
    }
    return string(header[4:]), data, nil
}

var homecamConfig []byte
var homecamPersist func([]byte) error

// InitHomeCamConfig is called once before app.Init; configuration remains in RAM.
func InitHomeCamConfig(data []byte, persist func([]byte) error) error {
    if persist == nil { return errors.New("missing config persistence channel") }
    var parsed map[string]any
    if err := yaml.Unmarshal(data, &parsed); err != nil { return errors.New("invalid saved configuration") }
    // Only app-owned state is accepted, not listener or publishing overrides.
    for k := range parsed {
        switch k { case "xiaomi", "streams", "preload", "env", "homecam", "homecam_sessions": default: return errors.New("unsupported saved configuration") }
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

// Session secrets are written only via the acknowledged Android Keystore vault.
// No generic config API can write this section.
func SaveHomeCamSession(id string, value any) error {
    configMu.Lock()
    defer configMu.Unlock()
    if homecamPersist==nil || !IsHomeCamRegistrationStream("hc_"+id+"_hd") {return errors.New("invalid session")}
    next,err:=yaml.Patch(homecamConfig,[]string{"homecam_sessions",id},value)
    if err!=nil{return errors.New("session persistence failed")}
    if err=homecamPersist(next);err!=nil{return errors.New("encrypted session write failed")}
    homecamConfig=next
    return nil
}
