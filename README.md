# MiCamGo2RTC

Fast, local-first Android viewing for Xiaomi / Mi Home cameras. Open the app, see both cameras live, tap one for a larger view, and leave. No separate server, Termux, root or PC is required.

## 1. Requirements

The reason for MiCamGo2RTC is everyday viewing speed: Mi Home works but takes too long to open a feed and has significant live delay even on the same Wi-Fi. MiCamGo2RTC should not behave like a go2rtc configuration utility.

### P0 — core experience

- Display the home screen immediately; automatically play both saved cameras independently, without routine Play, Reconnect, Prepare or protocol selection.
- Preserve camera registration, account login and preferences across process restarts and same-signed APK updates. Restore local sessions only when safe and valid; otherwise show a specific preparation/recovery action. Never silently loop on cloud authentication.
- Use direct LAN playback with original encoded video, no routine transcoding or cloud relay. Automatically select the best working playback transport and actual camera resolution. Try genuine 2304×1296; fall back to the highest reliably decoded profile, including 640×360 if necessary. Never upscale or claim unverified 2K.
- Responsive native Android UI (target: Compose Material 3); camera cards, fullscreen, audio and independent connecting/live/offline states. A failed camera must not block the other. Keep advanced diagnostics out of normal viewing.
- Stable, bounded reconnects and quality fallback; no duplicate producers, endless buffering or uncontrolled retry loops.
- Protect the account and credentials: explicit online setup/preparation, durable Xiaomi cooldowns, Keystore-encrypted configuration, private IPC, no LAN/public listener. Eliminate transitional loopback media TCP in the final architecture. No raw secrets in logs, source, intents, command line or backups.
- Preserve the same Android package, signing identity and monotonically increasing version code for every installable update.

### P1 — optimization

Native hardware H.265/H.264 decoding; optional trusted-Wi-Fi Instant View (warm sessions with explicit user consent and stop control); bounded encoded GOP buffer and clearly stale last-frame preview; adaptive HD/SD, PiP, background audio, optional keep-awake, shortcuts, AMOLED/system themes, accessible tablet/landscape layouts.

### P2 — optional features

Gallery, snapshot/clips, up to 30 seconds instant replay if measured headroom permits, widget, Quick Settings tile, supported talk/PTZ, authenticated encrypted import/export. Cloud recording, cloud playback, remote relay, public STUN and analytics are out of scope.

### Reference hardware and performance targets

