# HomeCam — MiCAMGo2rtc

A standalone, local-first Android viewer for Xiaomi / Mi Home cameras, powered by an embedded [go2rtc](https://github.com/AlexxIT/go2rtc) engine. This README is the canonical project brief and engineering handoff: requirements, architecture, decisions, implementation status, validation, and future work. Read it before changing the project or resuming work in a new chat.

## 1. Requirements

### V2 product reset — instant viewing (highest priority)

**Primary physical reference hardware:** Xiaomi 11 Lite NE 5G (India, Snapdragon 778G, ARM64), user-reported Android 16 / PixelOS, and two Xiaomi 360° Home Security Camera 2K units, product model MJSXJ18CM. Xiaomi [official specifications](https://www.mi.com/in/product/xiaomi-360-home-security-camera-2k/specs/) list 2304×1296 H.265 and 2.4 GHz Wi-Fi. The internal Xiaomi model identifier, actual negotiated dimensions, hardware decoder support and dual-stream performance remain to be measured. User authorizes trying higher-quality local profiles and falling back to the best actually working resolution, including the existing 640×360 if necessary. Never upscale or mislabel. See [go2rtc Xiaomi quality documentation](https://go2rtc.org/internal/xiaomi/).


The user has two Xiaomi cameras. Mi Home is feature-rich but perceived slow on local Wi-Fi, with long startup, manual play and significant live delay. HomeCam exists to solve that everyday problem: open the app, see both live feeds automatically, tap one for a larger view, and leave. A responsive UI must not wait for a camera or cloud call. Automatic player selection, real maximum supported resolution (investigate 640×360 despite HD), independent recovery, and a polished native UI are P0. Preserve verified backend/security infrastructure; rebuild the frontend and session management cleanly on v2/instant-view. Treat v0.1.9 as rollback. Do not claim instant view after process death until safe session reuse or opt-in warm policy is validated. Do not bypass cloud protections. Native player and Compose are the target, with an interim compatibility player allowed while validating.


### 1.1 Product goals and non-negotiable constraints

- Run entirely on an Android phone or tablet: no Termux, root, PC, separate server, or cloud relay required for normal local viewing.
- Support Xiaomi / Mi Home cameras that go2rtc can access locally, starting with existing HD/SD Xiaomi sources. Do not promise support for an untested model or protocol.
- Local-first: allow explicit Xiaomi sign-in, verification, device discovery and online preparation only when necessary. Once prepared, playback, automatic reconnection and warm streaming must use the LAN and cached session credentials, not the Xiaomi cloud.
- Protect the Xiaomi account: retain durable request throttling, challenge handling and security cooldowns. Never bypass risk control, silently retry cloud authentication, or refresh credentials on a timer.
- Optimize time to first **rendered video frame**, live latency, smoothness and battery use. Prefer hardware decoding and passthrough; no routine transcoding. Keep the fast path simple.
- Make setup and playback usable by nontechnical users. Provide clear errors, actionable recovery, accessible controls, and sanitized diagnostics.
- Keep credentials encrypted at rest with Android Keystore, decrypted only when needed in memory; do not put passwords, tokens, signed camera URLs, or private keys in logs, command-line arguments, plaintext configuration, backups or committed files.
- The final control and media architecture must not expose a TCP listener to other apps or the LAN. Use app-private IPC, narrow routes and validated camera identity. The current loopback media transport is a temporary compatibility exception, not the end state.
- Preserve user control: background playback/preloading must be opt-in, visible through Android foreground-service UI when applicable, and stoppable. Avoid unnecessary battery, network and wake-lock use.
- Keep one source of truth for versions, reproducible Gradle builds, checked upstream patches, regression tests, and downloadable APKs. No unreviewed precompiled engine or runtime engine download.

### 1.2 Functional requirements by phase

The phased roadmap is the intended scope. Section 4 records what is actually implemented; unchecked requirements are not claims of functionality.

| Phase | Required outcome |
| --- | --- |
| 0 — Baseline | Measure the existing WebView MSE and WebRTC paths on real Xiaomi cameras and Android devices; establish cold/warm first-frame time, latency, frame drops, reconnect behavior, CPU, memory and battery. Use evidence to choose a fast playback path. |
| 1 — Foundation | Kotlin + AndroidX, Gradle wrapper and centralized versions; supervised foreground engine service with appropriate Android 14+ type; private Unix-domain control channel; no exposed TCP; Keystore-encrypted credential store with RAM-only engine configuration; versioned upstream patches and CI. |
| 2 — Performance | Select the fastest measured playback path, expected to use native MediaCodec / Media3 with H.264/H.265 hardware decoding. Support PiP and background audio; warm-session toggle and network-aware policy; rolling GOP buffer and poster; bounded jittered reconnect and adaptive HD/SD; Macrobenchmark first-frame instrumentation in CI. |
| 3 — Product experience | Native Compose Material 3 UI, dynamic/light/dark/AMOLED themes, tablet/landscape layouts, gestures and haptics, accessible region-aware onboarding; multicamera thumbnails and fullscreen stats; PiP, optional background audio and keep-awake; snapshot/clip gallery and last-30-second replay if headroom permits; widget, Quick Settings tile, shortcuts/deep links; talk/PTZ where supported; encrypted import/export and sanitized diagnostics. |
| 4 — Hardening and release | Test battery, Wi-Fi transitions, Doze, lifecycle, camera IP changes and recovery. Add Go, Kotlin, Compose UI, emulator and real-device coverage. Publish signed APKs, changelog, checksums and release instructions. |

### 1.3 Scope boundaries

- Cloud recording, Xiaomi cloud playback and an always-on remote-access relay are out of scope. LAN playback is the primary product.
- Talk, PTZ, H.265, audio, multiple simultaneous cameras, recording and replay depend on actual device/protocol/decoder support and measured resource headroom. Gracefully disable unsupported features.
- Do not add public STUN, remote port forwarding, analytics or third-party telemetry as shortcuts.
- No automatic cloud calls to repair an expired session, discover an IP change, reconnect a player or restore a crashed engine. Guide the user to explicit online preparation if local recovery is impossible.
- Android may stop or restrict a background app. Never claim indefinite availability or guaranteed battery savings.

## 2. About the project

| Item | Value |
| --- | --- |
| Repository | [shbhmprdhi/MiCAMGo2rtc](https://github.com/shbhmprdhi/MiCAMGo2rtc) |
| App name / package | HomeCam / com.homecam.local |
| Documented implementation baseline | v0.1.9 (version code 10), commit [a6a5822](https://github.com/shbhmprdhi/MiCAMGo2rtc/commit/a6a5822b6571e91aa34c8200cf2a8be9b1372790) |
| Development branch | phase-1/upstream-patch-foundation |
| Working PR | [#1 — Phase 1 foundation](https://github.com/shbhmprdhi/MiCAMGo2rtc/pull/1), draft at this baseline |
| Android support | API 26+ (Android 8+), compile/target API 35 |
| CPU architectures | arm64-v8a and x86_64 |
| Native engine | go2rtc 1.9.15, pinned upstream commit 7c05066c90ab6ad1fccb506d5f0408aa31ebe60f |
| Toolchain at baseline | Kotlin 2.1.20, AGP 8.9.2, Gradle 8.11.1, JDK 17, Android NDK/cgo |
| AndroidX at baseline | Activity 1.10.1, WebKit 1.12.1 |
| Current UI / playback | Kotlin ComponentActivity + bundled WebView UI, upstream VideoRTC MSE and WebRTC |
| Target UI / playback | Compose Material 3 + measured native hardware-decoded media path |

Version values above describe the baseline, not a second source of truth. Read [gradle.properties](gradle.properties) for current app/engine versions and [gradle/libs.versions.toml](gradle/libs.versions.toml) for dependencies. The app is experimental, not yet a production-hardened camera client. Main is not assumed to contain draft PR changes.

## 3. Architecture

### 3.1 Current architecture (v0.1.9)

The Android app owns the UI, lifecycle, encryption and private IPC. The bundled Go executable owns Xiaomi protocols and media delivery. No separate runtime installation or server is needed.

~~~mermaid
flowchart TD
    User["User: setup and playback"] --> UI["Kotlin MainActivity / bundled WebView"]
    UI -->|"Origin-restricted main-frame messages"| Bridge["ControlBridge"]
    Bridge --> Client["EngineControl / Android LocalSocket"]
    UI <-->|"Temporary loopback media WebSocket / WebRTC"| Go["Embedded go2rtc child process"]
    Client <-->|"Private filesystem Unix socket: HTTP/1.0"| Go
    Service["EngineService / foreground supervisor"] -->|"Start, monitor, stop, recover"| Go
    Service --> Client
    Service <-->|"Dedicated Unix vault socket: framed config + ACK"| Go
    Service --> Vault["CredentialVault / AES-256-GCM ciphertext"]
    Key["Android Keystore: non-exportable key"] --> Vault
    Go <-->|"Local camera protocol, cached session credentials"| Camera["Xiaomi camera on trusted LAN"]
    Go -->|"Explicit user action only: login, discovery, prepare"| Cloud["Xiaomi account / cloud API"]
~~~

| Component | Responsibility |
| --- | --- |
| MainActivity.kt | AndroidX UI lifecycle, WebView asset interception, fullscreen, loading/error states, diagnostics and engine reattachment. |
| EngineService.kt | Foreground service (connectedDevice), notification, child process lifecycle, readiness checks, crash recovery, socket cleanup and vault integration. |
| ControlBridge.kt | Origin- and main-frame-restricted WebView message listener; bounded worker queue, allowlisted diagnostics and control messages. |
| EngineControl.kt | Bounded HTTP/1.0 requests over Android LocalSocket; allowed methods/paths only. No TCP fallback for control. |
| CredentialVault.kt | Android Keystore AES-256-GCM, random nonce, authenticated record format, atomic file writes, fails closed on missing key or tampering. |
| VaultChannel.kt | Legacy config migration, private framed startup transfer, persistence acknowledgements and failure handling. |
| engine/main.go + vault_channel.go + ram_config.go | Initialize in-memory YAML before modules, persist accepted config updates through Android vault channel. |
| engine/offline.go | Validate local camera identities and use prepared RAM-only camera session credentials. |
| engine/cloud_guard.go | Serialize explicit cloud actions, persist cooldown across engine restarts, enforce verification sessions and security protection. |
| engine/control_routes.go | Deny TCP account, configuration, registration, preparation and preload APIs; allow temporary player assets and restricted named media WebSocket only. |
| web/homecam.html + homecam.js | Bundled interim player, Xiaomi setup, HD/SD, MSE/WebRTC, manual preload, first-frame stats, diagnostics. |
| ConfigMigration.java + Diagnostics.java | Legacy migration helper/regression coverage and allowlisted bounded diagnostics; still Java for standalone tests. |

### 3.2 Engine lifecycle and recovery

1. A visible Activity starts the non-exported foreground service; no boot receiver or sticky background restart.
2. The service loads or migrates the encrypted configuration, chooses random loopback endpoints and app-private socket paths, and launches the bundled native executable.
3. The vault handshake supplies initial configuration in memory. The service verifies the private API is ready, bundled player assets are reachable and TCP control routes are denied.
4. UI attaches to the current engine generation. Engine exit is detected independently of Activity lifecycle.
5. Unexpected exit triggers exponential backoff (1, 2, 4, 8 seconds plus up to 500 ms jitter for the current four retries); five consecutive failures stop the service. A minute of stable runtime resets the failure budget.
6. On restart, the UI reattaches to the new origin and last committed encrypted configuration. Prepared per-camera session credentials are lost; request explicit online preparation again if needed.
7. Notification Stop, finishing the Activity or removing its task stops the engine. A parent-process guard also prevents the Go child from surviving its Android parent indefinitely.

Android 14+ uses the connectedDevice foreground-service type for interaction with an external camera over the network. Use mediaPlayback if/when actual background media playback warrants it; do not misuse the camera type for a remote camera or start services silently from the background. Current lifecycle policy is not the final warm-session policy.

### 3.3 IPC and network boundaries

- Native control uses a filesystem Unix socket within the app-private no-backup engine directory, with mode 0600; HTTP/1.0 over LocalSocket avoids a public control port.
- Allowed control operations currently include API readiness, Xiaomi account/discovery/authentication, streams, preload and offline preparation. The WebView talks through an AndroidX WebKit message listener restricted to the trusted origin and main frame. No insecure fallback if the required WebView feature is absent.
- The player assets are bundled in the APK and intercepted by WebView. The origin uses a random loopback port and random private base path for each engine launch.
- Transitional TCP routes allow only the three player assets and media WebSocket for homecam_hd / homecam_sd with an origin check. Account and configuration APIs are blocked over TCP. WebRTC also uses loopback transport, with no public STUN configured.
- Random loopback addresses, origin checks and private paths do **not** provide the same isolation as filesystem IPC. Other apps can potentially reach a loopback listener. Do not claim complete TCP isolation until the listener is removed and negative tests confirm it.
- The separate vault socket is not exposed to the WebView or the media path.
- Only the active set of required go2rtc modules is embedded: API, WS, streams, MP4, WebRTC and Xiaomi. Preserve narrow source and endpoint policies when adding native playback.

### 3.4 Credential lifecycle

~~~mermaid
sequenceDiagram
    participant S as EngineService
    participant V as CredentialVault / Keystore
    participant G as go2rtc RAM config
    S->>V: Read authenticated ciphertext or migrate legacy YAML
    V-->>S: Decrypted configuration in memory
    S->>G: Initial bounded frame over private Unix socket
    G-->>S: Startup acknowledgement
    Note over G: Login token and camera registration in RAM
    G->>S: Updated configuration snapshot
    S->>V: Atomic authenticated encryption
    V-->>S: Write succeeds
    S-->>G: Persistence ACK
    Note over S,G: On channel loss stop child and restore committed state
~~~

- Long-lived Xiaomi account tokens, registered source definitions and other app-owned config sections are encrypted at rest. The Android Keystore stores a non-exportable AES key; the vault stores authenticated ciphertext, not the key.
- On upgrade, encrypt the legacy YAML before unlinking it. The migrated configuration and engine updates travel over a dedicated private socket, never as command-line configuration secrets.
- The current normal runtime does not create a plaintext go2rtc YAML file. Legacy unlinking is **not forensic secure erase** of previously written data. Migration compatibility with real older installations still needs testing.
- On a missing key, corrupt ciphertext or invalid configuration, fail closed rather than replacing it silently. Android backups are disabled.
- Configuration patching waits for an encrypted persistence acknowledgement before updating the RAM configuration snapshot. Do not claim every upstream module's live state is transactional: individual handlers may have mutated live state before persistence; review this before production.
- The prepared camera's resolved connection credentials are separate from long-lived account tokens: only the latest prepared camera is cached, for one hour in Go RAM, never written to YAML or the vault. Engine restart clears this cache.
- Never log raw engine lines, account IDs, IP/MAC addresses, device IDs, source URLs, credentials, passphrases or private keys. Keep only allowlisted diagnostic categories and coarse network/protocol statistics.

### 3.5 Xiaomi account protection and LAN-only playback

The user intentionally signs in, selects the Mi Home region, discovers a camera and presses Prepare while online. Normal playback/reconnect uses cached credentials and direct LAN transport.

- Playback accepts literal RFC1918 IPv4 camera addresses (10/8, 172.16/12, 192.168/16), no hostname, explicit port, URL path or fragment. Require the Xiaomi user/region, device ID and model; do not trust injected connection credentials.
- The engine validates resolved source identity and uses the latest prepared camera only. HD/SD share that camera identity, with subtype/channel/audio/transport parameters applied to the prepared source.
- Normal cloud request cooldown: 20 seconds. Ordinary cloud failure or interrupted cloud action: 15 minutes. Recognized security/rate-limit/account response: 24 hours. Verification session window: five minutes.
- Only one guarded cloud action at a time. A durable non-credential cooldown file survives engine restarts; write conservative cooldown **before** invoking cloud operations. Missing or unreadable state must not become a way around protection (a fresh installation can initialize state).
- Surface 409 (request/challenge conflict), 429 (cooldown) and 423 (security lock) appropriately. Honor Retry-After. Do not attempt to circumvent a lock; advise the user to check the account in official Mi Home if needed.
- Upstream patches also preserve stale cloud-client invalidation, CS2 peer validation and rejection of HTTP security/rate-limit responses. Never relax these protections for faster startup.

### 3.6 Target architecture (not yet implemented)

~~~mermaid
flowchart TD
    Compose["Compose Material 3 UI / accessible onboarding"] --> VM["ViewModels / explicit state"]
    VM --> Session["Camera session manager / foreground engine service"]
    Session --> IPC["App-private control IPC"]
    Session --> Warm["Warm / cool policy and reconnect"]
    IPC <--> Engine["go2rtc: local camera transport"]
    Warm --> Engine
    Engine -->|"Private media transport / measured format"| Decode["Native MediaCodec / Media3 hardware decode"]
    Decode --> Surface["Video surface / PiP / background audio"]
    Engine -->|"Bounded encoded GOP buffer (if feasible)"| Capture["Poster / snapshot / clip / instant replay"]
    Vault["Keystore-encrypted store"] <--> Session
    Benchmark["TTFF / latency / power benchmarks"] -.-> Decode
~~~

The media transport and container are decisions to be made from Phase 0/2 measurements, not a predetermined protocol. Media3 is a candidate, not a guarantee of lower latency than the current path. Verify fragmented MP4/elementary stream support, codec configuration, timestamps, keyframes, audio, H.265 capability and private IPC feasibility before switching. Keep fallback behavior explicit. Native playback must eventually remove the legacy TCP media listener; do not solve a transport problem by exposing another unauthenticated port.

## 4. Implementation status and evidence

**Last validated implementation:** v0.1.9 at a6a5822, [CI run 46217330662](https://github.com/shbhmprdhi/MiCAMGo2rtc/actions/runs/46217330662), completed successfully on 29 November 2026. The README is a snapshot; check the actual PR head and latest CI whenever resuming.

| Requirement | State at baseline | Evidence / limitation |
| --- | --- | --- |
| Maintained upstream patch series | Validated | CI checks and applies pinned patches. |
| Kotlin / AndroidX | Validated | Kotlin Activity, AndroidX Activity/WebKit; Java migration/diagnostics helpers remain. |
| Gradle wrapper and single-source versions | Validated | Wrapper verification, pinned distribution checksum, version catalog and CI. |
| Foreground engine supervisor | Validated on API 35 emulator | Startup and child-process kill/recovery smoke test. |
| Private Unix control and origin-restricted bridge | Validated on emulator | Readiness, bridge handshake, negative TCP route checks. |
| Keystore encrypted vault component | CI coverage | Android instrumentation covers round-trip, tamper rejection, nonce randomness and missing-key failure. |
| Encrypted engine configuration / RAM-only config | Validated in CI | Go RAM config regression, encrypted channel startup, vault file/no-legacy-YAML check and engine recovery. Actual Xiaomi login and migration on existing physical installs not yet proven. |
| Full removal of TCP media listener | Pending | Transitional WebView MSE/WebRTC path remains. |
| Phase 0 real-device benchmark | Pending | No defensible real-camera latency/battery baseline recorded yet. |
| Native hardware playback / performance work | Pending | Current WebView player remains; device-dependent decoder support. |
| Intelligent warm policy | Pending | Existing manual preload only. |
| Phase 3 UI and features | Pending | Existing basic UI; no Compose, multicamera, native PiP, gallery, replay, widgets or talk/PTZ implementation claimed. |
| Phase 4 production readiness | Partial | Existing build/signature/unit/emulator checks; physical-device matrix and production release work pending. |

The latest successful CI verified wrapper integrity, Java tests, Go registration/RAM config/media-route/cloud-guard/offline tests, native ARM64 and x86_64 builds, APK signature, Android API 35 startup, encrypted configuration channel, private control and WebView handshake, child-process crash recovery, and artifact upload. It is not a substitute for real camera playback or migration testing.

### 4.1 Development history

| Commit | Change |
| --- | --- |
| 3e8247e | Converted Python upstream rewriting to maintained Go patches; first CI pass. |
| d6a45ae | Kotlin/AndroidX and wrapper/version migration; initial startup regression. |
| 6334dc2 | Foreground service, working configuration restoration, crash recovery; CI passed. |
| bdd2b47 | Private Unix control and narrowed TCP media route. |
| f42e2f5 | WebView bootstrap fixes and Keystore vault component. |
| 22a1123 | Android runtime/instrumentation compatibility; CI passed. |
| a6a5822 | Integrated encrypted vault with RAM-only engine configuration; CI passed. |

Prior failures were fixed on the feature branch; do not treat their artifacts as validated. No merge to main or production release is implied by a successful PR run.

## 5. Performance plan and acceptance criteria

### 5.1 Phase 0 — Measure first

Test identical camera, quality, network and device conditions for MSE, WebRTC and candidate native paths. Measure cold start (engine/config/stream not running), prepared cold stream, warm stream, reconnect, and first frame after app resume. Clearly distinguish explicit cloud preparation time from LAN playback time.

| Metric | Definition / proposed target |
| --- | --- |
| TTFF | User action to first actually rendered frame; not API readiness, decoder initialization or first packet. Record median and p95, sample count, device, codec, resolution, GOP and network conditions. |
| Warm TTFF | Proposed target <= 300 ms where hardware/network permit. |
| Cold LAN TTFF | Proposed target <= 2 s after credentials are already prepared; not including user authentication. |
| Live latency | Proposed target <= 500 ms where camera/protocol permit. Use reproducible glass-to-glass measurement. |
| Transcoding | Zero for supported hardware playback fast path. |
| Smoothness | Rendered/dropped frames, decoder failures, jitter, packet loss and reconnect frequency. |
| Resources | CPU, memory, power/battery drain, Wi-Fi usage and thermal state for idle/cool, warm, fullscreen and multiple streams. |

These are **proposed engineering targets**, not measured results or guarantees. Revise using real data, including camera keyframe interval and native decoder behavior. Log sanitized measurements; never include source URLs or account credentials. Add Android Macrobenchmark for UI/player startup and separate real-camera integration measurements; an emulator without a real camera cannot establish camera TTFF.

### 5.2 Phase 2 — Native path and session optimization

- Benchmark a native MediaCodec/Media3 candidate against existing MSE/WebRTC. Select the best supported path by TTFF, latency, decoder stability and power; prioritize H.265/H.264 hardware passthrough, not forced transcoding. Detect unsupported codec/profile and offer clear SD/fallback behavior.
- Design a private media handoff with bounded buffers, backpressure, proper codec configuration and timestamps, and verify complete TCP listener removal.
- Implement a user-controlled warm-session setting. Warm only on the trusted/home Wi-Fi when likely to be used and permitted by the user, battery and thermal policy; otherwise cool/release camera, buffers and wake locks. Handle network switches and app lifecycle. No background cloud refresh.
- Use a bounded rolling encoded GOP/keyframe buffer and optional poster for fast visual startup; avoid indefinite memory growth and display stale poster as stale, not live.
- Reconnect using bounded exponential backoff and jitter. Detect stalls without needless reconnects; handle LAN IP change through safe local mechanisms or explicit user recovery. Adapt HD/SD with hysteresis to avoid oscillation; never trigger automatic cloud login.
- Support native PiP, optional background audio and explicit stop controls with appropriate foreground-service/media-session behavior. Keep the screen awake only when required and user-controlled.
- Add repeatable TTFF, reconnect, decoder, buffer and resource regression checks to CI; distinguish emulator/synthetic results from physical camera results.

### 5.3 Phase 3 — Product experience

- Compose Material 3 UI, dynamic colors when supported, light/dark/AMOLED choices, responsive tablets/landscape, clear HD/SD controls, gestures, haptics and accessible semantics, touch targets and contrast.
- Guided region-aware onboarding, clear verification/cooldown state, camera selection and manual recovery. Never ask for credentials outside the local app or diagnostic exports.
- Multicamera list with low-cost thumbnails and focused fullscreen player, live stats, resource-aware concurrent streams, PiP, background audio and configurable keep-awake.
- Snapshot, short clip and gallery, optional last-30-second replay from a bounded buffer only if device headroom permits. User-controlled local storage, retention, permissions and clear failure behavior.
- Home screen widget, Quick Settings tile, shortcuts/deep links with safe navigation and no credential-bearing intents. Talk/PTZ only where camera/protocol capabilities are confirmed.
- Encrypted, authenticated import/export (explicit user consent, appropriate portable key/passphrase strategy, no raw Keystore key export), sanitized diagnostics and user-visible error recovery.

### 5.4 Phase 4 — Hardening and release

Test across supported Android versions, ARM64 phones/tablets and x86_64 emulator; multiple Xiaomi models, codecs and audio profiles; Wi-Fi loss/switch, IP changes, screen off, Doze, rotation, resume, foreground-service stop, process death, reboot and low-memory/thermal conditions. Include fresh install and same-signed upgrade/migration, missing or invalid Keystore key, corrupt config, vault/IPC loss, cloud cooldown persistence, offline playback with WAN disabled, unauthorized control/media access and TCP removal verification.

Expand Go unit/integration, Kotlin unit/instrumentation, Compose UI and emulator tests; run real-device latency, battery and soak tests. Release only after documented gates, reproducible versioned signed APK, checksum, changelog, upgrade/rollback guidance and known limitations.

## 6. Repository and build guide

~~~text
app/src/main/java/com/homecam/local/
  MainActivity.kt, EngineService.kt
  ControlBridge.kt, EngineControl.kt
  CredentialVault.kt, VaultChannel.kt
  ConfigMigration.java, Diagnostics.java
app/src/androidTest/          Android instrumentation
engine/                     Go entrypoint, RAM config, vault, cloud guard, offline and route code/tests
patches/go2rtc/              Versioned patches against the pinned upstream
web/                        Interim bundled WebView UI
tests/                      Standalone Java / Go regression tests
scripts/                    Patch application, APK signing, emulator smoke/instrumentation
gradle.properties           Canonical app + upstream versions/commit
gradle/libs.versions.toml   Dependency and plugin versions
.github/workflows/android.yml
~~~

### 6.1 Download and install

**V2 installation rule (alpha04 onward):** use the artifact named **HomeCam-Android-Update** from a successful trusted push on [v2/instant-view](https://github.com/shbhmprdhi/MiCAMGo2rtc/actions?query=branch%3Av2%2Finstant-view), never HomeCam-CI-Only-Debug or old PR debug artifacts. The stable APK keeps the package ID com.homecam.local, the existing main signing certificate (SHA-256 2338c560e1520bea50f2d4d4ec20f03bd35f4ec1c409f1957a7e319014d4ffe2), and increasing version codes. Install over the existing same-signed app without uninstalling or clearing data. See signing section below.

Open [Actions → Build HomeCam APK](https://github.com/shbhmprdhi/MiCAMGo2rtc/actions/workflows/android.yml), select a successful run for the desired branch and commit, then download the HomeCam-Android artifact. Extract the ZIP and install the matching APK. GitHub may require sign-in to download artifacts, and artifacts may expire. Enable installation from your download app if prompted. CI PR artifacts use debug signing; successive keys may differ.

For the documented baseline, see [successful v0.1.9 run](https://github.com/shbhmprdhi/MiCAMGo2rtc/actions/runs/46217330662). The latest successful build is not necessarily a released version.

### 6.2 Build from source

- JDK 17, Android SDK platform/build-tools 35, compatible NDK with Android API 26 cross-compilers, Go version specified by pinned upstream go.mod.
- Use checked-in Gradle 8.11.1 wrapper (./gradlew or gradlew.bat). CI validates the wrapper JAR and distribution checksum. Do not use a floating Gradle or upstream version.
- Follow [.github/workflows/android.yml](.github/workflows/android.yml) for the full reproducible build. It checks out the pinned go2rtc source, applies patches, copies HomeCam engine overlays/tests and player assets, runs tests, then cross-compiles Android PIE executables into app/src/main/jniLibs/arm64-v8a and x86_64 with 16 KiB page alignment.
- After the engine and assets are prepared, run ./gradlew --no-daemon :app:assembleDebug. A Gradle-only build without the engine/assets is not a complete working HomeCam APK.
- The upstream source is compiled in CI, not downloaded to the device. No third-party precompiled camera engine is used. Upstream license is packaged in the APK. [Android port reference](https://github.com/artt652/go2rtc-android); the executable is packaged in the native library directory to avoid modifying Go's standard library exec behavior.

### 6.3 Upstream patch maintenance

See [patches/go2rtc/README.md](patches/go2rtc/README.md). Current patches:
- 0001-xiaomi-local-only-cloud-guard.patch — local-only playback and account protection.
- 0002-private-control-listener.patch — private Unix listener and narrow legacy TCP routes.
- 0003-ram-only-config.patch — RAM configuration and encrypted persistence hook.

CI uses scripts/apply-upstream-patches.sh with git apply --check before applying each patch. Update pinned version/commit in gradle.properties, regenerate/review patches against the new revision, and test on clean upstream source. Never skip a failed patch, revert to brittle Python string replacement, or bypass account protection to make CI green. Engine overlays remain in engine/.

### 6.4 Signing and upgrades

**V2 update signing:** a trusted push or manual run on main or v2/instant-view in the original repository must use the existing HOMECAM_SIGNING_KEY secret. If absent or the signer fingerprint differs from the previously published signed main APK, fail rather than silently producing a replacement debug build. PR builds are CI-only and never receive the secret. The signed artifact includes a certificate report and SHA256SUMS.txt. The signed upgrade regression installs the previous signed main APK from [run 46033551408](https://github.com/shbhmprdhi/MiCAMGo2rtc/actions/runs/46033551408), then updates with adb install -r, checks firstInstallTime/UID, and smoke-tests vault startup. The reference artifact expires on 25 February 2027; replace it with a retained older signed baseline when needed. This verifies package-level upgrade and startup, not actual Xiaomi login preservation with real account data. A previously installed ephemeral debug APK cannot be upgraded using a different signing key; the original private signing key would be needed. Preserve existing app data until a recovery path is confirmed; never publish a debug signing key or weaken Android signature verification.

For persistent release signing create an Actions repository secret HOMECAM_SIGNING_KEY with a JSON object containing password and keystore (base64 PKCS12, alias homecam). Keep a private offline backup. Never commit, paste into chat, log, or rotate the key casually. Trusted non-PR builds can sign a non-debug APK with this key; PRs never receive it. Without it, the workflow explicitly uses a temporary debug APK.

Android only allows in-place upgrades signed with the same key and package ID and compatible version code. A differently signed APK may require uninstall/reinstall, losing local app data and credentials; do not advise uninstall without explaining that loss. Verify signatures and SHA256SUMS.txt. Do not label a debug-signed CI artifact as a production release.

## 7. Testing, troubleshooting and diagnostic workflow

### 7.1 Existing automated tests

- tests/ConfigMigrationTest.java and DiagnosticsTest.java: legacy formatting, preserved registration/login state, diagnostic allowlist, bounded log buffer and secret exclusion.
- tests/homecam_registration_test.go: upstream YAML registration/persistence regression.
- engine/offline_test.go, cloud_guard_test.go: offline identity/cache restrictions and durable cloud protection.
- engine/control_routes_test.go: narrow media routes and rejection of control traffic over TCP.
- engine/ram_config_test.go: RAM configuration and acknowledged persistence, failure handling and disallowed configuration sections.
- CredentialVaultTest.kt: Keystore encryption round-trip, randomized ciphertext, tampering and missing key failure.
- scripts/smoke-android.sh: install, launch, encrypted vault presence/no plaintext YAML on fresh debug startup, private control readiness, TCP denial, UI handshake, engine kill/recovery.
- scripts/test-android.sh: debug Android instrumentation.
- CI: upstream patch check, JS syntax, Java/Go tests, two native ABIs, APK assembly and signature, API 35 emulator, artifact and checksum.

### 7.2 First real-camera test

1. Install a validated APK on an Android device; connect to the same trusted Wi-Fi as the camera. Keep internet for explicit Xiaomi sign-in and preparation.
2. Open Camera setup, sign in, finish verification if asked, choose the same region as Mi Home (e.g. India i2/in), find and select the camera.
3. Press Prepare offline camera while online. Respect cooldown messages. Never repeatedly submit login or preparation.
4. Test HD and SD in MSE and WebRTC. Compare first rendered-frame time, resolution, smoothness, mute and fullscreen.
5. Disable WAN access while retaining local Wi-Fi; verify playback and reconnect without cloud calls. Test manual Keep camera preloaded after successful playback.
6. Test background/resume, screen rotation and engine restart. After engine restart expect the prepared session to need manual online preparation again; saved account/registration should survive.
7. For upgrade testing use the same-signed prior build, preserve existing configuration, verify migrated encrypted state and no newly created plaintext YAML, then confirm actual login/discovery/playback.
8. Capture device/Android version, camera model (not account/device identifiers), codec, resolution, playback mode, first-frame time, symptoms and sanitized diagnostics. Compare repeated runs; do not send private credentials.

### 7.3 Troubleshooting principles

- Startup failure: check Actions logs, API/bridge readiness and sanitized diagnostics; do not change security policy just to make the player load.
- WebView feature missing: update Android System WebView; do not fall back to unrestricted control calls.
- Offline credentials not prepared/expired: user explicitly prepares again online after any applicable cooldown.
- Security/cooldown warning: honor wait period, check official Mi Home if appropriate; no brute-force retry or fallback cloud route.
- No video/codec error: try supported quality and playback mode, record device decoder capability; don't infer that all H.265 is unsupported.
- Vault/key failure: do not overwrite ciphertext or silently discard credentials. Provide safe, explicit recovery before production. Legacy file deletion is not secure erase.
- For debug build issues, include exact commit, run link, sanitized logs and reproduction steps. Never publish raw YAML, tokens, passwords, camera URLs or raw engine output.

## 8. Handoff — continuing development in a new chat

This README intentionally contains the project intent and engineering context so a new contributor or chat does not need the earlier conversation.

**Next priority at the v0.1.9 baseline:** close remaining Phase 1 security work and start Phase 0/2 measurement and native playback investigation. The latest encrypted configuration build is green; actual camera/upgrade behavior still needs verification. TCP media removal is pending, not complete.

Recommended continuation order:

1. Read this README, inspect the latest PR head, relevant source and actual CI jobs/logs. Check whether the documented baseline has been superseded. Never assume main contains the draft PR.
2. Validate any newer changes before adding more. If CI is red, diagnose/fix the failure first; do not weaken tests.
3. Review migration/key failure handling and verify encrypted persistence with synthetic update/restore tests and a physical same-signed upgrade when available.
4. Collect the Phase 0 real-device MSE/WebRTC baseline; record results with reproducible methods and no secrets. If real camera hardware is unavailable, document the blocker and implement synthetic benchmark infrastructure without inventing results.
5. Prototype the native decode path and private media transport, benchmark against baseline, then remove the transitional TCP listeners with negative access tests.
6. Implement Phase 2 warm/cool, buffers, reconnect, adaptation and Macrobenchmark, then proceed to Phase 3 and 4 according to requirements.
7. Keep changes incremental on the working branch/PR, with descriptive commits, updated tests and README. Check the latest CI result, give exact links/SHAs, distinguish implemented from verified, and state real-device limitations. No automatic merge/release without explicit direction.

Suggested prompt for a new chat:

> Continue developing https://github.com/shbhmprdhi/MiCAMGo2rtc. Read README.md on the current working PR branch first, check the latest PR and CI results, inspect the relevant code, fix any failures, then implement the next uncompleted requirement. Preserve local-only playback, Xiaomi account protection, encrypted credentials and private IPC. Keep the README and tests updated, commit incremental changes, and report the exact validation status. Do not claim real-device performance without measurements.

**Documentation maintenance rule:** Every material change should update the relevant architecture, requirement status, decision, validation evidence or next action in this README (or clearly linked supporting docs). Keep the README the entry point and remove obsolete contradictory statements. Record proposed targets as targets, not achieved results.

## V2 development snapshot — 0.2.0-alpha01

First incremental backend change: stable per-camera hashed IDs (account/region/device/model), private camera registry endpoint, one acknowledged vault write for both HD/SD profiles and label, independent bounded RAM-only sessions, and strict registered media names. Existing legacy registration is read as a fallback without deleting it. The user-facing native two-camera dashboard, automatic playback and persistent/warm session policy are **not yet delivered**. The prior v0.1.9 branch remains unchanged. CI and physical-camera tests are required before claiming two live feeds. Next: native shell, independent auto-connect/player adapters, physical model-specific resolution investigation and safe opt-in instant view.

### V2 increment — 0.2.0-alpha02

The native Activity draws a responsive startup shell before engine initialization completes, and a redesigned compatibility dashboard displays all registered camera cards. Ready cameras autoplay independently; missing/expired credentials are shown on their own cards, with explicit online preparation only. Registration supports adding multiple cameras without replacing earlier entries. Each camera owns its retry state, frame watchdog and sequential automatic MSE/WebRTC fallback (MSE first as the existing default, not a measured winner). Normal controls are fullscreen and audio; diagnostics/setup are separate. Actual decoded dimensions and first-frame timing appear per card. Backgrounding pauses playback; the opt-in warm policy and session persistence after engine death remain unfinished. Local control uses separate bounded workers and short timeouts; cloud operations keep their guard and longer timeout. The native shell first-draw and dashboard-ready logs are distinct from actual video TTFF. Node policy tests and Go encrypted multi-camera registration tests are included. The live dashboard is still a WebView compatibility implementation; Compose/native decoder/private media transport and real-camera/2K validation are next, not claimed complete.

### V2 increment — 0.2.0-alpha03

Alpha02 [CI passed](https://github.com/shbhmprdhi/MiCAMGo2rtc/actions/runs/46232765347). This increment implements experimental local quality selection: compatible prepared MISS sessions expose derived RAM-only quality-3 and auto aliases alongside existing HD/SD. No extra cloud requests and no raw credential data in aliases. A per-camera sequential probe tries quality 3, existing HD, auto, and SD (where present), with MSE/WebRTC transport fallback on failures. The first confirmed 2304×1296-or-higher pixel count ends probing; otherwise the highest measured decoded pixel count wins, including the current low-resolution stream. Each successful candidate is observed for two seconds after first rendered frame; failed candidates are bounded by the existing frame watchdog. There may be temporary interruptions and additional initial connection time while probing; the best selection is retained in the current dashboard session, not persisted across process restart. The active player displays actual decoded dimensions and logs sanitized quality/dimension events. This is an experimental probe, not a proven model-specific 2K mapping. Native H.265 MediaCodec/Media3, physical tests and persistent quality/session preferences remain pending. Do not force numeric quality on legacy or special Dafang/Xiaofang protocols. No automatic cloud preparation.

If a previously selected profile becomes unplayable, the per-camera controller tries available transports, rejects that profile for the current session and re-evaluates remaining lower/alternative profiles. It does not loop indefinitely on a failing high-quality stream. A manual retry can restart the bounded search.

### V2 increment — 0.2.0-alpha04 (update continuity)

Alpha03 [latest CI passed](https://github.com/shbhmprdhi/MiCAMGo2rtc/actions/runs/46234723808). Earlier PR artifacts were signed by different ephemeral debug certificates, causing Android install/update rejection. Existing main run 46033551408 used the persistent HomeCam signing certificate. This increment enables trusted v2 branch signed builds, pins the established certificate, distinguishes signed user artifacts from PR-only debug artifacts, and adds the same-signed upgrade regression. No package ID or Android Keystore alias change. CI must verify that the existing repository secret still works; no credentials or signing key material is checked into the repository.
