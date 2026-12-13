# Archive Lab — first physical validation (Phase 2)

Use only a published signed testing APK from the official release channel after its exact trusted-main CI passes. Update in place without uninstalling or clearing data. Alpha52 is the prior baseline; no claim of physical evidence until the maintainer reports results.

## Before camera reads
- Update with internet, then disable WAN access for the cameras while retaining LAN access. Phone and cameras on the same LAN. Do not modify credentials or SD settings.
- Check both live feeds and one fullscreen view with normal audio/PTZ behavior; note any existing recording gaps and external camera temperature if measurable. Use the normal app, not a synthetic SD benchmark.
- Settings → Archive Lab (read-only); no automatic camera requests. Select the first registered supported camera. If unavailable/busy/closure unconfirmed, copy the report and stop; restart the engine only if instructed by the UI and do not retry repeatedly.

## One index and one original clip
1. Tap Retrieve index once. Record outcome and counts. Confirm no live feed is retained and no unexpected cloud/renewal action.
2. Only if index succeeds, tap Download one completed clip once before the five-minute selection expires. If it fails or is cancelled, stop and copy the report. No repeated retrieval or extra clips.
3. Play local candidate, listen for audio, seek to middle, check duration and resolution. Compare to known source if available; checksum verifies local bytes, not source equivalence. Export explicitly if desired, inspect Downloads/Mi Cam Archives, confirm original candidate retained.
4. Check recording continuity and external camera temperature after the operation. Return to Home and check both live feeds/fullscreen recovery. Note any delays or failures. Stop on concerning warmth, gaps, unexpected resets or connectivity issues.
5. Copy sanitized Lab report and provide it with observations: camera slot, WAN disabled yes/no, index outcome, playback/audio/seek, recording continuity, external temperature if measured, live recovery, export outcome. No raw camera URLs, identifiers, credentials, clips or private timestamps.

Repeat on the other camera only if first camera is stable. No simultaneous archive work. Cancellation while reading can be evaluated as a separate bounded operation only after initial success and review; do not manufacture repeated load. Three- and five-distinct-clip stages require reviewed evidence and explicit implementation/approval, not repeated downloads of the same clip. Calendar/Timeline/Manual Downloads remain blocked until physical evidence is reviewed. No SD writes, format, deletion, stress benchmark, automatic cloud traffic or upload.

## Evidence interpretation
Engine and Android diagnostics capture typed stage/outcome, local teardown (not camera-side ACK), index counts/length/time, first decoded response/body timing (not true first media byte), transfer rate, file shape and SHA-256, playback and sampled phone/engine resources. Missing metrics remain unknown. Phone thermal status is not camera temperature. No device report is uploaded automatically.
