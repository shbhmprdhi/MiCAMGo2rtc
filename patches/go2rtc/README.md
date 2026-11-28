# HomeCam upstream patches

The Android workflow pins go2rtc to `7c05066c90ab6ad1fccb506d5f0408aa31ebe60f` (v1.9.15). The workflow is the source of truth for the checkout ref.

`0001-xiaomi-local-only-cloud-guard.patch` replaces the old Python string replacements without deliberately changing their behavior. It preserves explicit cloud preparation, offline stream dialing, cloud cooldown enforcement, stale cloud-client invalidation, CS2 peer validation, and rejection of HTTP security/rate-limit responses.

## Upgrade procedure

1. Start from a clean checkout of the currently pinned upstream revision. Apply the series with `bash scripts/apply-upstream-patches.sh /path/to/upstream`.
2. Commit each patch in that temporary upstream checkout (do not push those commits to upstream). Rebase the commits onto the desired new upstream commit, reviewing any conflict and upstream behavior change.
3. Regenerate numbered patches with `git format-patch --no-signature --output-directory /path/to/MiCAMGo2rtc/patches/go2rtc NEW_UPSTREAM_SHA..HEAD`. Remove the superseded patch files, and review the resulting diff.
4. Update the checkout ref in `.github/workflows/android.yml` and the upstream version references in `engine/main.go`, Android diagnostics and README. Keep the full commit SHA pinned.
5. On a fresh checkout of the new upstream revision, apply the new series with the script. Never skip a failed patch.
6. Run the existing Go offline/cloud-guard and registration tests, build both Android ABIs, and run the emulator smoke test. Verify Xiaomi preparation, offline playback, cloud cooldowns, and CS2 media on real hardware before release.

CI deliberately fails if any patch cannot apply. The existing HomeCam-specific engine overlays and tests remain in `engine/` and `tests/`.
