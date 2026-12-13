#!/usr/bin/env python3
"""Keep RDT/recording storage out of the streaming release; retain live diagnostics."""
from pathlib import Path
import os
import json
root = Path(__file__).resolve().parents[1]
# The maintainer-authorized project PR may compile the exact foundation
# overlays and explicitly named private Lab files; all other contexts retain
# the original prohibition until reviewed integration.
def foundation_context(env, event):
    return (env.get("GITHUB_REPOSITORY") == "shbhmprdhi/MiCAMGo2rtc"
            and env.get("GITHUB_EVENT_NAME") == "pull_request"
            and env.get("GITHUB_HEAD_REF") == "project/time-capsule"
            and env.get("GITHUB_BASE_REF") == "main"
            and event.get("pull_request", {}).get("head", {}).get("repo", {}).get("full_name") == "shbhmprdhi/MiCAMGo2rtc")

event = {}
if os.environ.get("GITHUB_EVENT_NAME") == "pull_request":
    try:
        event = json.loads(Path(os.environ.get("GITHUB_EVENT_PATH", "")).read_text())
    except (OSError, ValueError):
        pass  # Missing or invalid event data never permits the exception.
foundation = foundation_context(os.environ, event)
foundation_files = {
    "engine/RDT-NOTICE.txt",
    "engine/rdt_probe.go", "engine/rdt_probe_test.go",
    "engine/rdt_transport.go", "engine/rdt_transport_test.go",
    "app/src/main/java/com/homecam/local/ArchiveLab.kt",
}
for folder in ("engine", "app/src/main/java", "web", "tools", "tests"):
    for p in (root / folder).rglob("*"):
        if p.is_file():
            relative = p.relative_to(root).as_posix()
            if foundation and relative in foundation_files:
                continue
            assert not (p.name.lower().startswith("rdt") or p.name == "ArchiveLab.kt" or "android-archive" in p.parts), str(p)
for path in ("web/homecam.js", "web/homecam.html", "engine/camera_registry.go",
             "app/src/main/java/com/homecam/local/EngineControl.kt",
             "app/src/main/java/com/homecam/local/EngineService.kt",
             "app/src/main/java/com/homecam/local/ControlBridge.kt",
             ".github/workflows/android.yml"):
    source = (root / path).read_text().lower()
    if not foundation:
        assert "archive-lab" not in source and "archiveLab".lower() not in source, f"{path}: archive lab not integrated"
    for token in ("rdt-test", "rdt-export", "apihomecamrdt", "rdtprobe", "rdt_probe", "rdt_transport"):
        if foundation and path == ".github/workflows/android.yml" and token in ("rdt_probe", "rdt_transport"):
            # Permit only the two exact overlay-copy lines, not runtime routes
            # or arbitrary workflow references.
            allowed = {
                "          cp engine/miss_motor.go engine/miss_motor_test.go engine/probe_replay.go engine/probe_replay_test.go engine/session_auth_test.go engine/rdt_probe.go engine/rdt_probe_test.go upstream/pkg/xiaomi/miss/",
                "          cp engine/rdt_transport.go engine/rdt_transport_test.go upstream/pkg/xiaomi/miss/cs2/",
            }
            assert all(line in allowed for line in source.splitlines() if token in line), f"{path}: {token}"
        else:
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
print("Streaming diagnostics retained; " + ("authorized project Lab checked" if foundation else "recording/storage code excluded"))
