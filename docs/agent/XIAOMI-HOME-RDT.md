# What makes the Xiaomi Home SD grids feel fast?

Research note · 18 December 2026 · Android · Playback → SD card → hour and clip grids

**First experiment.** Test a single open session serving successive images, with one request in flight, alongside the same requests with a fresh session each time. Measure the first visible row separately from loading everything. Test request priority separately by jumping to a different row. These choices follow independent evidence for a shared stream client, a serialized picture loader and a newest-first image queue. No evidence yet requires simultaneous camera reads.

## Evidence and boundaries

| Evidence | What it supports | What remains unknown |
|---|---|---|
| Xiaomi India [specifications][model] and [FAQ][faq] | MJSXJ18CM, 2.4 GHz, local microSD recording during Internet disruption, no advertised cloud storage for this model | Whether the installed app can browse without Internet, where any particular preview came from |
| [029b06 device spec][spec] | Device family, card capabilities and camera controls. The snapshot URL entry belongs to the Alexa service. | Historical JPEG selection, supported RDT commands and wire layout |
| [Public Xiaomi camera SDK][sdk] and [camera demo][demo] | Connection state, separate P2P and RDT methods, callback registration, a demo sending command 6. [Fixed-channel selection][fixed] is a device option. | Some functions are stubs. A public API is insufficient to infer current runtime scheduling. The [timestamp frame filter][filter] alone does not establish bulk historical retrieval. |
| [Archived Xiaomi Home 6.10.702, build 64656][manifest] for Android | One concrete historical way Xiaomi handled SD timelines and images | The archived code is decompiled and contains reconstruction errors. The version installed on the phone is unknown. No claim of line-for-line accuracy, current version parity, or exact 029b06 behavior. |
| Independent [C100 observations][c100] and [multi-model viewer][viewer] | A reliable data path for recording lists and files, separate from the live elementary streams. Multiple models use different channel and index conventions. | Reuse lifetime, body lengths, supported commands and preview semantics for 029b06 need device evidence. |

No code from the archived client or the existing viewer is incorporated in Preview Lab. The standalone Android project can build with its own settings and Gradle 8.11.1. Its only inputs are generated fixtures, adjustable model costs and a local video the user chooses.

## A historical Android path, reconstructed by function

1. The [recording manager][manager] checks for an already connected stream client and asks for the timeline. It also has a distinct [event request][events]. A recording index establishes availability. It does not by itself show a picture.
2. The [image-loader setup][setup] chooses between two downloaders, sets last-in-first-out order, enables two cache options and chooses an RGB565 default. The [memory path][memory] and [disk path][disk] explain those flags. This is evidence for reuse and giving recent work priority. LIFO alone does not guarantee that the visible row wins.
3. The [extended loader][loader] routes a device-and-time image differently from a cloud image. Its synchronized picture path selects by time in seconds, attaches a picture listener and submits command 5. Although its executor has three workers, this particular path waits for a result inside a synchronized method. A three-worker pool does not demonstrate three simultaneous camera transfers.
4. The [device manager][device] can reuse a device object. The [stream sender][sender] submits an RDT message to the stream that is already present. There is no connection setup in this specific picture method. The [alternate downloader][alt] has a separate callback path for the same purpose.
5. The [receiver][receiver] assembles fragments, examines a command, size and status, dispatches a completed response to its listener and resets bookkeeping. Its single assembly state and single picture listener motivate one outstanding picture per session. They do not prove a protocol-wide limit.
6. A separate [independent reader][pump] also describes a single receive loop per physical connection. Multiple independent readers consuming one ordered stream could steal each other's messages.

The software layers answer different questions. A camera service such as MISS manages a connection. A transport such as CS2 carries data. The RDT path handles reliable data exchanges on that session. A command selects the operation. A transport channel, a lens identifier and a command number have different meanings. A JSON array containing 1 through 11 cannot establish eleven interchangeable channels or eleven supported operations.

| Command | Historical intent | Confidence |
|---|---|---|
| 6 | Recording catalogue or timeline | Android recording manager and [independent index reader][index] agree. Time zones, gaps and record flags need model validation. |
| 5 | Picture associated with a recording time | Both historical image loaders agree. Verify two visually distinct completed recordings, including a revisit, before trusting the association. |
| 1 | Original recording data in related implementations | [File reader][index] and C100 evidence. A complete video need not be requested to paint a grid. |
| 11 | Events for a time window | Separate listener in the historical client. Event categories and time boundaries remain unverified. |

