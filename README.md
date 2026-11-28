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

Credentials are entered locally; the token and camera URLs are held in private app storage, with Android backup disabled. No analytics, public STUN, public listener, recording, or transcoding. The Go process is stopped on normal app exit and monitors its parent; Android may suspend/kill it in the background. A foreground service for continuous preload is intentionally not included yet. H.265/WebRTC playback and Xiaomi connectivity require real-device verification. This is an experimental debug APK, not a hardened production client.

## Implementation

Kotlin AndroidX Activity + WebView, Android NDK/cgo PIE engine, local HTML/JS, official go2rtc APIs. Source is compiled in GitHub Actions, not downloaded onto the device. [Android port reference](https://github.com/artt652/go2rtc-android); we avoid the standard-library exec fallback because the executable is packaged in the native library directory. Upstream license is included in the APK. No third-party precompiled camera engine is used.

## Persistent APK signing (v0.1.3+)

Create an Actions repository secret named `HOMECAM_SIGNING_KEY` containing a JSON object with `password` and `keystore` (base64-encoded PKCS12 file with alias `homecam`). Keep a private offline backup; never commit the secret, keystore or password. The workflow signs a non-debug APK with this key on trusted main builds and verifies the certificate before emulator testing. Without the secret, CI explicitly produces a temporary debug APK. Pull requests never receive the signing key. The first installation signed with a new key cannot upgrade older APKs signed with different keys; uninstall once and sign in again. Later versions signed with the same key and package ID retain app data. Do not rotate or lose the key.

## Updating go2rtc

HomeCam-specific upstream changes are maintained as [versioned patches](patches/go2rtc/README.md). CI checks and applies the patch series against the pinned checkout before compiling.

## Reproducible Gradle build

Use JDK 17 and the checked-in Gradle 8.11.1 wrapper (`./gradlew` or `gradlew.bat`). The distribution checksum is pinned and CI validates the wrapper JAR. `gradle.properties` defines the app version name/code and go2rtc version/commit; `gradle/libs.versions.toml` defines dependency and plugin versions. The Android workflow compiles the embedded engine before assembling the APK. The existing Java migration and diagnostics helpers remain temporarily to preserve their standalone regression tests.
