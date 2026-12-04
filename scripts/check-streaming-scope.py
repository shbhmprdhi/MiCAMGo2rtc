#!/usr/bin/env python3
"""Keep RDT/recording storage out of the streaming release; retain live diagnostics."""
from pathlib import Path
root = Path(__file__).resolve().parents[1]
for folder in ("engine", "app/src/main/java", "web", "tools", "tests"):
    for p in (root / folder).rglob("*"):
        if p.is_file():
            assert not (p.name.lower().startswith("rdt") or "android-archive" in p.parts), str(p)
for path in ("web/homecam.js", "web/homecam.html", "engine/camera_registry.go",
             "app/src/main/java/com/homecam/local/EngineControl.kt",
             "app/src/main/java/com/homecam/local/EngineService.kt",
             "app/src/main/java/com/homecam/local/ControlBridge.kt",
             ".github/workflows/android.yml"):
    source = (root / path).read_text().lower()
    for token in ("rdt-test", "rdt-export", "apihomecamrdt", "rdtprobe", "rdt_probe", "rdt_transport"):
        assert token not in source, f"{path}: {token}"
for path, required in {
    # One detailed toggle controls both video and protocol logging. Keep the
    # capabilities, not the old split-menu IDs, as the regression contract.
    "web/homecam.html": ('id="verbose"', 'id="diagnostics"', 'id="benchmark"', 'id="benchmarkStop"'),
    "web/homecam.js": ("verbosePlayback", "sampleProtocol", "frameDelta",
                       "getProtocolDebug(verbosePlayback)", "runBenchmark", "cancelBenchmark"),
    "engine/camera_registry.go": ("apiHomeCamProtocol", "apiHomeCamBenchmarkMemory"),
    "engine/offline.go": ("homecam_session_detail",),
    "app/src/main/java/com/homecam/local/ControlBridge.kt": ('"protocol-debug"', '"protocol-event"', '"benchmark-memory"'),
    "app/src/main/java/com/homecam/local/MainActivity.kt": ("Diagnostics.report()",),
    "app/src/main/java/com/homecam/local/Diagnostics.java": ("sessionSnapshot()", "session(event,false)", "static synchronized String report()"),
}.items():
    source = (root / path).read_text()
    for token in required:
        assert token in source, f"{path}: missing {token}"
assert (root / "app/src/main/java/com/homecam/local/DiagnosticStore.java").is_file()
print("Streaming diagnostics retained; recording/storage code excluded")