No destructive commands, camera enumeration, probing of unknown command numbers or cloud credential handling are required for this research. No current Xiaomi APK was inspected and no user camera was contacted.

## How the experiment separates causes

| Question | Compare | Interpretation |
|---|---|---|
| Is the first picture unusually expensive? | First image against each subsequent image within one session. Compare against one open per image using the same recording keys. | A first-only penalty is consistent with setup. It does not prove the cause without connection timings. |
| Does navigation win? | After nine pictures, jump to the last row with and without reprioritization. | Track time to visible pictures and completed obsolete work. Whole-grid time can stay constant. |
| Is it caching? | First visit, same-view revisit and new-process revisit. Separate memory hits, disk hits and camera reads. | A fast reopen could also be persistent transport. A screen recording alone cannot identify a disk hit. |
| Does drawing dominate? | Compare a local-only decode and draw baseline with validated hardware measurements. | Keep frame scheduling, binding and display milestones distinct. Never subtract unrelated runs as if they shared a clock. |
| Does it depict the correct time? | Compare different completed times with visually distinct scenes and a repeat of the first one. | A stable-looking image or a valid JPEG alone cannot establish its recording identity. |

### Standalone testbench

From the repository root run `bash fresh/check.sh`. Build the independent project with `./gradlew -p fresh assembleDebug` or an equivalent Gradle installation. The test package is separate and has no Internet permission. It cannot read the existing viewer's files or Xiaomi Home's private data.

- **Run phone tests** generates synthetic 640 × 360 JPEGs. It reassembles nine framed responses, exercises 24 and 60 tile grids, scrolls the loaded grid and compares memory and disk reopens. Times start before layout and mark the first draw by which one, nine or all images were bound. Offscreen bindings do not prove offscreen pixels were drawn. The files were just created and may be in the OS page cache. The next new process decodes the same 60 private fixtures once to measure survival. Force-stopping this lab is optional. No force-stop is needed for the other apps.
- **Choose a recording** measures a stationary visible grid. Select the viewer, hour or clip grid, and visit. Use a local 1–20 second clip, beginning with placeholders and ending with at least half a second of steady loaded images. Mark opposite tile centers, select rows and columns, fill and check the marks, then analyze. Individual taps handle irregular layouts. The app samples 12 × 12 center patches every 100 ms and estimates when each stays close to its final colors for at least three samples. The baseline is clip start. A static patch, an already-loaded tile, a late transition or a protected black screen can produce no measurement. A UI fade can mimic a thumbnail. Avoid scrolling within this clip. Do not bypass protected screens. No video is copied into the report.
- **Explore session and queue costs** is a deterministic what-if model. For N uncached pictures, setup S and transfer T per picture, the two idealized serial costs are N × (S + T) and S + N × T. The potential saving is (N − 1) × S. The defaults are illustrative. Real losses, decoding and device delays are excluded.
- **Copy timing report** returns only measurements, fixed labels and the scenario settings. The most recent result per named condition replaces the previous one. Compare matching views, sample counts and time origins. Keep separate reports for repeat runs. The instrument cannot drive Xiaomi Home, infer traffic from colors, detect true cache state from an imported video, or measure loading of unseen rows.

### Hardware work still open

The standalone model has no live camera connector. A new authorized, read-only adapter must first verify one selected camera, one completed recording and correct image identity. Validate connection teardown and live recovery before trying additional images. If supported, compare two distinct images on the same session with separate session opens. A timeout, unexpected response, cancelled partial reply or ambiguous association invalidates that session. Do not send another request until it has closed. Increase batch sizes only after recording continuity and normal camera operation have been observed. No parallel camera stress test or automatic retry loop.

Capture monotonic milestones for connection, authentication, index, first fragment, completed response, decode, cache lookup/write, bind and first draw. Use a local anonymous slot and counters. Report partial runs and unknown samples. Exclude device IDs, LAN addresses, timestamps of footage, request payloads, keys and images. Track whether an already open live stream was present. Keep the installed camera firmware, app version and network condition as experiment metadata when known.

