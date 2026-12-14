# Durable engineering decisions

This records reasons, not live release status. For actual implementation read current main; for user requirements read README. Supersede decisions explicitly in this file when maintainers approve a change. Historical links are immutable anchors, not a recommendation to use old code.

| ID | Decision and rationale | Revisit when |
| --- | --- | --- |
| D01 | Embed pinned upstream go2rtc; Kotlin Android host. Proven Xiaomi protocol is more valuable than language purity. Preserve source patches/overlays and tests. | A measured alternative provides protocol/feature/security parity. |
| D02 | SD home, maximum verified fullscreen quality, independently auto-playing cameras. Actual decoded dimensions decide quality; no fabricated 2K. Two primary screens: Home and Settings; fullscreen is a mode. | User changes UX requirements. |
| D03 | Preserve MSE/WebRTC normal player while native Media3/MediaCodec is opt-in. Native hardware verified, but native audio/PTZ/zoom/dual dashboard parity not proven. | Native path passes physical parity, recovery, latency, battery and security tests. |
| D04 | Prefer direct LAN and encrypted cached credentials. No cloud relay or cloud recovery on transport/decoder failure. Guarded cloud login/discovery/prepare only. No fixed success delay; durable 12-action/10-minute burst budget, failure 15 min and security 24 h guards are precautionary local policy. | Maintainer approves evidence-backed change; server limits remain unverified. |
| D05 | Separate credential issuance, last acceptance, retention and active connection. Try stored local key first; typed explicit auth rejection can renew; older-key unknown auth may authorize one consented foreground recovery without invalidation, ambiguous network/decoder failures cannot. Alpha18 seven-day MISS retention is experimental; one-hour legacy policy retained. | Real age/outcome data establishes useful safe policy; explicit user consent. |
| D06 | Optimize keyframe preservation and bounded warm leases before rewriting the decoder. Alpha16 validated fresh sub-second playback on reference cameras. Never invent force-keyframe opcodes. No perpetual background video by default. | Controlled device measurements justify another method. |
| D07 | Private Unix control/vault IPC, AES-GCM Keystore storage, bounded sanitized diagnostics; transitional media loopback has random capability. Native private IPC is target, not claim of complete current isolation. | Private media feature parity and negative cross-app tests pass. |
| D08 | Preserve package ID, signer, immutable signed testing releases, rollback baseline and original history. Only main signs/publishes. One workflow; short-lived topic branches for parallel work. | Explicit reviewed release policy change. |
| D09 | Audit reports are not certification. Triage actual Go/Maven findings and dependency updates independently; pin dependencies/actions, keep signing material out of build step. | Verified remediation and release gate are ready. |
| D10 | Live operational state is queried from GitHub, not copied to files. Issues/PRs are work orders and handoffs; claims are advisory, integration serialized. | Stronger coordination mechanism is necessary and approved. |

Historical anchors: [Alpha13 core baseline](https://github.com/shbhmprdhi/MiCAMGo2rtc/commit/e61b921f1af84a80e02ba9ce25f7bcf4ddd9960b), [Alpha16 replay](https://github.com/shbhmprdhi/MiCAMGo2rtc/commit/acecd2312f6adbd6bf5b3225d9fbb469a98695ad), [Alpha17 UI](https://github.com/shbhmprdhi/MiCAMGo2rtc/commit/c1bf69a321dd67bef6b5035d9853717d3dec1b85), [main consolidation](https://github.com/shbhmprdhi/MiCAMGo2rtc/commit/6169db45087057e9c362f2a5380d25c3ba866851), [Alpha18 retention](https://github.com/shbhmprdhi/MiCAMGo2rtc/commit/f4a101dc7db5db6f74461d798009409dce12f804).

## Branch policy — 30 November 2026

`main` is the live-streaming app and sole official signing/update channel. Keep advanced video/playback, transport/protocol and credential/session diagnostics, including opt-in logging and bounded app-private history. Only RDT/SD-card recording access, recording storage/archive, sample export and **their own diagnostics** are paused on [`experimental/rdt-storage-diagnostics`](https://github.com/shbhmprdhi/MiCAMGo2rtc/tree/experimental/rdt-storage-diagnostics). Do not merge or resume those features without explicit maintainer authorization. Preserve the package/signer, streaming behavior, credential guards and immutable release history. Experimental builds are not published through the official channel.


## Phase 2 integration decision
The maintainer-authorized Time Capsule exception permits a reviewed signed Archive Lab milestone on main only after exact-head candidate CI. Keep the exact Phase 2 source scope, private IPC, live priority, and the original signing identity. Calendar/timeline/automatic archive and Telegram require physical validation and later scope changes. Integrate signing isolation from PR #62 as a separate trusted-main sign and verification chain; PR CI remains unsigned.

## D11 — Fast alpha feedback loop (14 December 2026 IST)
Owner explicitly prefers one prompt, one scoped implementation, one signed update, physical testing. Remove redundant draft CI and duplicate debug emulator from routine trusted-main release only; preserve full reviewed PR path for security/IPC/lifecycle/gate/dependency/migration/build changes, and full manual dispatch option. Scope classifier compares previous signed release tag and exact changed paths plus version-only properties. No changes to signing isolation or signed upgrade checks. First reviewed tooling bootstrap must pass full CI before adoption. Faster turnaround is a target until measured.

## 14 December 2026 IST — consumer light UI
Maintainer selected supplied iOS-style light reference as the visual standard. Use off-white canvas, inset white cards, blue accents, grouped settings and consistent icon navigation across WebView/native. Only expose actual implemented capabilities: no invented subscriptions, remote storage, detection or security features. Keep fullscreen video dark. Alpha66 first layout pass separates hour grid from selected-hour controls, collapses developer settings, and retains explicit camera operations. Dedicated video-first playback and synchronized timeline polish remain later steps. No changes to auth, protocol, storage or signing boundaries.

The existing synchronized local player is hosted in the visible Local section, rather than the hidden SD section. Existing single local playback uses the platform MediaController for touch seek/pause. No new playback backend or automatic camera work.
