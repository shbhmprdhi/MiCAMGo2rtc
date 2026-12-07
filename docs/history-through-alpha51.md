# Historical development notes through Alpha51

Archived README at [Alpha51 source](https://github.com/shbhmprdhi/MiCAMGo2rtc/blob/61cd037bdb11e2a1d66f142bfce762893d7386fe/README.md). The text below is preserved for engineering context, not a current status page: older statements and pending labels may have been superseded. See [current README](../README.md), [decisions](agent/DECISIONS.md), [evidence](agent/EVIDENCE.md) and live GitHub state.

# MiCamGo2RTC

> Official main is live streaming with advanced streaming/session diagnostics. RDT and recording storage/export (including their specific logging) are paused on [the experimental branch](https://github.com/shbhmprdhi/MiCAMGo2rtc/tree/experimental/rdt-storage-diagnostics).

Fast, private, local-first Android live viewing for Xiaomi / Mi Home cameras. Open the app, see all your cameras, tap one for a full-resolution view, then leave. No home server, Termux, root or PC required.

[Download signed APK / GitHub Releases](https://github.com/shbhmprdhi/MiCAMGo2rtc/releases) · [Active development PR](https://github.com/shbhmprdhi/MiCAMGo2rtc/pull/2) · [Builds](https://github.com/shbhmprdhi/MiCAMGo2rtc/actions) · [Security policy](../SECURITY.md)

## 1. Product context and requirements

The official Mi Home app works and provides many features, but even on the user's home Wi-Fi it can stream via Xiaomi servers, take too long to open a feed and show delayed video. The original makeshift go2rtc web app proved local streaming was possible. MiCamGo2RTC exists to make quick, on-the-go checks of the home effortless: open the app and see live video without navigating menus, pressing Play or waiting for repeated setup. Reliability, privacy, speed and useful picture quality matter more than replicating every Mi Home feature. Reuse the proven go2rtc Xiaomi implementation rather than rewrite the protocol; rebuild the UI/playback architecture where evidence justifies it. Mi Home-inspired UX, not copied proprietary code or assets.

### Non-negotiable requirements

- One-time Xiaomi sign-in, region selection (India default), verification when requested, automatic discovery and registration of all compatible local cameras (currently up to eight). No per-camera setup or Play button in normal use. Persist account, cameras, settings and valid sessions across restarts and signed updates.
- Immediate responsive dashboard, both cameras auto-playing independently. SD previews (subtype 1), maximum verified quality on fullscreen (subtype 3 first for supported MISS), automatic fallback to working HD/auto/SD. Never upscale or label a lower-resolution feed as 2K. Hide MSE/WebRTC choices from everyday users.
- Fullscreen automatically enters landscape; immersive edge-to-edge, Fit/Fill without stretch, pinch zoom 1–5×, pan, double-tap zoom, reset, translucent auto-hiding D-pad and audio controls. Back/Close restores prior orientation and SD dashboard. Muted by default at launch, entry/exit and resume; only explicit unmute plays one camera's audio.
- Direct LAN playback of original encoded media without routine transcoding, remote relay or cloud fallback. Cloud is for account login, discovery and necessary session preparation/renewal only. No uncontrolled cloud retries, bypass of cooldowns or public network exposure.
- No permanent background stream by default. Suspend invisible decoders, allow short bounded warm connections without decoding, let cameras sleep when not viewing. Any longer Instant View mode must be optional, Wi-Fi/network-aware and explicitly stoppable.
- Protect tokens and session credentials on device with Android Keystore and encrypted storage, private IPC, sanitized diagnostics, no hardcoded secrets or plaintext config on normal operation. Preserve the durable account-protection guard. Eventually remove transitional loopback media TCP.
- One existing GitHub repository, signing key, package identity, version source, CI workflow and testing release channel. Normal updates must preserve app data and not require uninstall, ZIP extraction or repeated sign-in.
- Stable bounded reconnect, independent camera failures, no unbounded buffers/producers or janky setup steps. Make performance claims only from measurements.

### Reference hardware

| Item | Configuration |
| --- | --- |
| Phone | Xiaomi Mi 11 Lite NE 5G, Indian version, Snapdragon 778G, ARM64 |
| OS | Android 16 / PixelOS (API 36, user-reported) |
| Cameras | 2 × Xiaomi 360° Home Security Camera 2K, MJSXJ18CM |
| Names in testing | Main Floor and Ground Floor (not needed in shared diagnostics) |
| Video | Advertised 2304×1296 H.265, 2.4 GHz Wi-Fi ([Xiaomi specifications](https://www.mi.com/in/product/xiaomi-360-home-security-camera-2k/specs/)) |
| Android build | minSdk 26, compile/target 35, arm64-v8a and x86_64 |
| Engine | go2rtc 1.9.15, pinned commit in gradle.properties |

Internal Xiaomi model identifier/firmware and hardware-backed Keystore status are not yet verified. Android may report mobile data as default network even when the direct camera LAN path works; do not treat that label alone as proof of remote streaming.

### Engineering goals (not guarantees)

Primary user-perceived startup metric: `App to first camera frame N ms` measures Activity construction to first rendered camera frame (not launcher tap or player-only TTFF). Record it alongside `Camera dashboard ready`, native shell first draw and engine launch/readiness timing; use repeated cold launches and warm returns as separate cohorts. No comparable physical Alpha50 measurements yet.

First usable UI under 500 ms; warm first video frame under 500 ms; prepared cold LAN first frame consistently under 1–3 s (sub-second stretch goal); glass-to-glass latency under 500 ms. Measure median/p95, not only best case; separate cloud setup, Activity start, engine readiness, packet/keyframe, decoder and rendering. Assess dual-stream bandwidth, CPU, memory, thermal behavior, battery and dropped frames on the reference hardware.

## 2. Current status and evidence

**Live state:** Read [gradle.properties](../gradle.properties) at the remote main SHA for source versions, [Actions](https://github.com/shbhmprdhi/MiCAMGo2rtc/actions) for exact-head CI and [Releases](https://github.com/shbhmprdhi/MiCAMGo2rtc/releases) for published testing APKs. For a fresh read-only report run `python3 scripts/agent-context.py`; do not treat historical measurements below as a live release status. See [AGENTS.md](../AGENTS.md) for the five-minute agent onboarding and [evidence index](../docs/agent/EVIDENCE.md) for dated build/physical anchors.

| Capability | Evidence / state |
| --- | --- |
| Kotlin/AndroidX, supervised engine, Unix control, encrypted RAM config | CI validated |
| One-time onboarding, automatic discovery, dual-camera home, account/session restore | User tested; valid sessions reused across process restarts without cloud calls in logs |
| Signed in-place updates and GitHub updater | CI upgrade test passed; user installed subsequent testing builds |
| Dual 2K H.265 at subtype 3 | Physically confirmed Alpha08, both cameras |
| SD home (640×360), 2K fullscreen, automatic landscape | Physically confirmed Alpha13/15 |
| Digital zoom, immersive player, Fit/Fill, muted transitions | Implemented; complete gesture/edge-case matrix pending |
| Audio | User confirmed audible on Home and fullscreen; separate WebRTC track when MSE has no audio |
| Local pan/tilt | User confirmed PTZ on Alpha13; up/down commands in logs. Full direction/model matrix pending |
| Advanced logging | User supplied sanitized engine/player data; interval metrics improved Alpha14 |
| Hidden-player suspension | Alpha14/15; logs confirm hidden decoders stop |
| Adaptive MSE buffering | Alpha14 target ~650 ms, relaxes toward 1 s on repeated waiting; actual latency not established |
| Persisted playback hints | Alpha15 implemented/CI validated; preference reuse needs targeted test |
| 20 s warm connection leases without decoding | Alpha15 implemented; logs show reconnects, benefit not yet proven. Alpha16 logs lease status and attempts native handoff retention |
| Native private Media3/MediaCodec 2K video | Alpha15 physically confirmed on both cameras; opt-in benchmark, not normal playback |
| Keyframe retention during codec probe | Alpha16 CI and physical results: six fresh connections, six replay hits; sub-second SD and 2K |
| Dependency vulnerability analysis | Alpha15 reports completed; findings not yet remediated |
| Compose/native feature parity, removal of media TCP | Pending |

### Measurements from physical device logs

All first-frame values below are from player start, not total Activity launch. Samples are small, not controlled benchmark distributions.

| Version / scenario | First rendered frame |
| --- | --- |
| Alpha08 two 2K MSE feeds | 3617 / 3728 ms |
| Alpha13 SD home/reopen | 3166–3414 ms |
| Alpha13 2K fullscreen | 3660 / 3674 ms |
| Alpha15 SD home/reopen | 2408–3445 ms |
| Alpha15 2K MSE fullscreen (usual keyframe wait) | 3659 / 3764 ms |
| Alpha15 native 2K, both cameras | 3668 / 3702 ms |
| Alpha15 early keyframe MSE | 643 ms (single best observation) |
| Alpha16 cold SD home | 289 / 461 ms |
| Alpha16 fresh 2K fullscreen MSE | 594 / 360 ms |
| Alpha16 warm native 2K handoff | 1109 / 898 ms |
| Alpha16 warm MSE return after native | 1849 / 953 ms |

Alpha15 engine milestones: connect 91–184 ms, first post-probe packet 201–505 ms, typical first post-probe keyframe 2261–3520 ms. Native decoder hardware flag true on both tests; initialization 93–97 ms. One keyframe arrived at 472 ms and the first MSE frame rendered at 643 ms. Keyframe availability, rather than decoder initialization, dominates measured cold startup. Engine and player clocks have different start points; comparisons are approximate. No controlled glass-to-glass latency measurement yet.

Alpha13 MSE buffered duration was ~0.9–1 s; this is not total live latency. Very high cumulative dropped-frame counts appeared while a second player was hidden and sometimes after reopening. Alpha14 stops invisible players and reports interval frame/drop counts and estimated rendered FPS; compare visible intervals on later builds before attributing every drop to hardware overload.

### Latest experiment: Alpha16

The pinned MISS codec probe reads initial media before attaching consumers. It may discard a usable initial keyframe, forcing a wait for the next GOP. No verified force-IDR command exists in the pinned implementation; do not invent one. Alpha16 retains a contiguous run beginning at a recognized random-access frame, including subsequent packets in order, at most 4 MiB, 64 packets and 750 ms per producer, RAM-only, one-shot. Stale/overflow data is discarded as a whole. Safe fallback is normal streaming. Diagnostics record replay hit/miss and packet count; first-packet timing now includes replay delivery. Physical Alpha16 logs show six fresh producers each replaying one packet, first fresh SD frames 289/461 ms and 2K fullscreen 594/360 ms. Warm reattachment can still wait for the next keyframe; no guarantee of consistently sub-second starts. Warm lease status and native handoff are also instrumented.

## 3. Architecture

### Current hybrid application

~~~mermaid
flowchart TD
    UI["Kotlin AndroidX Activity + bundled WebView dashboard"] --> B["Origin / main-frame restricted ControlBridge"]
    B --> C["EngineControl: bounded Unix HTTP IPC"]
    C <--> E["Embedded Go / go2rtc"]
    UI <-->|"Authorized loopback MSE + WebRTC audio"| E
    N["Opt-in Media3 / MediaCodec / SurfaceView"] <-->|"Private Unix fMP4 video"| E
    S["EngineService foreground supervisor"] --> E
    S <-->|"Framed config + commit ACK / Unix socket"| E
    S --> V["AES-256-GCM encrypted credential vault"]
    K["Android Keystore"] --> V
    E <-->|"Xiaomi MISS direct LAN"| A["Camera 1"]
    E <-->|"Xiaomi MISS direct LAN"| D["Camera 2"]
    E -->|"Guarded login / discovery / prepare"| X["Xiaomi cloud"]
    U["Native AppUpdater"] -->|"HTTPS public release metadata and signed APK"| G["GitHub Releases"]
~~~

The engine is packaged per ABI as an executable native library, launched by the supervised service in private storage; no runtime engine download. Kotlin shows a startup shell while the engine becomes ready. The production dashboard remains WebView-based, with native settings/bridge, and the native playback test is separate. No claim that the whole UI is Compose or that MSE uses a verified hardware decoder.

- **Onboarding:** sign-in → discovery → register compatible local cameras → guarded preparation sequentially. Home appears as soon as registrations exist; ready feeds start independently. Interrupted setup can resume with a saved account/consent on validated Wi-Fi. Successful cloud actions run sequentially without a fixed inter-camera wait. No repeated setup in normal viewing.
- **Registry:** stable per-camera identity, independent HD/SD aliases, derived RAM-only q3/qauto aliases for standard MISS where appropriate. Up to eight prepared sessions; local literal RFC1918 IPv4, exact identity matching and no arbitrary hostname/port/path/fragment. Legacy/special protocols are not forced into numeric profiles.
- **Playback:** SD preferred on Home, fullscreen chooses q3/HD/auto/SD by actual decoded resolution; MSE preferred, WebRTC fallback for failures, hints persisted for verified SD and full 2K only. Bounded watchdog and retries; no indefinite forced high-quality loop. Separate receive-only WebRTC audio on demand if MSE has no usable audio. Audio is muted by default; PTZ uses the active producer's private control route.
- **PTZ:** read-only capability check against active producer; translucent D-pad visible in fullscreen, disabled if unavailable. Standard MISS opcode 0x112, discrete directions 1–4, one command in flight, minimum interval 650 ms, no hold-to-move or cloud fallback. A successful command write is not a hardware acknowledgement. [Upstream reference](https://github.com/AlexxIT/go2rtc/pull/2531).
- **Lifecycle:** visible Activity starts non-exported connectedDevice foreground service, notification Stop, task removal/finish stop it. Non-sticky bounded crash recovery with jitter (1/2/4/8 s, five consecutive failures, stable reset). Activity reattaches on engine restart. Pause/suspend on Settings/Cameras/background; only selected video decoded in fullscreen. A best-effort warm lease attaches a discard sender to an already active producer, no new dial, max 20 s/eight leases, no renewal; release on background and hard expiry. No encoded rolling GOP cache yet. Quality changes may require fresh camera connection.
- **Native experiment:** fullscreen Native test uses Media3 1.6.1, progressive fMP4 over HTTP/1.0 on a private Unix socket, SurfaceView, one simultaneous test, muted video-only, 12 s first-frame timeout and 85 s UI limit; returns to normal playback on close/error. Hardware decoder flag recorded where API permits. Native audio/PTZ/zoom/dual dashboard not yet integrated; preserve the functioning MSE/WebRTC player.

### Target architecture (not yet implemented end to end)

~~~mermaid
flowchart TD
    UI["Compose Material 3 home / fullscreen / settings"] --> VM["ViewModels / independent camera state"]
    VM --> SM["Session manager / warm-cool policy"]
    SM <--> E["Supervised go2rtc LAN producer / private control"]
    E -->|"Private encoded transport"| D["Media3 or direct MediaCodec"]
    D --> S["Native video surface / audio / PiP"]
    E --> G["Bounded GOP buffer / stale poster / optional capture"]
    V["Keystore-encrypted config"] <--> SM
~~~

Benchmark Media3 and direct MediaCodec with access-unit framing, timestamps, codec parameter sets, keyframes, backpressure, audio and lifecycle. Choose measured fastest reliable path rather than assume native reduces camera keyframe wait. RTSP/LibVLC may be evaluated, not exposed as extra public listeners. Native parity and negative IPC tests must pass before removing WebView and TCP. Do not sacrifice working 2K, audible audio, PTZ, zoom or signed updates for architectural purity.

## 4. Security and privacy

See [SECURITY.md](../SECURITY.md) for detailed trust boundaries and reporting. Treat a public repo, APK and shared diagnostic logs as publicly readable.

| Boundary | Current implementation |
| --- | --- |
| Credentials | AES-256-GCM, random nonce, atomic vault writes, non-exportable Android Keystore key. Hardware backing not verified. Backup disabled; no plaintext YAML on normal startup. Legacy config encrypted before unlink (not forensic erasure). |
| Engine configuration | Dedicated app-private filesystem Unix socket (0600); encrypted vault decrypted on device, Go config in RAM, persistence ACK before commit. Failure closes child/restores last committed snapshot. Corrupt/missing key fails closed. |
| Session reuse | Exact local identity, encrypted persisted resolved credentials. Alpha18 retains standard CS2/TUTK MISS keys for up to seven days from original issuance (legacy/unknown protocols retain one hour); no age reset on reuse. Stale validation once per engine generation across aliases, normal reconnects after acceptance, explicit rate-limited local retry after ambiguous failure. Only typed explicit rejection invalidates credentials; network/decoder failures retain keys and do not authorize cloud renewal. Older-key unknown auth replies may authorize one bounded automatic recovery without deleting the key. Foreground opt-in renewal once per camera per foreground activation on validated Wi-Fi; no silent background cloud refresh. |
| Cloud protection | Serialized login/discovery/prepare, no success cooldown, durable 12-action/10-minute burst budget, 15 min ordinary failure/interruption, 24 h security/rate-limit response, 5 min verification challenge. Honor Retry-After and 409/429/423. Never retry automatically after security response or cloud-dial during playback. |
| Control API | Private Unix socket, bounded requests, method/path allowlists, origin/main-frame WebKit bridge. PTZ/native/warm endpoints denied on TCP. WebView debugging and DOM storage disabled. |
| Media | Transitional randomized loopback listener, registered aliases only, origin check plus independent random 256-bit per-engine media ticket checked in constant time and stripped before upstream dispatch. No LAN/public HTTP or RTSP listener, no public STUN. Ticket is defense in depth, not OS-level media isolation. Native test uses private Unix IPC. |
| Diagnostics | Fixed allowlists, bounded 250 entries, anonymous session ordinals, no account/device IDs, names, addresses, raw SDP, URLs, keys or raw Go logs. Opt-in advanced logs, no automatic upload. |
| Updates | HTTPS allowlisted redirects, bounded download, SHA-256, package/version, pinned signer and installed signer checks; Android installer confirmation. |

No router port-forwarding or public exposure. Remote relay, cloud recording/playback, analytics and public STUN are out of scope. Rooted/compromised devices, malicious same-process code and camera firmware risks remain outside current guarantees.

### Repository / dependency review

Current tracked tree review found no visible committed keystore/private key/plaintext camera config files; **not a full history secret scan or penetration test**. GitHub Actions pinned to commit SHAs, checkout credentials not persisted, build step has no signing secret; signing step still shares the job (future separate trusted signing job). Monthly grouped Dependabot configuration added; account/repository security settings not verified.

Alpha15 CI dependency audit: OSV scan completed with **one Maven advisory match**; both Go binary scans returned exit code 3 (findings reported). Actual advisory IDs and reachability require triage. Alpha16 audit again matched one Maven advisory: com.google.guava:guava 33.3.1-android, GHSA-xxph-c9ww-hj94. Both Go binary scans again returned 3, with multiple findings (see CI logs and full Security-Audit artifact). These are scanner matches, not established exploitable paths. Audit report-only; no claim of vulnerability-free software. Inspect Security-Audit artifact (14-day retention). Go stripped binary reachability may be incomplete; build/plugin dependencies and history scan separate. Review and fix applicable vulnerabilities, then establish a release gate.

Maintainer checklist: enable account 2FA/passkey, secret scanning/push protection and Dependabot alerts where available, protect trusted branches against unauthorized writes/force-push/deletion, review workflow changes, retain offline signing backup, scan history, test cross-app access, bound signaling/WS inputs and finish native media isolation. Never rotate the APK signing key casually; it determines update continuity.

## 5. Installation, update and release workflow

1. Install the latest **signed** testing APK directly from [GitHub Releases](https://github.com/shbhmprdhi/MiCAMGo2rtc/releases). Subsequent versions use Settings → Check for updates or the automatic check after dashboard readiness (at most daily, internet required). View release notes/size, tap Update, grant Install unknown apps permission once, confirm Android installation.
2. Do not uninstall or clear data for routine updates. App data, vault key and registration remain on a compatible signed upgrade. Offline camera viewing works without GitHub. Debug builds disable updater.
3. Fallback: signed successful Actions artifact HomeCam-Android-Update (ZIP); extract APK. PR/debug APKs are not installable updates. If update fails, verify package ID, version code and certificate first.

The app was renamed from HomeCam to MiCamGo2RTC; compatibility identifiers intentionally remain:

- Package: `com.homecam.local`; version name/code and engine pin: [gradle.properties](../gradle.properties); dependency catalog: [gradle/libs.versions.toml](../gradle/libs.versions.toml).
- Signing certificate SHA-256: `2338c560e1520bea50f2d4d4ec20f03bd35f4ec1c409f1957a7e319014d4ffe2` (public fingerprint, not private key).
- Existing repo secret `HOMECAM_SIGNING_KEY` contains signing material. Preserve it, the offline backup, Keystore aliases and app data. Never commit secret contents, passwords or APK private key. Ephemeral debug builds had different signing certificates and required a one-time reinstall; signed upgrade continuity restored in Alpha04 (CI verified code 7 → 14).
- Release tag `homecam-build-<versionCode>`, direct asset `MiCamGo2RTC-v<version>.apk`, update.json, SHA256SUMS.txt and SIGNING-CERTIFICATE.txt. Existing tags/assets must not be overwritten; increment version code for every changed installable release, update release-notes.txt. One Testing channel until mature.

CI on trusted push/manual runs on main only builds and tests, signs with existing key (fail closed on missing/wrong key), verifies fingerprint and in-place upgrade, then publishes prerelease. PR/debug tests receive no signing secret and publish no APK. Only publishing job has contents-write. Superseded runs cancel; temporary artifacts expire after 14 days; no periodic idle jobs. Standard runners for public repos are free under [GitHub terms and billing rules](https://docs.github.com/en/actions/concepts/billing-and-usage); no guarantee of unlimited abuse-free usage. [Release limits](https://docs.github.com/en/repositories/releasing-projects-on-github/about-releases).

## 6. Source, build and validation

~~~text
app/                  Kotlin Android UI, service, IPC, vault, updater, native test
engine/               Go overlays: registry, local sessions, cloud guard, PTZ, warm/native IPC, replay
web/                  Bundled dashboard and playback/zoom/latency policies
patches/go2rtc/        Versioned, checked upstream patches
scripts/              Signing, emulator tests, patching and dependency audit
tests/                Java, Go and JavaScript regression tests
gradle/               Wrapper and dependency catalog
.github/              Single build workflow and grouped Dependabot configuration
README.md             Canonical context and handoff
SECURITY.md           Security boundaries and reporting
release-notes.txt     Current version's user-facing changes
~~~

JDK 17, Gradle wrapper 8.11.1, Android SDK/build-tools 35, compatible NDK (CI fallback 28.2.13676358), Go version from upstream go.mod. go2rtc pin: `7c05066c90ab6ad1fccb506d5f0408aa31ebe60f`. CI fetches pinned source, applies versioned patches with git apply --check, copies overlays/assets, builds both ABIs with CGO/PIE and 16 KiB page alignment, assembles APK using Gradle. Gradle-only build without engine/assets is incomplete. See [workflow](../.github/workflows/android.yml), [patch notes](../patches/go2rtc/README.md) and [Android port reference](https://github.com/artt652/go2rtc-android). Do not bypass failed patches or reintroduce ad hoc upstream string rewriting.

CI covers JS policy/syntax, legacy migration and diagnostics allowlists, Go RAM config/registration/offline/cloud guard/media-route denial/PTZ/warm/replay request tests, both ABI builds, Android API 35 emulator fresh startup, child restart/reattach, vault/debug instrumentation, signer and in-place upgrade. Signed regression now uses the retained signed [Alpha07 release, code 17](https://github.com/shbhmprdhi/MiCAMGo2rtc/releases/tag/homecam-build-17), instead of the expiring code 7 Actions artifact. The earlier code 7 → 14 test remains historical evidence; the new baseline does not rerun that exact upgrade. Keep this signed baseline release and its APK; never delete it during release housekeeping. Emulator success is not physical-camera proof.

### Physical test procedure

- Update without uninstall; confirm account and cameras survive, open both feeds on same LAN, test WAN off with LAN intact. Test expired session, interrupted onboarding, incorrect region, one camera offline, network/IP changes, force stop/restart, screen off/Doze, rotation, long duration and thermal/battery behavior. Do not intentionally trigger repeated cloud auth.
- Settings → Advanced video logging, return Home, watch both SD feeds, fullscreen each, test audio/mute, all PTZ directions, zoom/Fit/Fill/Back, return home before and after 20 s. Compare same-source native test against normal MSE, record enough samples for median/p95 and visible frame drops.
- Alpha16: compare Engine replay hit/miss and first keyframe/first rendered times; verify no corrupt frames, audio regression, stalls or extra cloud calls. Check API POST homecam/warm status; confirm whether producer ID is retained or a fresh connection occurs. Do not assume warm means instant.
- Copy sanitized logs via Diagnostics; include app version, device/OS, scenario, timings and subjective audio/video result. Never share raw configs, stream URLs, keys, addresses or account IDs. First-frame and engine milestone clocks are separate; buffer duration is not glass-to-glass latency.
- For security: verify vault migration/failure handling, negative TCP control/media requests, invalid ticket, update signature and downgrade rejection, app-private sockets, no sensitive logs. Actual cross-app penetration testing remains pending.

## 7. Roadmap and priorities

The original roadmap covered platform/security foundations (Phase 1), measured playback and warming (Phase 2), native UX and features (Phase 3), and lifecycle/battery/release hardening (Phase 4). The current incremental backlog:

| Priority | Work | State |
| --- | --- | --- |
| P0 | One-time login, automatic cameras, independent SD/2K, audio, PTZ, fullscreen, signed updates | Physically demonstrated core; edge cases still need tests |
| P0 | Validate Alpha16 replay and compare startup | Verified on reference phone, longer benchmark pending |
| P0 security | Triage actual OSV/Go findings, fix reachable issues, history/secret checks | Pending remediation |
| P1 | Persist successful profiles, warm connections, packet/keyframe timings, native benchmark, dependency audit | Implementations landed Alpha15; native hardware verified; warm gain, audit remediation and full benchmark pending |
| P1 | Reduce keyframe wait: preserve initial GOP, if needed bounded rolling encoded GOP + clearly marked stale poster; no indefinite stream | Alpha16 initial replay only; rolling buffer pending |
| P1 | Native Media3/MediaCodec parity: video/audio/PTZ/zoom, dual SD, adaptive 2K, private transport | Benchmark works; production integration pending |
| P1 | Measure TTFF, glass-to-glass, battery, Wi-Fi/Doze, memory/thermal, recovery; automated Macrobenchmark | Pending |
| P1 | Optional trusted-Wi-Fi Instant View, limited warm period, stop control | Pending; default remains sleep |
| P2 | Visual overhaul: two destinations, Home and Settings, adaptive icon, matching splash, system light/dark, responsive cards and fullscreen | Alpha17 CI passed; device validation pending |
| P2 | Compose Material 3, dynamic/AMOLED, accessibility, haptics, PiP/background audio/keep-awake | Full native UI pending |
| P2 | Snapshot/gallery/clips, up to 30 s replay if headroom, shortcuts/widget/tile, supported talk, encrypted import/export | Pending; no fake UI for unavailable features |
| Release | Consolidate all development history into main, restrict signing/publishing to main; preserve rollback releases | Main consolidation; branch removal tracked separately |

Prioritize security findings and Alpha16 performance evidence before large rewrites. Do not change camera firmware or issue undocumented keyframe commands. If probe replay misses frequently, investigate bounded rolling GOP/warm producer retention rather than assuming native decoding solves startup. Optimize connection pre-warming during UI startup only when safe; never initiate cloud requests just for speed.

## 8. Development handoff

Single repository: [MiCAMGo2rtc](https://github.com/shbhmprdhi/MiCAMGo2rtc), public. **main is the canonical development and signed-release branch.** The previous foundation and v2 branches are fully contained in main by ancestry; [PR #1](https://github.com/shbhmprdhi/MiCAMGo2rtc/pull/1) and [PR #2](https://github.com/shbhmprdhi/MiCAMGo2rtc/pull/2) are historical work. Retire redundant branch refs only after verifying ancestry. Preserve all original commits, secrets, tags, signed baseline release (Alpha07) and rollback releases (Alpha13 for full core, Alpha15 for native benchmark, Alpha16 for keyframe replay). Do not delete/recreate repository, force-push, or rewrite history. Use short-lived topic branches/PRs when needed; only main may sign and publish.

For a new coding chat:

> Continue MiCamGo2RTC development in https://github.com/shbhmprdhi/MiCAMGo2rtc. Read README.md and SECURITY.md on main, verify the current main head and latest signed CI/release before changing anything. Fix red CI first; then triage dependency advisories and validate Alpha16 keyframe retention. Use the reference phone/cameras and actual logs as evidence. Keep SD home, 2K fullscreen subtype 3, audible audio, PTZ, zoom, automatic login/session restoration, private IPC, durable Xiaomi cooldowns, package/signing identity and in-app updates. Native hardware playback is verified only in the video-only test; retain normal player until feature parity and physical tests pass. Implement small tested increments, bump version/code and release notes for APK changes, preserve all secrets and history. Report CI results, real measurements, risks and unfinished work. Never invent camera results or claim an incomplete security scan is clean.

Keep this README as the canonical product requirements, architecture and measured evidence document. For agent onboarding and collaboration use [AGENTS.md](../AGENTS.md), the [playbook](../docs/agent/PLAYBOOK.md), and live GitHub issues/PRs. Update current facts in place instead of appending a new chapter for every alpha; use Git history and release notes for detailed change history. Documentation-only changes need not rebuild an identical APK.

### Alpha17 design direction

Two primary screens only: Home (video-first cards, tap to maximum-quality fullscreen, settings shortcut) and Settings (registered cameras and sync, Xiaomi account/region/renewal, playback summary, diagnostics and updates). Fullscreen is an immersive viewing mode, not a third navigation destination. Back from Settings returns Home; Back from fullscreen returns the dashboard. New viewfinder/lens identity, adaptive launcher icon and API 33 themed monochrome variant, platform splash on Android 12+, matching native startup/recovery shell and system light/dark theme. No intentional delay, external assets, new dependencies, or change to go2rtc/MSE/Media3/PTZ/audio/security algorithms. Camera list no longer has a dedicated screen. Settings playback rows describe existing policy, not editable choices. Compose remains a future migration after native feature parity; current overhaul uses the proven WebView for video/dashboard plus Android theme resources. CI passed; device visual/gesture validation pending.

### Alpha18 — demand-driven session reuse (historical policy; superseded by Fast connection policy below)

The prior one-hour limit was local policy, not a verified Xiaomi credential expiration. Standard MISS CS2/TUTK (excluding special Dafang/Xiaofang) now retain encrypted keys for seven days from issuance; other protocols stay at one hour. Legacy records infer issuance from old expiry minus one hour, never from current time. Startup prunes malformed/over-retention records, not merely one-hour-old records. An already-pruned credential cannot be recovered. One stale validation per engine generation across aliases; successful validation permits ordinary reconnects, independent last-success timestamp (persist at most hourly) never resets issuance. Explicit typed negative auth result in an auth response invalidates the exact generation and removes the saved secret; unknown responses/timeouts never cause automatic cloud renewal. Unknown failure after stale attempt is conservatively shown as unreachable, explicit local Retry after 20 s or new engine generation; user can explicitly choose Refresh credentials if needed. No extra probe, background streaming or cloud request to measure validity. Diagnostics log only age buckets/result; no IDs/keys. Fixed native toasts for rejected/unreachable/refreshing/credentials refreshed/protection pause. Guard remaining time is read through private prepare GET; per-camera countdown, queued explicit priority, bounded once-per-camera auto renewal on consent and validated Wi-Fi, abort on failure. Normal 20 s, 15 min failure and 24 h security cooldowns unchanged. Auth response formats vary; only recognized explicit negatives trigger automatic renewal, unknown firmware replies require manual recovery. Seven days is experimental retention, not evidence of server validity. Alpha18 signed CI and publication passed (see dated evidence index); physical credential lifetime measurement pending.

### Alpha19 — persistent session evidence

Alpha18 physical observation (29 Nov 2026): one under-hour key connected in 474 ms; one 1–6 h key failed with generic unreachable, then renewal recovered with 597 ms first frame. This does not prove credential expiry; no confirmed auth rejection was logged. Nine SD samples showed zero dropped frames, 16–17 rendered FPS and 597–651 ms buffered. Alpha19 adds fixed failure stage (key material, transport, auth write/read/unknown/rejected, media start/probe) and coarse error kind, age in minutes, anonymous attempt counter and cache-set ordinal (can shift with cache membership; not a permanent camera ID or UI ordinal). Session history (1,000 events) and recent diagnostics (250 events) stored in app-private no-backup files using bounded atomic snapshots on a coalesced background writer. UTC timestamp and app version per entry. Session events retained even if advanced logging is off; no raw replies/credentials, upload or new cloud probes. Settings → Diagnostics → Session history or Recent playback logs, independently copy/clear. Writes are asynchronous: a sudden process kill can lose the most recent queued events; normal restart/close retains completed writes. Old Alpha18 in-memory logs cannot be recovered retroactively. Seven-day experiment and existing guard unchanged; CI/physical validation pending.

Alpha19 also includes an independent default-off **Camera protocol diagnostics** toggle under Settings. During ordinary playback it samples the running registered producer via private control IPC and records only anonymous camera ordinal, negotiated protocol, address scope and validated model. Inactive or unavailable data is not inferred; no extra camera connection, RDT command, archive or cloud request. Physical protocol/SD-card compatibility testing remains pending.

### Alpha20 — protocol diagnostic route correction

Alpha19 device logs showed seven unavailable protocol samples even though both streams worked; the generated engine API allowlist lacked the protocol route. Alpha20 adds it only to the existing private control path, with startup validation (Unix malformed request 400 and TCP denial 404), explicit sanitized result status and up to two short retries for a busy snapshot. No new camera traffic or archive functionality. Actual model/transport evidence pending physical testing.

### Alpha26 — separate recording and storage experiments

## Branch policy — 30 November 2026

`main` is the live-streaming app and sole official signing/update channel. Keep advanced video/playback, transport/protocol and credential/session diagnostics, including opt-in logging and bounded app-private history. Only RDT/SD-card recording access, recording storage/archive, sample export and **their own diagnostics** are paused on [`experimental/rdt-storage-diagnostics`](https://github.com/shbhmprdhi/MiCAMGo2rtc/tree/experimental/rdt-storage-diagnostics). Do not merge or resume those features without explicit maintainer authorization. Preserve the package/signer, streaming behavior, credential guards and immutable release history. Experimental builds are not published through the official channel.

The streaming implementation is restored to the exact pre-RDT Alpha20 source (build 30), which includes all Alpha18 playback functionality and Alpha19–20 streaming/session diagnostic improvements. Alpha24 RDT hardware observations and Alpha25 export prototype remain on the experimental branch. No changes to existing user files, credentials or log history. The branch name is historical; ordinary live diagnostics belong on main. Physical retest pending.

### Fast connection policy (pending integration)
Maintainer requested no artificial inter-camera waits or per-camera cloud refresh button. Successful guarded operations proceed immediately, sequentially; a durable 12-action/10-minute local budget and existing failure/security cooldowns remain, without an automatic retry timer. These are precautionary policies, not Xiaomi limits. Keep encrypted usable cached credentials: sanitized observations on 29 November showed acceptance at 62–90 minutes and failures at other ages. Unknown auth replies block repeated use; for material at least five minutes old, one consented foreground recovery per camera is permitted, without classifying the reply as explicit rejection or deleting the retained key. Fresh-key unknown replies, transport and decoder failures do not authorize cloud recovery. Transport failures stop repeated dials immediately, including with fresh credentials; ordinary local Retry remains available independently per camera with a one-second anti-tap interval (no cloud request). Physical verification pending.

### Startup and dial coordination (pending integration)
The dashboard starts with one private, origin-checked bootstrap response (camera registry, per-engine media capability, non-secret preferences, bounded advisory playback hints). No normal 500 ms Activity readiness polling or per-camera hint requests. Bootstrap is retried at most three times on local failure; Android receives explicit dashboard readiness and records app-to-first-frame time, engine launch and readiness durations. Automatic update check runs after first frame or a bounded 15-second dashboard fallback. Existing engine security/route probes are retained. One in-flight local dial per exact camera identity is admitted across aliases, without blocking other identities; the player checks local status for a bounded busy interval, and generation tokens invalidate obsolete async results after stop/navigation. Existing established producer sharing stays upstream. Playback watchdog/statistics tick only while the dashboard is visible and populated, not while backgrounded, in Settings, or during the native benchmark. No UI redesign, new camera commands, cloud traffic or native player replacement. Parallel WebView/engine boot, private native parity, seamless quality handoff and rolling GOP replay remain separately measured future steps.

### Quality handoff and warm cleanup
A fresh active decoder is retained across Home/fullscreen only if the requested registered alias and transport match exactly. Real decoded target resolution locks immediately rather than waiting for the next quality tick; lower fullscreen candidates still stabilize briefly before fallback. Profile changes close the old player and start the next without the former fixed 750 ms wait. Existing no-op producer holds remain best effort, with at most 250 ms before a hidden decoder is suspended; Settings/background release all holds, including late acknowledgements. No new cloud requests, permanent frame cache, overlapping SD/2K camera profiles or disk recording. Warm-lease benefit and physical switching latency still require device measurement. Simultaneous profile capacity and rolling encoded GOP replay are separate experiments.

### On-device performance benchmark and compact report
Settings → Performance & diagnostics → Run camera performance benchmark. Explicit local test on up to two prepared cameras, one at a time: SD alone, high profile alone, then SD first followed by high profile concurrently. No cloud renewal, fallback profile retry, audio or motor calls during test. First frame deadline six seconds, four-second sample, foreground only; overlap runs only after both single-profile baselines pass; Stop or leave Settings/background to cancel. Actual decoded dimensions, first-frame time, sample duration, rendered frames, FPS and dropped counts recorded; missing counters use -1. Overlap is a short capacity test, not permission to enable overlap in normal viewing. Memory samples are snapshots of Android host PSS and allocated Go heap objects (KiB), not total app/WebView/engine RSS or peak GPU memory. Latest benchmark and condensed current-version session outcomes + recent deduplicated events accessible through one Copy report; prior bounded private history files remain until explicit Clear. Detailed logging toggle enables existing protocol/video logging. No rolling GOP cache or automatic upload. Physical results pending.

### Automatic approved updates
Maintainer-approved app candidates use the exact-head `/release <SHA>` PR comment and successful Android CI to trigger promotion to main, followed by the existing signed release pipeline. PR artifacts remain unsigned and experimental/dependency/tooling changes are not automatically promoted. See AGENTS.md for the release contract.


### Slow initialization and local transport recovery
The visible player distinguishes a 30-second first-frame budget from the existing 12-second established-stream stall watchdog. A failed player checks the private local session state and allows an in-flight dial to settle within a 25-second polling budget; unavailable/busy status does not authorize blind redial. A typed transport failure can schedule at most three foreground local recovery attempts, with 5/15/30-second delays and engine-side admission/backoff checked under the cache lock. The automatic budget is in-memory per retained session and engine generation, reset by an admitted explicit Retry or replacement credentials; the frontend can exhaust its budget earlier after cancellation. No automatic retry authorization for auth failures, expired keys or unclassified media failures; no new cloud path. Cancel timers and ignore stale results on navigation/background. Healthy independent playback remains unchanged. Sequential profiles remain default. Physical startup and reboot recovery verification pending; the prior power outage is plausible context, not a confirmed root cause. Engine session C ordinals and UI playback C ordinals are still separate until diagnostic correlation is implemented.


### Correlated camera diagnostics
Camera cards and engine session logs share process-local anonymous ordinals, allocated once per camera identity within an engine generation. Address/profile changes and cache pruning do not change the ordinal; C0 means unavailable. The compact report gives the latest engine start, dashboard order, most recent attempts in that generation and last UTC timestamp for deduplicated recent events. Retained version-wide outcome totals and latest benchmark remain separate from the current engine run. Labels are not persistent identities across engine restarts. No camera names, raw identifiers or network addresses are included. No new camera dials or changed playback behavior.

### Targeted credential restoration
When a registered camera reports missing, expired, rejected or recoverable unknown authentication state, the unavailable card offers an explicit Restore via Xiaomi action. The existing guarded prepare endpoint rechecks session status before any credential request; no discovery or automatic cellular renewal is added. Healthy keys, transport/media errors, and busy or unknown status are not eligible for this action. Explicit Sync uses its own bounded pass; automatic foreground attempt accounting remains intact. Alpha29 Dec 7 logs showed both 181-minute cached sessions fail with unrecognized authentication responses and fresh sessions accepted, not a proven expiry period. Physical Alpha32 validation remains pending.

### Process memory and producer lifecycle diagnostics
The explicit foreground benchmark reports Android host PSS, engine own-process PSS/RSS (bounded proc read, `-1` unavailable), and allocated Go heap separately; WebView renderer memory is not measured. Sanitized WebView console errors include only fixed reason, known bundled asset and bounded line number. The private existing protocol endpoint supports a read-only registered-alias lifecycle snapshot (`view=state`): idle, busy, retained or unknown. Benchmarks check local producer state before testing and after closing consumers, stop additional dials when cleanup cannot be observed within a bounded interval, and never interpret idle as camera acknowledgement or proof of successful physical transport close. Normal playback and seamless overlap behavior are unchanged. Physical validation pending.

### Benchmark completion and media termination
A finished foreground benchmark emits one short Android notification-stream tone when the app is visible and focused, respecting silent/vibrate and notification volume; cancelled/unavailable runs do not chime. The sound indicates completion, not necessarily all tests passing. VideoRTC's media-error callback reports a fixed numeric-code category and active/disposed state only; raw browser error objects are not logged. Existing MISS Stop call order and return semantics remain unchanged, but anonymous engine producer IDs correlate media-stop write and local connection-close results with reader exit timing. A successful write, local close and idle snapshot still do not establish camera-side acknowledgement. No new overlapping playback is enabled.

### Native video lifecycle experiment
The opt-in native video test uses one private Unix media open per explicit request across Media3 DataSource instances; load retries are disabled, and closing the test cancels the socket before releasing the player. The WebView rechecks the foreground, selected camera and player generation after bounded warm preparation; the native host also rejects stale or nonforeground launches. A sanitized native summary reports elapsed time, time since first rendered frame, rendered output and dropped decoder buffers (`-1` unavailable); these are decoder counters, not measured display cadence or glass-to-glass latency. Native video remains muted, limited to the explicit experiment, with the normal WebView player preserved. Audio/PTZ/zoom/dual-stream parity and physical cancellation verification remain pending.

### Authentication I/O recovery
Alpha36's physical report (7 December 2026) recorded a C2 authentication-read network error at credential age 207 minutes, distinct from explicit rejection. Typed authentication read/write network, timeout or EOF failures now use the same local blocked state and bounded foreground recovery schedule as transport failures (5/15/30 seconds, at most three automatic admissions). No credential invalidation or cloud recovery eligibility is introduced for these errors. Other authentication errors and media failures retain their existing policy. Explicit benchmarks do not automatically redial. Physical validation pending.

### Native controls and durable test evidence
The opt-in native test now provides aspect-correct fit/fill plus explicit one-step PTZ buttons. It checks the existing active registered producer through the private motor status endpoint after first frame; a single worker and the existing engine cooldown prevent queued/repeated commands. No new producer or cloud request is initiated by motor control. Closing prevents further admission, but an already issued command may finish. The existing bounded diagnostic history retains the latest four completed native test summaries for the current app version, including anonymous camera label (as supplied by the trusted dashboard; labels are engine-run scoped), profile, outcome, decoder hardware status, resolution, first-frame time, elapsed duration and decoder counters. These may predate the current run; no total memory, actual display FPS or remote closure claim. Native audio and zoom/pan parity remain pending. Normal player unchanged.

Native test digital zoom: pinch 1–5× around the gesture focal point, drag within the visible image bounds, double tap to toggle 2×/reset, or use the 1× button; changing fit/fill resets zoom. This is a display transform on the existing SurfaceView, not optical zoom or a camera quality change. Normal WebView gestures remain unchanged. Run the pure geometry test with `javac -d /tmp/homecam-zoom app/src/main/java/com/homecam/local/NativeZoom.java tests/NativeZoomTest.java && java -cp /tmp/homecam-zoom com.homecam.local.NativeZoomTest`. Physical gesture and clipping validation is still required.

### Native startup investigation
Alpha40 physical native tests on the two cameras confirmed hardware 2304×1296 decode with 0 reported dropped decoder buffers, but startup ranged 1419–2710 ms versus standalone MSE 439–534 ms in a separate benchmark. These are not controlled equivalent tests. Alpha41 trials a 100 ms initial native buffer (previously 250 ms, unchanged 1000/3000/500 ms min/max/rebuffer). Retained summaries add elapsed-to-HTTP-header, first payload read (possibly MP4 init), decoder callback and close-time host PSS before player release. Missing values are -1; not total memory or glass-to-glass latency. The MSE updateend callback checks that its buffer still belongs to an open MediaSource and the player is not disposed before touching buffered ranges. Normal playback policy is otherwise unchanged.

### Full performance benchmark and player switch
One explicit foreground run selects up to two prepared registered cameras. Each camera runs WebView SD, standalone 2K and overlapping SD/2K; after verified local cleanup it runs one cold native q3 video-only sample for four seconds after first rendered frame, with a 12s first-frame watchdog and 18s native total limit. If WebView standalone fails, later phases for that camera are skipped. Native decoder counter deltas and startup milestones are included in the same bounded benchmark report; counters are not display FPS. A missing or failed local cleanup stops further admissions; no automatic retries, PTZ movement, cloud renewal or background playback. Manual fullscreen Native/WebView controls replace the native surface layer within the existing Activity and retain the selected camera; sequential switching, not seamless, and the native experiment remains muted and time-limited. Manual audio, physical PTZ and gestures remain separate checks. Future performance-relevant changes should extend this explicit bounded benchmark only when a meaningful measurable regression signal exists, preserving cancellation, local-only scope and concise reports.

### Native handoff, audio and sustained comparison
Alpha42 physical evidence: cold native 423/567ms, WebView standalone 647/637ms, retained manual native 1699–3587ms with first payload 7–42ms. A keyframe wait is plausible, not proven. Alpha43 trials local-idle-gated cold manual switching with no warm hold; this adds a short cleanup gate and manual audio negotiation, so total switch latency still needs measurement. Manual native requests an optional receive-only audio track within the same registered MP4 consumer (AAC/Opus or existing G.711-to-FLAC mux path), starts muted, and offers explicit Unmute when Media3 selects audio. Actual codec compatibility, sound, synchronization, focus and errors remain physical tests; automated native remains video only. The full benchmark optionally extends matched standalone 2K samples to 20s, while SD and overlap stay 4s. Report adds host CPU-time deltas (not renderer or engine CPU) and Android device thermal status (0 none through 6 shutdown; -1 unavailable). These are not power draw or sustained thermal equilibrium. Existing single native slot and normal WebView player remain; seamless profile switching and dual-native dashboard require separate admission/lifecycle validation.

### Foreground benchmark lease and handoff evidence
Alpha43 extended run cancelled during C2 around 61 seconds after start; screen timeout is plausible, not proven. Alpha44 holds the WebView screen-on property only for an explicit foreground benchmark, restoring its prior value on terminal event, pause or bridge closure, with a four-minute watchdog. Cancellation reports a fixed reason where observable. Successful MSE overlap samples now exercise releasing SD while 2K remains, then one bounded reverse SD admission while 2K remains; candidate first-frame budget 3s and exact 640×360 / 2304×1296 fresh decoded frame callbacks, old alias idle observation, and surviving frame progress. No runtime switch enabled, no proof of visually gapless transition or remote acknowledgement. The forward timing comes from the existing overlap dial, not a separate user tap. A failed cleanup stops further tests. Native remains the existing experimental single-slot player; full benchmark stays local and user-initiated.

### Experimental runtime quality handoff
Alpha44 physical 7 Dec: both cameras passed eight MSE samples and four benchmark handoffs (SD→q3 1455/1474ms, reverse 403/496ms; 18 local idle observations 4–115ms). Extended run completed; C1 later native transport failed before headers, C2 native passed. Alpha45 candidate adds a session-only default-off Settings toggle for exact registered SD/q3 MSE runtime handoff. One global extra-player lease, fresh source/target frames, private local-idle preflight and post-close observation, three-second candidate budget, 30-second success cooldown, disable further overlap on failure/cancellation or unknown cleanup. Sequential path remains default; unknown cleanup retains existing video rather than blind redial. No extra cloud path, native concurrency or claim of visually gapless/thermal-safe switching. Physical runtime tests pending.

Alpha45 physical 7 Dec: 10/10 benchmark playback, 4/4 benchmark handoffs, 18/18 local idle observations, C2 reverse runtime pass, cached sessions accepted at 410min. Maintainer subsequently observed C2 fullscreen smooth switch refused and both previews reconnect on return (C1/C2 SD 1266/1062ms). Alpha46 candidate uses independent camera/direction 10s successful and 30s confirmed-clean failure cooldowns, one global overlap lease until local cleanup; unknown cleanup disables overlap. Existing opt-in retains selected actual SD player for up to 5s from fullscreen entry, other camera SD for up to 10s, only fresh exact MSE SD and at most two cameras. Reuse fresh SD, otherwise bounded cleanup and normal sequential fallback; no new hidden dial, no timer extension during fullscreen, immediate lifecycle teardown. Physical retention and camera load not yet established. WebView-first personal-use release; native migration remains optional, not release-critical.

Alpha46 maintainer physical confirmation 7 Dec: quick fullscreen returns gapless with no Connecting dialog and visually seamless 2K adoption on both cameras. Alpha47 candidate dedicated WebView optimization preserves this path: lazy bounded MSE pending queue, ordered data and explicit failure rather than silent append loss, batched five-second history trimming, rate deadband with existing 650ms/1s targets, late-message/disposal guards, lower diagnostic polling overhead. New standalone 2K buffer observations are buffered-ahead time, not end-to-end latency; no claim of actual WebView hardware decoding or measured savings yet. Native remains optional. Verify quick reuse, expiry, audio/PTZ and long-run playback before UI polish.


### Parallel cold-start preparation

The Activity prepares a detached, blank WebView on the UI thread after the native loading shell first draws, overlapping the engine worker startup when readiness has not already arrived. The existing per-engine origin/bridge and URL are attached only on verified readiness; stopped Activity or failed/stopped engine paths discard the unused view, and synchronous creation remains the fallback. Vault and readiness listener polls start at 20 ms for the first second and back off to 100 ms with elapsed-time budgets (10 s vault connect, 15 s readiness; in-flight calls retain their own timeouts). Release startup continues to verify private API and camera registry plus every existing TCP control denial, with explicit denial of API root, prepare and unauthenticated WebSocket. Static asset and deliberately invalid private registration probes remain in debug startup, exercised by existing CI smoke tests. No playback, cloud, signing or updater changes. Actual Activity-to-frame benefit requires reference-device comparison; no new measured startup claim.

### Persistent startup measurements

Alpha50 physical report (7 Dec 2026, 18:29 UTC, reference Android API 36): Activity-to-first-frame 1278 ms, C2/C1 player first frames 563/616 ms (both SD; second frame about 1325 ms from Activity construction), local session 302/362 ms, keyframe replay hit both, cached credentials 677 min accepted. One sample only; no matched Alpha49 baseline or attributable speedup claim. Earlier Alpha50 report had 55 accepted sessions and both runtime handoffs passed (one peer retention stale), native C1 2304x1296 hardware sample 734 ms first frame, 44 rendered/0 dropped.

Alpha51 candidate: performance report starts with latest Activity startup, separately retained from rolling events, plus up to ten fresh-engine Activity starts (current-version summaries; latest may predate current run/version). Native elapsed monotonic durations include vault read/decrypt (file + Keystore, unavailable for a new empty vault), full vault preparation, spawn, vault socket ACK, launch total, readiness, WebView construction/settings and measured engine/WebView overlap, native shell/dashboard/first/all frame milestones. Overlapping durations must not be added. Fresh-engine means engine worker launch began after Activity construction, not proof of cold Android process; existing engine and retry separately labelled. Only first and all initial dashboard camera first frames are counted via sanitized counts; cohort cancelled on background, fullscreen, registry refresh or navigation. Incomplete/empty attempts remain distinguishable; pre-readiness failures without a startup record remain in normal engine diagnostics. One sample per Activity, up to ten fresh starts plus latest existing/retry, stored atomically with existing asynchronous diagnostics writer. Pending checkpoints are held in memory; the startup record is queued for persistence on completion, empty registry or interruption, so a force-stop/crash before the asynchronous write may lose that sample. Force-stop between physical cold-launch trials, do not clear app data; compare like-for-like current-version samples and report n/median/max. No new camera or cloud requests, no playback policy changes.