[model]: https://www.mi.com/in/product/xiaomi-360-home-security-camera-2k/specs/
[faq]: https://www.mi.com/in/product/xiaomi-360-home-security-camera-2k/faq/
[spec]: https://home.miot-spec.com/en/spec/chuangmi.camera.029b06
[sdk]: https://github.com/MiEcosystem/miot-plugin-sdk/blob/a48234baf2f3e7faba09c6c7bd18efe7197841bf/miot-sdk/service/miotcamera.js#L125-L212
[fixed]: https://github.com/MiEcosystem/miot-plugin-sdk/blob/a48234baf2f3e7faba09c6c7bd18efe7197841bf/miot-sdk/service/miotcamera.js#L640-L648
[filter]: https://github.com/MiEcosystem/miot-plugin-sdk/blob/a48234baf2f3e7faba09c6c7bd18efe7197841bf/miot-sdk/service/miotcamera.js#L841-L856
[demo]: https://github.com/MiEcosystem/miot-plugin-sdk/blob/a48234baf2f3e7faba09c6c7bd18efe7197841bf/projects/com.xiaomi.camera.demo/MainPage.js#L104-L115
[c100]: https://lazyharu.com/en/xiaomi-c100-protocol/
[viewer]: https://github.com/lubos-hnanicek/xiaomi-camera-viewer#readme
[index]: https://github.com/lubos-hnanicek/xiaomi-camera-viewer/blob/1c34aaebd69775da298816a1fed41fc3714215a8/bridge/internal/recordings/recordings.go#L30-L130
[pump]: https://github.com/lubos-hnanicek/xiaomi-camera-viewer/blob/1c34aaebd69775da298816a1fed41fc3714215a8/bridge/internal/stream/rdt.go#L222-L235
[loader]: https://github.com/argahsuknesib/CyberSecurity-Summer-School-2021/blob/39cbcbe3c59f241cebf36c2acd65fff202849b22/RiskInDroid/AndroidApp/xiaomi/sources/com/mijia/model/CameraImageLoaderEx.java#L112-L190
[alt]: https://github.com/argahsuknesib/CyberSecurity-Summer-School-2021/blob/39cbcbe3c59f241cebf36c2acd65fff202849b22/RiskInDroid/AndroidApp/xiaomi/sources/com/mijia/model/CameraImageLoader.java#L128-L188
[device]: https://github.com/argahsuknesib/CyberSecurity-Summer-School-2021/blob/39cbcbe3c59f241cebf36c2acd65fff202849b22/RiskInDroid/AndroidApp/xiaomi/sources/_m_j/cid.java#L129-L143
[sender]: https://github.com/argahsuknesib/CyberSecurity-Summer-School-2021/blob/39cbcbe3c59f241cebf36c2acd65fff202849b22/RiskInDroid/AndroidApp/xiaomi/sources/com/xiaomi/mistream/XmStreamClient.java#L972-L985
[receiver]: https://github.com/argahsuknesib/CyberSecurity-Summer-School-2021/blob/39cbcbe3c59f241cebf36c2acd65fff202849b22/RiskInDroid/AndroidApp/xiaomi/sources/com/xiaomi/mistream/XmStreamClient.java#L1195-L1352
[manager]: https://github.com/argahsuknesib/CyberSecurity-Summer-School-2021/blob/39cbcbe3c59f241cebf36c2acd65fff202849b22/RiskInDroid/AndroidApp/xiaomi/sources/_m_j/cls.java#L188-L222
[events]: https://github.com/argahsuknesib/CyberSecurity-Summer-School-2021/blob/39cbcbe3c59f241cebf36c2acd65fff202849b22/RiskInDroid/AndroidApp/xiaomi/sources/_m_j/cls.java#L143-L166
[setup]: https://github.com/argahsuknesib/CyberSecurity-Summer-School-2021/blob/39cbcbe3c59f241cebf36c2acd65fff202849b22/RiskInDroid/AndroidApp/xiaomi/sources/com/xiaomi/smarthome/camera/activity/CameraBaseActivity.java#L219-L238
[memory]: https://github.com/argahsuknesib/CyberSecurity-Summer-School-2021/blob/39cbcbe3c59f241cebf36c2acd65fff202849b22/RiskInDroid/AndroidApp/xiaomi/sources/com/nostra13/universalimageloader/core/LoadAndDisplayImageTask.java#L134-L136
[disk]: https://github.com/argahsuknesib/CyberSecurity-Summer-School-2021/blob/39cbcbe3c59f241cebf36c2acd65fff202849b22/RiskInDroid/AndroidApp/xiaomi/sources/com/nostra13/universalimageloader/core/LoadAndDisplayImageTask.java#L206-L225
[manifest]: https://github.com/argahsuknesib/CyberSecurity-Summer-School-2021/blob/39cbcbe3c59f241cebf36c2acd65fff202849b22/RiskInDroid/AndroidApp/xiaomi/resources/AndroidManifest.xml#L1-L3
