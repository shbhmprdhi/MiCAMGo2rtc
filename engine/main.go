package main

import (
    "github.com/AlexxIT/go2rtc/internal/app"
    "github.com/AlexxIT/go2rtc/internal/api"
    "github.com/AlexxIT/go2rtc/internal/api/ws"
    "github.com/AlexxIT/go2rtc/internal/streams"
    "github.com/AlexxIT/go2rtc/internal/mp4"
    "github.com/AlexxIT/go2rtc/internal/webrtc"
    "github.com/AlexxIT/go2rtc/internal/xiaomi"
    "github.com/AlexxIT/go2rtc/pkg/shell"
)

func main() {
    app.Version = "1.9.15"
    app.Init()
    api.Init()
    ws.Init()
    streams.Init()
    mp4.Init()
    webrtc.Init()
    xiaomi.Init()
    shell.RunUntilSignal()
}