| Item | Target |
| --- | --- |
| Phone | Xiaomi 11 Lite NE 5G (India), Snapdragon 778G, ARM64, Android 16 / PixelOS |
| Cameras | 2 × Xiaomi 360° Home Security Camera 2K, MJSXJ18CM |
| Advertised camera stream | 2304×1296, H.265, 2.4 GHz Wi-Fi ([Xiaomi specs](https://www.mi.com/in/product/xiaomi-360-home-security-camera-2k/specs/)) |
| First usable UI frame | Proposed < 500 ms |
| Warm first rendered video frame | Proposed < 500 ms |
| Prepared cold LAN first video frame | Proposed 1–3 s |
| Glass-to-glass latency | Proposed < 500 ms |
| Supported Android | API 26+, compile/target 35, ARM64 and x86_64 |

Targets are not measured results. Benchmark on the actual phone and cameras, including both simultaneous streams, decoder capability, keyframe timing, latency, frame drops, memory, battery and thermal behavior. The internal Xiaomi model ID and correct maximum-quality profile still need physical verification.

## 2. Architecture

### Current implementation — v0.2.0-alpha15

~~~mermaid
flowchart TD
    UI["Kotlin Activity / multi-camera WebView dashboard"] --> Bridge["Origin-restricted ControlBridge"]
    Bridge --> IPC["EngineControl / Unix socket"]
    IPC <--> Go["Embedded go2rtc"]
    UI <-->|"Temporary loopback MSE/WebRTC"| Go
    S["EngineService / foreground supervisor"] --> Go
    S <-->|"Framed configuration + ACK over private Unix socket"| Go
    S --> Vault["AES-256-GCM CredentialVault"]
    Key["Android Keystore"] --> Vault
    Go <-->|"Direct local connection"| C1["Camera 1"]
    Go <-->|"Direct local connection"| C2["Camera 2"]
    Go -->|"Explicit guarded setup only"| Cloud["Xiaomi cloud"]
~~~

Kotlin AndroidX Activity shows a native startup shell before the embedded engine is ready. The current live dashboard uses bundled HTML/JS as a compatibility player; it is not yet Compose or direct MediaCodec. Camera registry and preferences are persisted as app-owned encrypted configuration, with separate stable IDs and HD/SD profiles. The engine retains independent, bounded prepared sessions (up to eight, one-hour expiration). Alpha08 stores the exact resolved local credential and expiry in the existing encrypted vault; restores only unexpired credentials matching registered identity/address; never extends validity on restore. No source URLs are returned by the camera-card API. Actual live performance and two physical cameras have not yet been validated.

The dashboard automatically starts prepared cameras. Each has a frame watchdog and bounded reconnect/transport state. On backgrounding, playback pauses. Higher-quality probing tries MISS-compatible quality 3, existing HD, auto and SD, sequentially; it measures decoded dimensions and retains the best observed working profile, with fallback if a previously selected profile fails. Probe aliases are RAM-only and derive from a validated local identity. Legacy/special protocols are not forced to use the numeric profile. Probing can interrupt initial viewing; selection is currently retained only in the dashboard session. The current WebView remains until a native candidate is validated.

### Target native architecture

~~~mermaid
flowchart TD
    Compose["Compose home / fullscreen UI"] --> State["ViewModels / independent camera state"]
    State --> Sessions["Session manager / warm-cool policy"]
    Sessions --> IPC["Private control IPC"]
    IPC <--> Engine["go2rtc Xiaomi LAN producer"]
    Engine -->|"Private compressed media transport"| Decode["Hardware MediaCodec or Media3"]
    Decode --> Surface["Native video surface / PiP / audio"]
    Engine --> Buffer["Bounded GOP buffer / poster / optional capture"]
    Vault["Keystore encrypted store"] <--> Sessions
~~~

Evaluate direct MediaCodec with framed H.264/H.265 access units and private IPC, then Media3 with fragmented MP4/custom data source. Compare against existing MSE/WebRTC; use the fastest reliable measured path, not an assumed winner. Handle parameter sets, access-unit boundaries, timestamps, keyframes, supported codec profiles, backpressure, lifecycle and audio. RTSP/LibVLC may be a benchmark candidate, not another exposed listener. Remove WebView and transitional TCP media transport only once the native path and negative access tests pass.

### Security and engine lifecycle

- Non-exported connectedDevice foreground service starts from a visible Activity; notification Stop, finish/task removal stop it. Non-sticky, bounded crash recovery (1/2/4/8 s plus jitter, five consecutive failures, reset after one minute stable). UI reattaches to a new engine generation; no silent cloud recovery.
- Filesystem Unix sockets in app-private no-backup directory, mode 0600. Control is bounded HTTP/1.0 through LocalSocket. Origin- and main-frame-restricted WebKit message bridge; no insecure fallback. Short local request timeouts and separate cloud worker. Remaining TCP loopback serves only bundled player assets and registered media WebSocket with origin check; WebRTC loopback/no public STUN. This is not equivalent to app-private media IPC.
- AES-256-GCM Keystore vault with random nonce and atomic writes. Legacy plaintext YAML is encrypted before unlinking (not forensic erase). Initial YAML travels over dedicated Unix vault channel; Go loads RAM before module init. Config updates require persistence ACK; channel failure stops child and restores last committed snapshot. Backup disabled; corrupt ciphertext or missing key fails closed. No plaintext YAML on normal startup.
- Prepared connection credentials are now persisted in the existing Keystore-encrypted vault for their unchanged one-hour validity and restored only for matching local registered identities. Expired entries are not used and are pruned on engine startup. The user authorized foreground renewal during initial onboarding via a visible opt-in checkbox. Normal viewing uses cached sessions; expired sessions can renew once per dashboard generation on validated Wi-Fi, sequentially, with the mandatory guard and no retry after failure/security response. Manual restore remains for exceptional failures. No silent background cloud refresh. Real-camera validity across process restarts remains unverified.
- LAN identity requires literal RFC1918 IPv4, no hostnames, port, path or fragment, valid Xiaomi account/region/device/model. Validate resolved identity, strip injected credentials, preserve CS2 peer checks and do not resolve/cloud-dial during playback.
- Cloud login, discovery and prepare are explicit and serialized. Durable normal cooldown 20 s; ordinary failure/interrupted action 15 min; security/rate-limit response 24 h; verification challenge 5 min. Honor Retry-After/409/429/423. Never bypass account protection; account token invalidation and guard survive engine restart as designed.
- Do not log account/device IDs, addresses, source URLs, private keys or raw Go output. Sanitized diagnostic categories, dimensions, protocol and timing only.

## 3. Implementation status and next work

| Area | State |
| --- | --- |
| Kotlin/AndroidX, Gradle wrapper, pinned go2rtc patches, engine supervisor | CI validated |
| Unix control, restricted WebView bridge, encrypted RAM config | CI validated; physical migration pending |
| Multi-camera registry and independent RAM sessions | CI validated |
| Two-camera dashboard, autoplay when prepared, transport fallback | CI validated on emulator/synthetic tests |
| Adaptive higher-resolution probe and fallback | Alpha03 CI passed; actual MJSXJ18CM resolution unverified |
| Stable update signing and in-place upgrade regression | Alpha04 signed push passed same-certificate upgrade 7 → 14; alpha05 fixed fresh-install startup and restart tests; combined validation then hit CI-only debug uninstall cleanup; alpha06 makes cleanup conditional and adds the updater (CI pending) |
| Session reuse after process death / onboarding | Alpha08 implemented; CI and real-camera validation pending |
| Native decoder, Compose, complete TCP removal | Pending |
| Real-device benchmark, battery/lifecycle hardening and optional features | Pending |

Latest validated code before the signing change: [alpha03 CI](https://github.com/shbhmprdhi/MiCAMGo2rtc/actions/runs/46234723808). The signed update workflow was introduced in [alpha04](https://github.com/shbhmprdhi/MiCAMGo2rtc/commit/2762a5fb2ce38f9fe8d4b4f018fde1ab6894254f); [signed run](https://github.com/shbhmprdhi/MiCAMGo2rtc/actions/runs/46235470923). A later [signed Alpha04 build](https://github.com/shbhmprdhi/MiCAMGo2rtc/actions/runs/46235796209) passed the signed upgrade and vault/dashboard smoke test. [Combined CI](https://github.com/shbhmprdhi/MiCAMGo2rtc/actions/runs/46235881981) reproduced a fresh-install private-control failure despite engine readiness. Alpha05 removes redundant empty socket writes and polling flush, retries only idempotent local GETs, and permits up to three dashboard startup attempts; the [alpha05 run](https://github.com/shbhmprdhi/MiCAMGo2rtc/actions/runs/46236570064) passed dashboard startup, engine crash recovery and vault instrumentation. Its remaining failure was DELETE_FAILED_INTERNAL_ERROR during debug cleanup after instrumentation. Alpha06 checks whether the test package still exists before removing it and requires its absence before the signed upgrade test. No cloud retries or security relaxation. Always inspect the actual latest commit and CI result, not just this snapshot. A green emulator build does not prove physical camera playback.

**Next in order:** (1) validate signed upgrades and physically test both cameras, capture model ID and actual dimensions; (2) persist a verified quality preference and improve session reuse/optional Instant View without cloud loops; (3) instrument startup stages and benchmark private native decoder candidates, dual hardware decoders and actual 2K; (4) native Compose and remove TCP; (5) harden against Wi-Fi transitions, IP change, Doze, process death, thermal/memory pressure and device-specific failures; (6) optional features after core UX is stable.

## 4. Install and update

**Branding:** the app is now called MiCamGo2RTC (formerly HomeCam). Package ID `com.homecam.local`, signing certificate, vault alias, preferences, internal protocol names, and release tags `homecam-build-<versionCode>` remain unchanged for upgrade compatibility. New APK filenames use `MiCamGo2RTC-v<version>.apk`; updater metadata accepts historical HomeCam filenames as well. CI-only artifact identifier remains `HomeCam-Android-Update` for compatibility with build tooling.

**Resource usage:** standard GitHub-hosted runners in this public repository are free under GitHub terms. Run actual software development/build/test work only; newer pushes cancel superseded workflow runs, temporary artifacts expire after 14 days, and GitHub Releases retains versioned signed APKs. Do not run periodic idle jobs or duplicate builds. Release publication requires passing CI. See [Actions billing](https://docs.github.com/en/actions/concepts/billing-and-usage) and [release limits](https://docs.github.com/en/repositories/releasing-projects-on-github/about-releases).

**Preferred:** [GitHub Releases](https://github.com/shbhmprdhi/MiCAMGo2rtc/releases) publishes direct signed APKs on the testing channel after CI passes. Install the first updater-capable version manually once. MiCamGo2RTC checks GitHub asynchronously after dashboard readiness at most once daily (or Settings → Check for updates); shows version, download size, metered network warning and release notes; downloads only on user approval; verifies SHA-256, package, version and the established signer before handing the APK to the Android installer. Android requires the one-time Install unknown apps permission for MiCamGo2RTC and normal installer confirmation. No silent install, account data transmission, cloud retry or startup blocking. Offline viewing continues without GitHub. Debug builds disable the updater. A new version code is required for each release; existing release tags/assets are not overwritten by CI. The testing channel is intentional, not a stable production release.

**Fallback:** use only the signed user APK from a successful trusted push build. Open [Actions](https://github.com/shbhmprdhi/MiCAMGo2rtc/actions), choose the latest successful push run on the active development branch (currently v2/instant-view), then download **HomeCam-Android-Update**, extract and install the APK over the existing app. GitHub sign-in may be required. Do not uninstall or clear data during normal updates.

- Android package: com.homecam.local. Current app/version code and pinned go2rtc version/commit are in [gradle.properties](gradle.properties); dependency versions in [gradle/libs.versions.toml](gradle/libs.versions.toml).
- Established persistent signing certificate SHA-256: 2338c560e1520bea50f2d4d4ec20f03bd35f4ec1c409f1957a7e319014d4ffe2 (public fingerprint, not the secret).
- Keep the existing repository Actions secret HOMECAM_SIGNING_KEY and offline private backup. It contains JSON password and base64 PKCS12 keystore, alias homecam. Never change or commit the key/password. Trusted push/manual runs on main or v2/instant-view sign with it; PR jobs never get it. Missing secret or different certificate fails the signed build. PR/debug APKs are for CI only and are not user updates.
- Same-signed updates preserve app data and Android Keystore key. An old ephemeral debug APK cannot be updated by a different certificate; its original signing key is required. Do not uninstall until the impact on saved configuration is understood. Android's app signing key and device vault key are different.
- CI verifies the APK certificate, checksum and upgrades from the prior signed main APK ([run 46033551408](https://github.com/shbhmprdhi/MiCAMGo2rtc/actions/runs/46033551408)) without uninstalling; that reference artifact expires 25 February 2027 and must be replaced with a retained signed baseline. This does not yet prove preservation of a real Xiaomi login.

## 5. Source and build

~~~text
app/                  Android UI, service, IPC, vault and instrumentation
engine/               Go overlays, camera registry, security, tests
web/                  Temporary dashboard and playback policy
patches/go2rtc/        Checked patches against pinned upstream
scripts/              Build helpers, signing and emulator regression
tests/                Standalone Java, Go and JS tests
gradle/               Wrapper and dependency catalog
.github/workflows/    One Android build workflow
~~~

JDK 17, checked-in Gradle 8.11.1 wrapper, Android SDK/build-tools 35 and compatible NDK. CI checks out pinned go2rtc (currently 1.9.15 at 7c05066c90ab6ad1fccb506d5f0408aa31ebe60f), applies patches, copies overlays/player assets and compiles both native Android ABIs as PIE with 16 KiB page alignment before Gradle APK assembly. See [android.yml](.github/workflows/android.yml) for the full build. A Gradle-only build without native engine/assets is incomplete. No downloaded engine at runtime; upstream license bundled. [Android port reference](https://github.com/artt652/go2rtc-android).

Keep upstream customizations in [versioned patches](patches/go2rtc/README.md) and engine overlays. Apply with git apply --check; do not bypass a failed patch or reintroduce Python string rewriting. Rebase/review on a pinned upstream upgrade and retest.

## 6. Validation and troubleshooting

CI covers wrapper integrity, JS syntax and per-camera policy, legacy migration/diagnostics, Go registration/RAM persistence/media routes/cloud guard/offline sessions, two ABIs, APK signing, API 35 startup/engine recovery, vault instrumentation and signed upgrade on trusted jobs. Trusted pushes run debug instrumentation on a disposable emulator, then remove that test install before installing the older signed baseline and updating in place. PR jobs run debug validation only and publish no APK. The same trusted v2 push is not rebuilt as a duplicate PR job. CI logs are the build record; do not duplicate all commit history in README.

Physical acceptance checklist:

1. Install the signed update over the old same-signed app; confirm existing account and registration remain. Same trusted Wi-Fi as both cameras, correct Mi Home region, complete explicit preparation only if needed. Respect cooldowns.
2. Open the app and verify both feeds start independently. Measure UI first draw, engine readiness, first packet/keyframe, decoder initialization and actual first rendered frame (median/p95, cold/warm/resume/reconnect). Separate cloud setup time.
3. Confirm actual encoded/decoded dimensions, codec, transport, model ID and fallback; never label 640×360 as 2K. Compare MSE/WebRTC/native candidates on identical conditions.
4. Disable WAN while retaining LAN; test reconnect, one camera offline, Wi-Fi/IP changes, screen off/Doze, app/engine restart, rotation, battery/thermal/long-duration operation. Test encrypted migration, corrupted vault and unauthorized access.
5. Record exact version/commit, phone/OS/camera model, sanitized timings and diagnostics; no raw YAML, credentials, tokens, URLs, addresses or account/device IDs.

If login/preparation expires, explain recovery rather than loop on the cloud. If a codec/quality fails, fall back to verified local playback. If WebView is unsupported, update System WebView rather than weaken IPC. If the vault fails authentication, do not overwrite it. If APK update fails, check package, signer and version code first; do not routinely uninstall.

## 7. Development handoff

Release notes: replace [release-notes.txt](release-notes.txt) when incrementing the canonical version. The separate CI publish job receives contents-write permission only on trusted pushes/manual runs after all APK/upgrade tests pass. No APKs or signing secrets are committed. Release metadata is public and the app verifies the APK against the same fixed certificate and installed signer. Initial updater implementation and Android 16 installer flow require physical testing.

One repository: [MiCAMGo2rtc](https://github.com/shbhmprdhi/MiCAMGo2rtc). Keep its secrets and history. The original main branch contains the legacy signed build, [PR #1](https://github.com/shbhmprdhi/MiCAMGo2rtc/pull/1) is the validated v0.1.9 foundation, [PR #2](https://github.com/shbhmprdhi/MiCAMGo2rtc/pull/2) is the active v2 branch. Consolidate to main after signed-update CI is green and integration is reviewed; keep old commits as rollback references, not parallel development tracks. Never rewrite history or delete the repository/secret. Keep one active development branch/PR at a time; no unnecessary copies, generated APKs or debug downloads in source control.

For a new chat:

> Continue MiCamGo2RTC development at https://github.com/shbhmprdhi/MiCAMGo2rtc. Read the README on the active branch, verify the actual PR/CI head, fix failures first, then implement the next P0 requirement. Preserve local playback, cloud protection, encrypted credentials, private IPC and established signing certificate. Keep the same repository and package, update the README's current status, test incremental commits and report real verification and blockers. Never invent physical-camera results.

Maintain this README as the canonical requirements, architecture, security, build and handoff document. Update current facts rather than append duplicate historical sections. Git history retains detailed changes.

### Alpha08 onboarding and dashboard

After successful login, the app automatically waits the existing normal cooldown, discovers all compatible local cameras (up to the current eight-camera registry limit), registers them and prepares each sequentially with the normal cooldown between operations. No per-camera selection is required. The dashboard opens as soon as cameras are registered and each ready feed starts independently; cooldown progress is visible on Home. An interrupted initial sign-in with saved account and enabled renewal can resume discovery once on validated Wi-Fi. Saved accounts and camera cards survive upgrades; normal opening does not show setup. Consent and selected region are stored in native non-secret preferences, not changing WebView origins. The reference screenshot drives the clean 16:9 card layout and separate Home/Cameras/Settings navigation; Gallery is deferred until it is functional. This is still the compatibility WebView, not Compose. Initial setup may take a minute due to required account safety cooldowns. Network/firmware/auth failures can still require a recovery action. Alpha07 [signed CI passed](https://github.com/shbhmprdhi/MiCAMGo2rtc/actions/runs/46237333824) and published [testing release 17](https://github.com/shbhmprdhi/MiCAMGo2rtc/releases/tag/homecam-build-17). Alpha08 validation pending.

### Alpha09 — SD home / maximum-quality fullscreen

Physical evidence from the reference phone on Alpha08: both MJSXJ18CM cameras decoded 2304×1296 using subtype 3; first-frame diagnostics 3617 ms and 3728 ms (per-player, not entire Activity launch). User reports missing audio with MSE. New default is SD-first home (subtype 1 on standard MISS), first working fallback if SD fails; fullscreen has its own maximum-resolution plan (quality 3 first, then existing HD/auto/SD). Close or Android Back returns to SD; the other camera is not restarted. Independent plans are kept for the current dashboard generation. No additional cloud call for switching profiles. Experimental on-demand receive-only WebRTC audio consumer uses the same stream alias while preserving the MSE video, with bounded timeout and negotiated MSE audio fallback; separate audio/video synchronization and actual sound require physical validation. Home hides outdated setup/cooldown messages when all camera cards are live. Native MediaCodec remains pending. Alpha09 CI and physical testing pending; Alpha08 remains a known working release.

### Alpha10 — landscape fullscreen and advanced video diagnostics

Fullscreen requests sensor landscape and immersive bars through the existing origin-restricted bridge; Close/Back restores the previous orientation policy and system bars. The Activity already handles orientation/screen-size configuration changes without recreation. Advanced video logging in Settings is opt-in and persisted in native preferences. The existing bounded 250-line sanitized log records dashboard-local camera ordinals, home/fullscreen, attempted quality/transport, first rendered frame, profile switches, fallback reason, audio negotiation and media state. Every 10 seconds while enabled it samples decoded dimensions, observed codec categories (MSE MIME or WebRTC inbound stats), approximate decoded FPS, frame/drop counters and buffered milliseconds. Unknown/unavailable values are not evidence of a working codec or sound; no raw SDP, camera names, IDs, source URLs, tokens or addresses are recorded. No logs are uploaded automatically. Alpha10 CI and Android 16 rotation/audio validation pending; Alpha08 known dual-2K release retained. Alpha09 had not finished CI at the time of this change.

### Alpha11 — immersive zoomable video player

Alpha10 signed CI passed and the user confirmed automatic landscape/2K fullscreen on their phone. Alpha11 makes the video occupy the entire fullscreen viewport with no reserved footer, uses overlay controls that hide after 3.5 seconds, and supports pinch zoom (1–5×), drag to pan, double-tap zoom/reset, Fit/Fill (no stretch; Fill crops), reset zoom and Back/Close. Default Fit preserves the whole 16:9 image, so wider phones may show black side bars; Fill covers the viewport. Fullscreen hides system bars via the modern InsetsController and clears frame padding; exit restores orientation/bars. Audio is muted on initial playback, entering/exiting fullscreen and background/resume; explicitly requested audio may be restored on same-mode automatic reconnect only. No change to credential storage, quality policy or signing identity. Physical gestures, fit/fill and mute validation pending. Zoom math regression tests added.

### Alpha12 — experimental local motor controls

MJSXJ18CM has physical pan/tilt and digital zoom. Exact firmware motor compatibility remains unverified. The pinned upstream declares MISS motor opcode 0x112; [upstream PR #2531](https://github.com/AlexxIT/go2rtc/pull/2531) reports discrete movements on a similar Xiaomi 2K camera. Our minimal overlays use standard MISS commands 1–4 for left/right/up/down on the selected already-active producer, not an extra connection or cloud call. Only compatible prepared CS2/TUTK standard MISS candidates show a translucent fullscreen D-pad. One explicit tap sends a single step, global 650 ms minimum interval and one command in flight; no continuous movement, automatic repeat, calibration, or raw payload endpoint. Private Unix POST only, TCP blocked. A successful write means command sent, not physical movement verified. Existing digital zoom and explicit mute/unmute, Fit/Fill, Reset zoom and Close remain. Advanced diagnostics log only direction/outcome. CI tests validate payload, request filtering, inactive/no-dial behavior and TCP denial. Physical acceptance: close Mi Home live view, open each camera fullscreen, tap one direction at a time and verify movement, correct direction, and uninterrupted video. Alpha12 CI pending; Alpha11 build may be superseded by this change.

### Alpha13 — PTZ visibility and private route fix

Alpha12 [CI passed](https://github.com/shbhmprdhi/MiCAMGo2rtc/actions/runs/46244740531), but user reported no D-pad. Found missing motor route in the engine runtime allow_paths (the Kotlin allowlist alone was insufficient). Registry-time candidate was also an unreliable UI gate; the exact reason for the absent D-pad on the device is not confirmed. Always show the translucent D-pad in fullscreen while controls are visible, disabled until a read-only Unix GET confirms the actual active producer supports our standard MISS command implementation. No movement on capability checks; at most three checks on transient inactive status. Unsupported/unavailable states are visible and sanitized logs record capability and movement result. Engine readiness tests check private route acceptance (invalid GET must return 400) and TCP denial (404). Existing POST validation, rate limiting, single-step and no-cloud policy retained. A ready status is not physical proof of PTZ; user must test. Alpha13 CI pending.

### Alpha14 — visible-only playback and security hardening

Alpha13 physical baseline: user confirmed both SD home feeds, 2K fullscreen subtype 3, audible WebRTC audio and physical PTZ. SD first frames 3.166–3.414 s, 2K fullscreen 3.660–3.674 s, MSE buffer ~0.9–1.0 s. High dropped-frame counts appeared both while hidden and after reopening. Alpha14 releases hidden players (including on Settings/Cameras), restarts them when visible; this is NOT warm producer retention. Return home may require the usual LAN handshake. Adaptive MSE rate targets ~650 ms, relaxes toward 1 s on repeated waiting after first frame, no forced seek beyond upstream behavior. Measured FPS/drop counts now per interval, FPS excludes dropped frames. No claim of faster first frame or actual glass-to-glass latency yet. The media WebSocket now requires an independent random 256-bit per-engine ticket transferred only through the origin/main-frame restricted bridge, checked in constant time and stripped before upstream dispatch. It remains a loopback HTTP bearer capability, not a Unix media channel. Disable WebView debug/DOM storage, avoid persistent checkout credentials, ignore common private key/APK files. All workflow actions are pinned to exact SHAs used by the successful Alpha13 build; Gradle builds without signing secrets and the signing script receives the key only in a separate step. Added monthly grouped Dependabot update configuration and [SECURITY.md](SECURITY.md) with scope, limitations and remaining actions. Current source review found no committed keystore/token files; this is not a complete history scan, dependency audit or penetration test. Keep secrets in existing GitHub secret and Android vault; do not change signing identity. Further priorities: full dependency/advisory and history secret scan, enable security alerts/branch protections, isolate signing into a separate job, bound WS input and validate signaling, private native media, codec/first packet/keyframe instrumentation, warm producer without decode, quality preference persistence. CI/physical regression pending.

### Alpha15 P1 work

Alpha14 signed CI passed. Alpha15 persists bounded, non-secret profile/transport hints only for successful SD and full 2K, respecting fallback and never overriding SD home policy. Hidden camera warm lease attaches a discard sender only to an already-started producer, no decoder, max 20 seconds and eight leases, no extension; foreground fullscreen only, best-effort release on background, hard expiry. It does not cache a GOP or guarantee immediate display. Native test button in fullscreen explicitly pauses normal decoding and opens a muted, video-only Media3 progressive fMP4 player via private Unix IPC, one test at a time, 12-second first-frame timeout and 85-second test limit. Records native first frame, dimensions, decoder hardware flag (API29+) and dropped frames, returns to existing normal player on close/error. No native audio/PTZ/zoom yet; normal player remains default. Android 16 physical comparison and CI pending. Signing identity and vault unchanged.

Alpha15 also instruments standard MISS connect, media-start, codec probe, first post-probe packet, video packet and keyframe using monotonic elapsed time and anonymous engine producer numbers. These are engine milestones, not browser rendering; a warm reattachment may not create a new producer or emit new dial timings. CI inventories resolved release runtime Maven coordinates, queries OSV, and runs pinned govulncheck binary analysis on both shipped ABIs. The separate Security-Audit artifact reports scanner exit codes and incomplete scans; initial audit is report-only pending triage (not a security gate or a claim of zero CVEs). No credentials are sent. Android build/plugin dependencies and full Git history still require separate review. Native test uses Media3 1.6.1 compatible with the existing compile SDK; not a production replacement. Physical testing and scan results pending.

### Alpha16 — eliminate avoidable keyframe loss

Alpha15 physical logs prove native 2K hardware decoding on both cameras (93–97 ms decoder init; 3668/3702 ms first frame), similar to MSE (3659/3764 ms). MISS connection 91–184 ms, first post-probe packets 201–505 ms, most first keyframes 2261–3520 ms; one early keyframe at 472 ms produced a 643 ms MSE first frame. Pinned MISS has no verified force-IDR command. Hypothesis: codec probe discards an initial keyframe. Alpha16 preserves a contiguous initial run starting at a recognized random-access frame, including subsequent audio/video packets in order, only in RAM, at most 4 MiB/64 packets/750 ms per producer, one-shot replay; overflow/staleness discards the whole run. No change to camera firmware, credentials or cloud policy. Diagnostics record replay hit/miss and packet count; first packet timing now includes replay delivery. Added warm API status logs and best-effort 20-second lease across native handoff. No claim of subsecond startup until measured. Alpha15 audit completed: Maven OSV matched one advisory; both Go binary scans returned 3 (findings); report contents need review. Alpha16 emits advisory IDs and scanner summaries into CI logs for review. Audit remains report-only; do not infer clean security status. Alpha16 pending CI and physical validation.
