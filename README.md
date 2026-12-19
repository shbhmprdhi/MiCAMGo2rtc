# MiCam for Android

Open Home for live previews on the local network. Tap a camera for fullscreen video, use Recordings to find a clip, or open Me for account settings, updates and diagnostics. The phone can host the hotspot. No computer is required.

[Testing releases](https://github.com/shbhmprdhi/MiCAMGo2rtc/releases) · [Build checks](https://github.com/shbhmprdhi/MiCAMGo2rtc/actions/workflows/android.yml) · [Alpha74 archive](https://github.com/shbhmprdhi/MiCAMGo2rtc/tree/archive/alpha74-build84)

## Install or update

On an existing installation, open **Me → Check for updates** and confirm Android’s installer. Keep the app installed and keep its data. First-time users can download the signed APK from the newest published testing release. The release tag carries a numeric build code. Update checks verify the package, version, size, SHA-256 and signing certificate.

Initial camera registration and credential renewal need Xiaomi services. Live viewing uses saved credentials and the local camera address. A phone using cellular data can still reach cameras on its own hotspot. A connection failure after rejoining can also mean the address changed.

## Measure a launch

1. Launch the app and stay on Home until both previews appear or 30 seconds pass after the dashboard opens.
2. Open **Lab → Last launch and preview times**. Copy the short result, or choose **Details** for the longer performance report. Leaving Home early interrupts the sample.
3. For an offline comparison, use already prepared cameras. Keep the hotspot and both camera connections up while the phone has no internet path. Stop any transfer safely before force-stopping only the viewer. Reopen it once and repeat the measurement. Restore the normal network afterwards.

The clock starts with Android Activity creation. The first Activity in a process can follow an earlier service start. A frame callback measures the player’s first frame, not optical delay. The launch network is a snapshot. Check that both pictures advance and that the hotspot stayed connected before drawing conclusions. The test opens no additional camera session and does not upload its results.

## Architecture

| Area | Responsibility |
| --- | --- |
| [Android home](app/src/main/java/com/homecam/local/PhoneHome.kt) | Native navigation, fullscreen layout and on-device launch results |
| [Launch observation](app/src/main/java/com/homecam/local/LaunchTrial.java) | Monotonic timing, completed, interrupted, empty and timed-out runs |
| [Viewer](web/) | Bundled Android WebView playback surface, account controls and player comparison |
| [Camera engine](engine/) | Pinned go2rtc overlays, local Xiaomi transport, session guards and private media |
| [Recordings](app/src/main/java/com/homecam/local/ArchiveLab.kt) | Foreground SD catalogue, historical previews and original-file playback |
| [Updates](app/src/main/java/com/homecam/local/AppUpdater.kt) | Existing signed testing channel and in-place installation |

The native Media3 player remains experimental. The regular player keeps independent live feeds, SD previews, maximum-quality fullscreen, gestures, audio and PTZ. Recording work yields to live use. Time Capsule remains a manual pilot. Check that recordings are recoverable before relying on an external copy. No scheduled backup or rolling deletion is enabled by this release.

## Development

Use the [Android workflow](.github/workflows/android.yml) for the complete build. Gradle alone does not generate the embedded Go binaries or the bundled player assets. The [app version and upstream pin](gradle.properties) and the workflow define the toolchain. Only the trusted main workflow signs, checks both upgrade baselines and publishes the testing APK, update metadata and verification files. Do not install unsigned branch artifacts over a signed app.

[Security](SECURITY.md) · [Contributor instructions](AGENTS.md) · [Engineering decisions](docs/agent/DECISIONS.md) · [Camera evidence](docs/agent/EVIDENCE.md) · [Recording research](docs/agent/RDT_EVENT_EVIDENCE.md)

The [original source and development history](https://github.com/shbhmprdhi/MiCAMGo2rtc/tree/f97c6538fc6cc3aa2120fdc21d84e254016aacb4) remain available for comparison. An older APK cannot be installed as an ordinary downgrade. A compatible rollback requires a newly signed build with a higher version code.
