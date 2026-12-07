# MiCamGo2RTC upstream patches

`gradle.properties` is the source of truth for the pinned go2rtc version and commit. CI reads it before fetching upstream.

`0001-xiaomi-local-only-cloud-guard.patch` replaces the old Python string replacements without deliberately changing their behavior. It preserves explicit cloud preparation, offline stream dialing, cloud cooldown enforcement, stale cloud-client invalidation, CS2 peer validation, and rejection of HTTP security/rate-limit responses.

## Current series

- 0001: Xiaomi local-only cloud guard.
- 0002: private control listener.
- 0003: RAM-only configuration.
- 0004: adaptive live playback rate.
- 0005: MISS startup timing and bounded probe replay.
- 0006: typed explicit MISS authentication rejection; unknown replies remain unclassified.
- 0007: sanitized media error codes.
- 0008: detached MSE buffer guard.
- 0009: bounded lazy MSE queue, amortized trimming and disposal guards (bundled session-policy module).

Keep the separate engine overlays and their regression tests; these are application-specific code, not duplicate upstream copies.

## Upgrade procedure

1. Start from a clean checkout of the currently pinned upstream revision. Apply the series with `bash scripts/apply-upstream-patches.sh /path/to/upstream`.
2. Commit each patch in that temporary upstream checkout (do not push those commits to upstream). Rebase the commits onto the desired new upstream commit, reviewing any conflict and upstream behavior change.
3. Regenerate numbered patches with `git format-patch --no-signature --output-directory /path/to/MiCAMGo2rtc/patches/go2rtc NEW_UPSTREAM_SHA..HEAD`. Remove the superseded patch files, and review the resulting diff.
4. Update `go2rtcCommit` and `go2rtcVersion` in `gradle.properties`. Keep the full commit SHA pinned.
5. On a fresh checkout of the new upstream revision, apply the new series with the script. Never skip a failed patch.
6. Run the existing Go offline/cloud-guard and registration tests, build both Android ABIs, and run the emulator smoke test. Verify Xiaomi preparation, offline playback, cloud cooldowns, and CS2 media on real hardware before release.

CI deliberately fails if any patch cannot apply. The existing HomeCam-specific engine overlays and tests remain in `engine/` and `tests/`.
