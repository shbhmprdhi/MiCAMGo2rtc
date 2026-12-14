# RDT 5 / 11 protocol evidence and device validation

Scope: registered chuangmi.camera.029b06, reference firmware 5.1.6_0500; read-only local LAN only. Work order [#15](https://github.com/shbhmprdhi/MiCAMGo2rtc/issues/15). This is a validation plan, not a claim of support.

## Exact-model MIoT reference (maintainer supplied, 14 December 2026 IST)

- [Xiaomi 360° Home Security Camera 2K — chuangmi.camera.029b06 MIoT service specification](https://home.miot-spec.com/en/spec/chuangmi.camera.029b06). Model URN: `urn:miot-spec-v2:device:camera:0000A01C:chuangmi-029b06:1`.
- Memory card management (SIID 4): read-only PIIDs 1 status, 2 total space, 3 free space, 4 used space. Camera control (SIID 2), PIID 7: recording mode (0 none, 1 motion, 2 continuous).
- AI detection (SIID 7): EIID 1 object motion; EIID 2 someone appeared; the latter lists identity ID (PIID 1) and current time (PIID 11) arguments. These are MIoT service identifiers, **not verified RDT 11 event codes**. The Alexa snapshot URL is also not evidence of RDT 5 historical thumbnail retrieval.
- The specification documents capabilities, not the exact local CS2/RDT request or response format or LAN authorization. Do not infer event types, storage values, or local compatibility; no cloud fallback, SD formatting/ejection, or speculative commands. Plugin download was unavailable to the maintainer.

## Known vs unknown
- RDT 1 and 6: implemented, historical hardware evidence for catalogue and original-file transfer. RDT 6 raw bit 8 is not a verified person/motion classification.
- RDT 5: snapshot command in [reference firmware research](https://github.com/lubos-hnanicek/xiaomi-camera-viewer/blob/main/scripts/probe-rdt.ps1#L72-L85); exact 029b06 request, snapshot meaning (SD thumbnail vs current picture), response framing/status and image format unverified.
- RDT 11: event-index command in the same reference and [C100 analysis](https://lazyharu.com/en/xiaomi-c100-protocol/). [Reference probe](https://github.com/lubos-hnanicek/xiaomi-camera-viewer/blob/main/scripts/probe-rdt.ps1#L763) describes a candidate time window but not an established 029b06 request or validated event record semantics. Neither command is sent by this patch. Do not interpret RDT 6 flags or unrelated app enums as actual event type.
- Next evidence: lawful firmware/client reference or owner-local sanitized fixture that establishes exact model/firmware, command, request schema/bytes (redact identities), response status/length/record boundaries, time units, raw type mapping and image format. Use synthetic redacted fixtures in repository; no real recording timestamps, device identifiers, keys, images or raw payload dumps. Do not run speculative variants against a camera.

## Test this diagnostic increment
After exact-head CI and publication as an official signed update, install in place, retain credentials and SD data. Follow [Archive Lab checklist](ARCHIVE_LAB_TEST.md). Disable WAN for cameras only, keep LAN available. In Settings > Archive Lab select camera 1; tap Retrieve index once. Copy sanitized Archive Lab report. Check engine.Stats.CommandAttempted = 6, IndexShape.Parsed = true on successful parse, Records = Accepted + rejection buckets, RawBit8Set + RawBit8Clear = Accepted, and compare Accepted to IndexCount. A false Parsed value is not an empty index. A true Parsed with zero Records is a valid empty shape. Unknown-flag records remain rejected by the original policy, not classified.
Return to Home; check live recovery and recording continuity. Repeat only on camera 2 if stable. Report counts, stage/outcome, elapsed timing, local teardown and any gaps; no screenshots/footage required. Optional single existing RDT1 download only after success, per Lab checklist (CommandAttempted = 1, IndexShape.Parsed = false). No RDT5/11 live test is available in this increment.

## When evidence permits an RDT5/11 candidate
One explicit command on one registered camera, existing global archive gate, bounded date window or exact thumbnail selector, fixed limits and deadline, no retries/cloud/SD writes; stop if live work starts or camera unstable. Record command, stage/outcome, elapsed time, frame count/length, validated status/record counts and unknown-type counts, teardown. Never report raw payloads or images. Compare the selected past hour against the official app locally (person vs motion), and verify thumbnail corresponds to the recording rather than live feed. Preserve unknown types; distinguish unavailable, verified empty, and populated. Only then enable actual markers or thumbnails.
