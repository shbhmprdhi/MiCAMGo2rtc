package yaml

import (
    "os"
    "testing"
)

func TestHomeCamRegistration(t *testing.T) {
    old := []byte("streams: {}\nxiaomi:\n  \"1234567890\": \"V1:synthetic-test-token\"\n")
    src := []string{"xiaomi://1234567890:i2@192.168.1.10?did=123&model=chuangmi.camera.029a02&subtype=hd"}
    if _, err := Patch(old, []string{"streams","homecam_hd"}, src); err == nil {
        t.Fatal("expected old inline-map configuration to reproduce registration failure")
    }
    data, err := os.ReadFile(os.Getenv("HOMECAM_MIGRATED_CONFIG"))
    if err != nil { t.Fatal(err) }
    for _, name := range []string{"homecam_hd", "homecam_sd"} {
        data, err = Patch(data, []string{"streams",name}, src)
        if err != nil { t.Fatal(err) }
    }
    var cfg struct {
        Xiaomi map[string]string `yaml:"xiaomi"`
        Streams map[string][]string `yaml:"streams"`
    }
    if err = Unmarshal(data,&cfg); err != nil { t.Fatal(err) }
    if cfg.Xiaomi["1234567890"] != "V1:synthetic-test-token" || len(cfg.Streams)!=2 {
        t.Fatal("migration failed to preserve login or streams")
    }
}
