#!/usr/bin/env python3
"""Fail CI if paused feature sources or UI/IPC hooks re-enter streaming main."""
from pathlib import Path
root = Path(__file__).resolve().parents[1]
for path in ("engine", "app/src/main/java", "web", "tools"):
    directory = root / path
    if directory.exists():
        for p in directory.rglob("*"):
            if p.is_file():
                assert not (p.name.lower().startswith(("rdt", "diagnosticstore")) or "android-archive" in p.parts), str(p)
for path, forbidden in {
    "web/homecam.html": ("rdtTest", "rdtExport", "protocolDebug", 'id="verbose"', 'id="diagnostics"'),
    "web/homecam.js": ("homecam/rdt-test", "homecam/protocol", "protocol-event", "protocol-debug", "verbosePlayback", "frameDelta", "nativeCall('event'"),
    "app/src/main/java/com/homecam/local/ControlBridge.kt": ('"protocol-debug"', '"protocol-event"', '"diagnostics" ->', '"event" ->', '"rdt-export"'),
    "app/src/main/java/com/homecam/local/EngineControl.kt": ("api/homecam/rdt-test", "api/homecam/protocol"),
    "engine/camera_registry.go": ("apiHomeCamRDT", "apiHomeCamProtocol"),
    "engine/offline.go": ("homecam_session_detail",),
    "patches/go2rtc/0005-miss-timing.patch": ("homecam_miss_timing", "homecam_miss_first", "homecam_miss_replay"),
}.items():
    source = (root / path).read_text()
    for token in forbidden:
        assert token not in source, f"{path}: {token}"
print("Streaming-only feature boundaries passed")
