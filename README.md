# MiCamGo2RTC

Fast, private, local-first Android live viewing for compatible Xiaomi / Mi Home cameras. Open the app to live previews, tap a camera for full quality, then leave. No home server, root, PC or Termux required.

[Download signed APK](https://github.com/shbhmprdhi/MiCAMGo2rtc/releases) · [Builds](https://github.com/shbhmprdhi/MiCAMGo2rtc/actions) · [Security](SECURITY.md) · [Work orders](https://github.com/shbhmprdhi/MiCAMGo2rtc/issues)

## Install and update

Install the newest signed testing APK from GitHub Releases. Subsequent versions use **Settings → Check for updates**, or the app's automatic daily check after startup. Confirm Android's installer; permit installation from this app if prompted. Do not uninstall or clear app data to update: package `com.homecam.local`, signing identity, encrypted credentials and saved cameras must remain compatible. Debug/PR packages are not signed updates. Internet is required for updates, not ordinary local viewing. The engine notification is optional: Settings → Manage engine notification requests Android 13+ permission once when chosen, then opens Android notification settings. When enabled, the foreground notification includes a Stop action.

## Product requirements

- One-time Xiaomi sign-in, region (India default), verification when required, discovery and registration of up to eight compatible local cameras; independent feeds, automatic start, no repeated login or Play button in normal viewing.
- Three destinations: Home, Calendar & Timeline, and Me/Settings. Home SD (subtype 1); fullscreen immersive landscape at actual maximum verified resolution (q3 first where supported), HD/auto/SD fallback, Fit/Fill, pinch 1–5×, pan/double-tap/reset, PTZ and explicit single-camera unmute. Mute at launch, entry/exit and resume. Keep working MSE/WebRTC path; native Media3 experiment remains optional.
- Local LAN original encoded media, no routine transcode, relay, public HTTP/RTSP/STUN or cloud fallback. Cloud only for guarded login, discovery and necessary credential preparation/renewal with consent. Keep bounded local retry, independent camera failures and strict identity/address checks.
- No permanent background streaming; suspend hidden decoders, bound any existing-producer warm lease (20 s/eight max), cancel on background. Optional session-only smooth quality switching: one extra exact SD/q3 profile; selected SD retention ≤5 s, peer ≤10 s, ≤2 cameras, fail closed/normal sequential fallback. No new hidden dial.
- Encrypted Keystore vault, private control IPC, sanitized local diagnostics, original package/signing identity and immutable versioned releases. No undocumented protocol commands. The approved recording features are the explicit read-only Phase 2 Archive Lab and Phase 3 manual catalogue/download work; [RDT/storage experiments](https://github.com/shbhmprdhi/MiCAMGo2rtc/tree/experimental/rdt-storage-diagnostics) remain historical and paused.

## Archive Lab (Phase 2 testing only)
Open Settings → Archive Lab (read-only). Supported registered CS2 camera, retained offline credentials, one index then one completed original clip. No routine cloud renewal or automatic archive reads. Leaving the dialog/background cancels camera activity; live producers take priority. Phone candidates stay app-private until explicit export to Downloads/Mi Cam Archives (Android 10+); no SD writes or deletion. The 16 MiB per-clip and 128 MiB staging limits are deliberate test bounds, not card benchmarks. Copy the sanitized Lab report and follow [the physical validation checklist](docs/agent/ARCHIVE_LAB_TEST.md). Calendar, timeline and sync remain gated on physical evidence.

## Physical evidence and goals

Reference device: Xiaomi Mi 11 Lite NE 5G (Snapdragon 778G, ARM64), Android 16/PixelOS API 36, two Xiaomi 360° Home Security Camera 2K MJSXJ18CM (`chuangmi.camera.029b06`, observed firmware 5.1.6_0500, CS2 TCP private LAN, H.265 2304×1296). Default mobile-data label does not prove remote streaming. Hardware-backed Keystore status not attested.

Exact camera model reference: [029b06 MIoT service specification](https://home.miot-spec.com/en/spec/chuangmi.camera.029b06) (camera controls, SD-card properties and AI detection events). See [RDT protocol evidence and limitations](docs/agent/RDT_EVENT_EVIDENCE.md) before using these definitions in local recording features.

| Historical observation | Result |
| --- | --- |
| Alpha46/47 | Maintainer confirmed quick seamless fullscreen/SD return; Alpha47 ten benchmark playback passes, four handoffs, 18 local idle observations |
| Alpha50 (7 Dec 2026) | Activity to first frame 1278 ms, both about 1325 ms, one fresh launch; cached credentials accepted at 677 min |
| Alpha51 (7 Dec 2026) | Eight fresh-engine starts complete; first/all medians 731.5/834.5 ms; first <1 s 7/8, all <1 s 6/8; maximum 10875/12748 ms; latest WebView/engine overlap 129 ms, both runtime handoffs passed |

These are maintainer device observations, not controlled comparisons. Alpha51 includes two unknown-auth outcomes and two successful renewals; attribution to the slow launch and exact credential expiry are unverified. Fresh engine is not proof of cold Android process. First frame is measured from Activity construction, not launcher tap; player-only TTFF, buffered-ahead duration and glass-to-glass latency are separate metrics. Goals: first usable UI <500 ms, consistently sub-second fresh/prepared startup where possible, <500 ms glass-to-glass (not yet measured), bounded CPU/memory/thermal/battery use. See [historical measurements](docs/history-through-alpha51.md) and [evidence index](docs/agent/EVIDENCE.md).

## Architecture and source

~~~mermaid
flowchart TD
    UI["Kotlin Activity + bundled WebView"] --> B["Restricted ControlBridge"]
    B --> C["Private Unix HTTP control"]
    C <--> E["Supervised embedded go2rtc"]
    UI <-->|"Ticketed loopback media"| E
    N["Optional native Media3 / SurfaceView"] <-->|"Private Unix fMP4"| E
    E <-->|"Framed RAM config / commit ACK"| V["Keystore-encrypted vault"]
    E <-->|"Direct LAN MISS"| A["Registered cameras"]
    E -->|"Guarded operations"| X["Xiaomi cloud"]
    U["AppUpdater"] -->|"HTTPS signed APK"| G["GitHub Releases"]
~~~

- `app/`: Activity, foreground service, vault, bridge, native test, updater and diagnostic store. Non-exported connectedDevice service, non-sticky bounded crash recovery, stops on finish/task removal; normal WebView startup overlaps engine work. WebView page/bridge bound to exact engine generation.
- `web/`: dashboard HTML, camera session/onboarding/benchmark logic and tested session policy. Bounded MSE pending queue, adaptive buffer target 650 ms or 1 s, first-frame watchdog 30 s, stall 12 s; no unsupported forced-IDR commands.
- `engine/`, `patches/go2rtc/`: pinned go2rtc overlays and checked patches. Stable exact camera registry, RFC1918 literal IPv4 restriction, typed auth/local retry, guarded cloud, active-producer PTZ, bounded one-shot probe replay, warm/native IPC.
- `tests/`, `app/src/androidTest/`, `scripts/`, `.github/workflows/`: CI validation, signed release, audits and exact-head promotion.

## Security and dependency audit

Read [SECURITY.md](SECURITY.md). Private Unix control/vault sockets, AES-GCM/Keystore, restricted WebView main frame/origin, registered stream and 256-bit random ticket delivered in a versioned initial private vault frame (not argv/environment or persisted YAML); transitional TCP assets/media bind to the actual literal loopback listener Host and media Origin. This does not replace OS-level media isolation. Retain cloud budget (12 actions/10 min, no success cooldown; 15 min failure/interruption, 24 h security), original issuance age, encrypted retention (standard MISS up to 7 days, legacy/unknown 1 h) and explicit auth rejection semantics. Never treat unknown authentication/transport failure as proof a key expired. No scheduled probes or blind cloud retries.

Alpha51 signed CI [run 47894519688](https://github.com/shbhmprdhi/MiCAMGo2rtc/actions/runs/47894519688) reported Go 1.26.11, Guava 33.8.0-android in debug/release, zero detected affected binary calls in both ABIs and complete Maven OSV scan with zero advisory matches. Three module-level advisories without detected affected calls remain. Report-only; not a complete source-level reachability analysis or proof of security. Signing uses a fresh trusted-main runner; the build and signed APK verification/emulator jobs do not receive the key. Build output and toolchain are still trusted; independent build provenance and eventual removal of media TCP remain future work.

## Build, test and release

Version and pin: [gradle.properties](gradle.properties). JDK 17, Gradle wrapper 8.11.1, SDK/build-tools 35, minSdk 26, arm64-v8a/x86_64, NDK fallback 28.2.13676358, pinned Go 1.26.11. [Android workflow](.github/workflows/android.yml) is the authoritative recipe: fetch exact upstream, apply checked patches, copy overlays/assets, compile both CGO/PIE engines with 16 KiB alignment, assemble and test. Gradle alone cannot build a complete APK. See [patch notes](patches/go2rtc/README.md).

CI covers JS policies, Java diagnostic/migration tests, Go overlay tests, both ABIs, emulator startup/restart, Android instrumentation, signature and in-place upgrade. Retain [signed Alpha07/code17](https://github.com/shbhmprdhi/MiCAMGo2rtc/releases/tag/homecam-build-17) as the legacy upgrade baseline; the initial Archive Lab candidate also checks direct upgrade from [Alpha52/code62](https://github.com/shbhmprdhi/MiCAMGo2rtc/releases/tag/homecam-build-62). Only trusted main signs/publishes. Build/debug tests → same-run unsigned artifact → isolated signing → secret-free signed verification/upgrade → immutable publish; separate runners prevent prior build steps from sharing the signing runner filesystem/processes; same-repo eligible PRs require exact-head CI and owner `/release <full SHA>` before trusted promotion. Preserve signer and package; numeric tags `homecam-build-<versionCode>` carry signed APK, update.json, SHA256SUMS.txt and SIGNING-CERTIFICATE.txt. Never overwrite releases.

Physical validation is grouped by published signed release, not every commit: update in place, launch both cameras, sample fresh-engine timings across force-stops without clearing data, check fullscreen/SD return, audio, PTZ, zoom and lifecycle, and optionally run bounded benchmark. Keep full startup samples (including slow/incomplete attempts); report sanitized results and actual observations. No intentional repeated cloud login.

## Development and documentation

[AGENTS.md](AGENTS.md) is the coordination/release contract; [playbook](docs/agent/PLAYBOOK.md), [decisions](docs/agent/DECISIONS.md), [dated evidence](docs/agent/EVIDENCE.md) and [historical development notes through Alpha51](docs/history-through-alpha51.md) preserve details and rationale. Read live main SHA, CI, release and issues/PRs; `python3 scripts/agent-context.py` gives a read-only context report. Work in scoped branches, consolidate compatible changes, use regression tests and one signed release per reviewed batch. No unapproved dependency/signing changes, experimental storage merge, force pushes or destructive history cleanup.
