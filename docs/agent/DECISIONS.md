# Durable engineering decisions

This records reasons, not live release status. For actual implementation read current main; for user requirements read README. Supersede decisions explicitly in this file when maintainers approve a change. Historical links are immutable anchors, not a recommendation to use old code.

| ID | Decision and rationale | Revisit when |
| --- | --- | --- |
| D01 | Embed pinned upstream go2rtc; Kotlin Android host. Proven Xiaomi protocol is more valuable than language purity. Preserve source patches/overlays and tests. | A measured alternative provides protocol/feature/security parity. |
| D02 | SD home, maximum verified fullscreen quality, independently auto-playing cameras. Actual decoded dimensions decide quality; no fabricated 2K. Two primary screens: Home and Settings; fullscreen is a mode. | User changes UX requirements. |
| D03 | Preserve MSE/WebRTC normal player while native Media3/MediaCodec is opt-in. Native hardware verified, but native audio/PTZ/zoom/dual dashboard parity not proven. | Native path passes physical parity, recovery, latency, battery and security tests. |
| D04 | Prefer direct LAN and encrypted cached credentials. No cloud fallback on playback failure. Guarded cloud login/discovery/prepare only. Normal 20 s, failure 15 min, security 24 h guard are precautionary local policy. | Maintainer approves evidence-backed change; server limits remain unverified. |
| D05 | Separate credential issuance, last acceptance, retention and active connection. Try stored local key first; typed explicit auth rejection can renew, ambiguous network/decoder failures cannot. Alpha18 seven-day MISS retention is experimental; one-hour legacy policy retained. | Real age/outcome data establishes useful safe policy; explicit user consent. |
| D06 | Optimize keyframe preservation and bounded warm leases before rewriting the decoder. Alpha16 validated fresh sub-second playback on reference cameras. Never invent force-keyframe opcodes. No perpetual background video by default. | Controlled device measurements justify another method. |
| D07 | Private Unix control/vault IPC, AES-GCM Keystore storage, fixed sanitized operational errors; transitional media loopback has random capability. Native private IPC is target, not claim of complete current isolation. | Private media feature parity and negative cross-app tests pass. |
| D08 | Preserve package ID, signer, immutable signed testing releases, rollback baseline and original history. Only main signs/publishes. One workflow; short-lived topic branches for parallel work. | Explicit reviewed release policy change. |
| D09 | Audit reports are not certification. Triage actual Go/Maven findings and dependency updates independently; pin dependencies/actions, keep signing material out of build step. | Verified remediation and release gate are ready. |
| D10 | Live operational state is queried from GitHub, not copied to files. Issues/PRs are work orders and handoffs; claims are advisory, integration serialized. | Stronger coordination mechanism is necessary and approved. |

Historical anchors: [Alpha13 core baseline](https://github.com/shbhmprdhi/MiCAMGo2rtc/commit/e61b921f1af84a80e02ba9ce25f7bcf4ddd9960b), [Alpha16 replay](https://github.com/shbhmprdhi/MiCAMGo2rtc/commit/acecd2312f6adbd6bf5b3225d9fbb469a98695ad), [Alpha17 UI](https://github.com/shbhmprdhi/MiCAMGo2rtc/commit/c1bf69a321dd67bef6b5035d9853717d3dec1b85), [main consolidation](https://github.com/shbhmprdhi/MiCAMGo2rtc/commit/6169db45087057e9c362f2a5380d25c3ba866851), [Alpha18 retention](https://github.com/shbhmprdhi/MiCAMGo2rtc/commit/f4a101dc7db5db6f74461d798009409dce12f804).

## D11 — streaming-only main (30 Nov 2026)

## Branch policy — 30 November 2026

**`main` is the streaming-only product and sole official signing/update channel.** RDT, recording storage/archive, sample export and advanced/persistent diagnostic logging are paused on [`experimental/rdt-storage-diagnostics`](https://github.com/shbhmprdhi/MiCAMGo2rtc/tree/experimental/rdt-storage-diagnostics). Do not merge those features into main or resume them without explicit maintainer authorization. Historical signed releases remain immutable. Use main for normal streaming improvements, and preserve package/signer and functional security guards. Minimal sanitized operational error categories and CI startup markers are allowed; no new user-facing logs, session history, protocol sampling, or video telemetry. Existing device files are not proactively deleted. Experimental builds are not published to the official update channel.

