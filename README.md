# HomeCam — Android v0.1

Experimental standalone Android camera viewer, based on [go2rtc](https://github.com/AlexxIT/go2rtc) (version and commit pinned in `gradle.properties`). No Termux, PC, root or separate server is required at runtime. The Android app launches the Go engine bundled as a native executable, bound to a random loopback port with a random private URL path. The local UI uses the upstream VideoRTC player and Xiaomi integration.

## Build and install

Open Actions → Build HomeCam APK → latest run → Artifacts → HomeCam-Android. Extract the ZIP and install the debug APK. ARM64 and x86_64 are supported, Android 8+ (API 26). Enable installation from your download app if prompted. This debug build is not a production-signed release; successive CI debug keys may differ.

## First test

1. Connect the phone to the same trusted Wi-Fi as the camera. Keep internet access for Xiaomi's cloud key requests.
2. Open HomeCam, expand Camera setup, sign in and complete verification if asked.
3. Choose the same region as Mi Home, find cameras, and select yours.
4. Test MSE (default) and WebRTC, HD/SD, mute and fullscreen. Enable Keep camera preloaded after the first successful playback.
5. Reconnect to compare first-frame time, then leave and reopen the app. Report the mode, resolution, first-frame time and any error (never send tokens or credentials).

Credentials are entered locally; the token and camera URLs are held in private app storage, with Android backup disabled. No analytics, public STUN, public listener, recording, or transcoding. The Go process runs in a user-started foreground service with a Stop notification action and bounded automatic crash recovery. Finishing the Activity or removing its task stops the service; Android may still stop the app. The foreground service does not automatically prepare Xiaomi credentials or authenticate to the cloud. Warm-session policy is not yet implemented. H.265/WebRTC playback and Xiaomi connectivity require real-device verification. This is an experimental debug APK, not a hardened production client.

## Implementation

Kotlin AndroidX Activity + WebView, Android NDK/cgo PIE engine, local HTML/JS, official go2rtc APIs. Source is compiled in GitHub Actions, not downloaded onto the device. [Android port reference](https://github.com/artt652/go2rtc-android); we avoid the standard-library exec fallback because the executable is packaged in the native library directory. Upstream license is included in the APK. No third-party precompiled camera engine is used.

## Persistent APK signing (v0.1.3+)

Create an Actions repository secret named `HOMECAM_SIGNING_KEY` containing a JSON object with `password` and `keystore` (base64-encoded PKCS12 file with alias `homecam`). Keep a private offline backup; never commit the secret, keystore or password. The workflow signs a non-debug APK with this key on trusted main builds and verifies the certificate before emulator testing. Without the secret, CI explicitly produces a temporary debug APK. Pull requests never receive the signing key. The first installation signed with a new key cannot upgrade older APKs signed with different keys; uninstall once and sign in again. Later versions signed with the same key and package ID retain app data. Do not rotate or lose the key.

## Updating go2rtc

HomeCam-specific upstream changes are maintained as [versioned patches](patches/go2rtc/README.md). CI checks and applies the patch series against the pinned checkout before compiling.

## Reproducible Gradle build

Use JDK 17 and the checked-in Gradle 8.11.1 wrapper (`./gradlew` or `gradlew.bat`). The distribution checksum is pinned and CI validates the wrapper JAR. `gradle.properties` defines the app version name/code and go2rtc version/commit; `gradle/libs.versions.toml` defines dependency and plugin versions. The Android workflow compiles the embedded engine before assembling the APK. The existing Java migration and diagnostics helpers remain temporarily to preserve their standalone regression tests.

## Engine supervisor

The foreground service uses Android's `connectedDevice` type for the external LAN camera. It starts from the visible Activity, never from a boot receiver or background job, and is not sticky after Android kills the app. Up to five consecutive failures are allowed with jittered backoff; a minute of stable runtime resets the budget. After a crash, the Activity reloads the new private loopback origin. The existing in-memory camera session credentials may need manual preparation again; recovery never silently makes a cloud request. The existing TCP/WebSocket playback remains until the private IPC and native player migration. The debug emulator smoke test kills the child and verifies recovery to the login screen.

## Private control transport

The supervisor opens a filesystem Unix socket in the app-private engine directory. Kotlin sends bounded HTTP/1.0 control requests through Android LocalSocket. The origin-restricted AndroidX WebKit message listener replaces console-message commands and direct HTTP calls from the WebView. The TCP listener is transitional: it accepts only the three bundled player assets and the named HD/SD media WebSocket, with an origin check. Account, stream registration, prepare, and preload routes are blocked over TCP. Android System WebView must support WEB_MESSAGE_LISTENER; there is no insecure fallback. The remaining media listener and plaintext private configuration are not yet removed; credential encryption and native media transport are follow-up work.

The legacy player's three static assets are also packaged in the APK and served by WebView interception at the existing per-process origin. The page starts its private-control handshake after document commit. The Android smoke test checks the private socket, blocked TCP control routes, WebView handshake and crash recovery.

The Keystore-backed credential vault component and Android instrumentation tests are present, but the engine still uses its existing private YAML until the next migration step. Do not interpret this intermediate build as encrypted credential persistence.

## Encrypted engine configuration (v0.1.9)

The service migrates legacy private YAML into the AES-256-GCM Keystore vault, commits ciphertext before unlinking the old file, and transfers the initial configuration over a dedicated mode-0600 filesystem Unix socket. Go loads it into RAM before initializing modules. Each configuration mutation sends a bounded snapshot over that channel and waits for the Android vault write acknowledgement. Losing the channel stops the engine and restores the last committed snapshot on restart. No plaintext configuration file is created on normal starts; the cloud cooldown state remains a separate non-credential file. Legacy deletion is not forensic secure erase. Only app-owned YAML sections are accepted; a missing or invalid key fails closed. TCP media transport remains transitional. Real camera login and device-upgrade migration still need validation.
