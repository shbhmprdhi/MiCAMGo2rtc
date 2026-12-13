#!/usr/bin/env python3
"""Allow only the reviewed Phase 2 Lab; retain live diagnostics and private boundaries."""
from pathlib import Path
root = Path(__file__).resolve().parents[1]
# Reviewed source policy, independent of branch/event environment. This
# does not authorize signing; the workflow retains its main-only guard.
# The exact Phase 2 overlay list is the only RDT/ArchiveLab exception.
lab_files = {
    "engine/RDT-NOTICE.txt",
    "engine/rdt_probe.go", "engine/rdt_probe_test.go",
    "engine/rdt_transport.go", "engine/rdt_transport_test.go",
    "app/src/main/java/com/homecam/local/ArchiveLab.kt",
    "app/src/androidTest/java/com/homecam/local/ArchiveFrameTest.kt",
}
for folder in ("engine", "app/src/main/java", "app/src/androidTest/java", "web", "tools", "tests"):
    for p in (root / folder).rglob("*"):
        if p.is_file():
            relative = p.relative_to(root).as_posix()
            if relative in lab_files:
                continue
            assert not (p.name.lower().startswith("rdt") or p.name.lower().startswith("archive") or "android-archive" in p.parts), str(p)
for path in ("web/homecam.js", "web/homecam.html", "engine/camera_registry.go",
             "app/src/main/java/com/homecam/local/EngineControl.kt",
             "app/src/main/java/com/homecam/local/EngineService.kt",
             "app/src/main/java/com/homecam/local/ControlBridge.kt",
             ".github/workflows/android.yml"):
    source = (root / path).read_text().lower()
    for token in ("rdt-test", "rdt-export", "apihomecamrdt", "rdtprobe", "rdt_probe", "rdt_transport"):
        if path == ".github/workflows/android.yml" and token in ("rdt_probe", "rdt_transport"):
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


# No generic WebView IPC access to archive; only the explicit native entry.
control = (root / "app/src/main/java/com/homecam/local/EngineControl.kt").read_text()
generic = control.split("fun archive(", 1)[0]
assert "archive-lab" not in generic
assert control.count("POST $base/api/homecam/archive-lab HTTP/1.0") == 2
assert "archive-lab" not in (root / "engine/control_routes.go").read_text()
assert '"api/homecam/archive-lab", apiHomeCamArchiveLab' in (root / "engine/camera_registry.go").read_text()
assert 'id="archiveLab"' in (root / "web/homecam.html").read_text()
assert "nativeCall('archive-lab')" in (root / "web/homecam.js").read_text()
assert all((root / path).is_file() for path in lab_files)
# Signing remains limited to trusted main and a single isolated step.
workflow = (root / ".github/workflows/android.yml").read_text()
assert workflow.count("secrets.HOMECAM_SIGNING_KEY") == 1
assert "needs: verify-signed" in workflow and "needs: sign" in workflow
assert "github.ref == 'refs/heads/main'" in workflow
assert "nativeCall('archive-timeline')" in (root / "web/homecam.js").read_text()
assert "archive-timeline" not in generic
assert "bundle-sn-pro.sh" in workflow
print("Streaming diagnostics retained; bounded private Lab and manual timeline checked")
