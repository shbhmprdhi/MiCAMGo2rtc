package main

import (
    "os"
    "github.com/AlexxIT/go2rtc/internal/app"
    "github.com/AlexxIT/go2rtc/internal/api"
    "github.com/AlexxIT/go2rtc/internal/api/ws"
    "github.com/AlexxIT/go2rtc/internal/streams"
    "github.com/AlexxIT/go2rtc/internal/mp4"
    "github.com/AlexxIT/go2rtc/internal/webrtc"
    "github.com/AlexxIT/go2rtc/internal/xiaomi"
    "github.com/AlexxIT/go2rtc/pkg/shell"
)

var engineVersion = "dev" // Set from gradle.properties by the Android build.

func main() {
    config, err := openHomeCamConfig()
    if err != nil { os.Exit(1) }
    defer config.Close()
    app.Version = engineVersion
    app.Init()
    api.HomeCamMediaTicket = os.Getenv("HOMECAM_MEDIA_TICKET")
    _ = os.Unsetenv("HOMECAM_MEDIA_TICKET")
    if len(api.HomeCamMediaTicket)!=64 {os.Exit(1)}
    api.HomeCamRegisteredStream = func(name string) bool { return streams.Get(name)!=nil }
    api.Init()
    ws.Init()
    streams.Init()
    mp4.Init()
    webrtc.Init()
    xiaomi.Init()
    xiaomi.InitHomeCamRegistry()
    shell.RunUntilSignal()
}
