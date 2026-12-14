# Security

MiCamGo2RTC is a local-first personal camera viewer, currently a testing release. Please do not post camera credentials, private keys, raw stream URLs or unredacted configuration in public issues. Report suspected vulnerabilities privately through GitHub's private vulnerability reporting if enabled, or contact the repository maintainer privately.

## Trust boundaries

- Xiaomi credentials and prepared session material are encrypted by Android Keystore AES-GCM in app-private storage. Keys are not shipped in APKs; backup is disabled. Rooted/compromised devices and malicious code executing inside the app remain outside this boundary.
- Control and vault IPC use app-private filesystem Unix sockets. The transitional media WebSocket is loopback-only, with a random per-engine URL and separate 256-bit media ticket, strict registered stream names and exact literal listener Host/Origin validation (not a comparison to request-controlled Host). The per-engine ticket is transferred only in the initial versioned private vault socket frame, separately from the persisted YAML; it is not placed in argv or the environment. This is defense in depth, not complete OS-level media isolation. Native private media IPC remains the goal.
- Updater checks HTTPS origin/redirect hosts, size/hash, package/version and both installed and candidate signing certificates. Android still validates installation. The original private signing key remains in the existing Actions secret; only a public certificate fingerprint is committed.
- CI pins action SHAs observed in successful Alpha13, checks APK signing and in-place upgrade, and publishes only after tests pass. Gradle and upstream Go build/test jobs receive no signing secret. Trusted-main signing is isolated on a fresh runner, accepts only the same-run checked unsigned artifact, and has no write token, build caches or emulator. Only the signing step receives the existing key. A separate secret-free runner verifies the signer, manifest, both engines and signed upgrade before publication. This reduces cross-step key exposure, not trust in build output or APK/tool parser safety; protected release branches and independent build provenance remain important.
- Archive Lab uses only the app-private Unix route with a dedicated native binary client; no WebView generic request or loopback access. Exact registered identity, cached local credentials, single global archive lease, bounded read-only requests, one-use selection, SHA-256-checked app-private candidate files. Export is explicit. Cancelled reports retain only sanitized metrics, not footage or credentials.
- Diagnostics use fixed categories and bounded allowlists. Advanced diagnostics are opt-in and not uploaded automatically. Never share raw go2rtc logs.

## Initial review, 2026-11-29

Reviewed active source tree, app manifest, WebView bridge, vault, local source validation, engine listener overrides, update verification, signing script and workflow. No private key/keystore or plaintext camera config file was visible in the tracked active tree. This is not a complete Git-history secret scan or a proof that all secrets are absent. At the initial review, no device penetration test, dependency CVE scan, key hardware attestation, or GitHub security settings verification was completed; later dependency scan findings are tracked in README.md. Upstream go2rtc is pinned to 1.9.15; historical advisory classes include CSRF and cross-site scripting, so retain our restricted private controls and do not assume the upstream version alone is sufficient.

## Maintainer checklist

- Enable GitHub secret scanning/push protection and Dependabot alerts where available, and review existing alerts; use account 2FA/passkey and keep a secure offline signing key backup.
- Protect main, the sole trusted release branch against unauthorized writes, deletion and force-push; review workflow changes before allowing release builds. Do not change the signing certificate merely to pass a build.
- Scan full Git history for secrets and rotate any actual leaked secret (not the APK signing key casually, because update compatibility depends on it).
- Review the Go and Maven vulnerability scan findings (see README.md and Security-Audit artifacts), remediate applicable issues and establish a release gate. Review updates before merging.
- Complete local-media cross-app attack testing, WebSocket message limits/signaling hardening, and eventual removal of loopback media exposure.

Never port-forward the embedded engine or expose private camera URLs. No cloud fallback on playback failure.

### Alpha15 dependency audit

Trusted builds now produce a separate Security-Audit artifact with Go binary scans for both ABIs and OSV lookup for resolved Android release runtime Maven dependencies. Report-only until findings are reviewed; scanner failure is explicitly recorded, not interpreted as clean. Binary symbol reachability may be incomplete for stripped builds. Build-time tooling, source-level reachability, full history secret scanning and device penetration testing remain separate work.

### Alpha18 session retention experiment (historical policy; see Fast connection policy below)

Standard MISS CS2/TUTK credentials may remain encrypted for seven days from original issuance (legacy/unknown one hour). This increases retention exposure on a compromised device; no longer-lived cloud login is requested. Exact identity/address and private IPC restrictions remain. A single stale validation per engine generation avoids alias/transport retry amplification; explicit rate-limited local retry is allowed. A typed explicit local authentication rejection removes the stored key; ambiguous failures retain it and do not request automatic cloud renewal. Last accepted timestamp is independent of issuance. Logs contain only age buckets and fixed outcomes. Cloud consent and cooldowns unchanged. Physical credential validity is still unknown.

### Fast connection policy
Successful cloud operations have no fixed cooldown. The serialized guard durably counts at most 12 operations per ten-minute window; ordinary failure/interruption and security cooldowns remain 15 minutes and 24 hours. This is not a documented server limit. Unknown authentication replies stop repeated local dials; an older key (at least five minutes since issuance) may receive one bounded, consented foreground recovery, not an inferred explicit rejection. Fresh-key unknown, transport and decoder failures do not authorize cloud recovery. Existing encrypted keys and account credentials are preserved until replaced or explicitly invalidated.

The explicit foreground performance benchmark uses registered local media aliases only and never requests cloud credentials. The new read-only memory counter is private Unix control only (loopback TCP denied), exposes allocated Go heap size only, no identifiers. Unified report retains sanitized fixed-format measurements and bounded existing histories. No video recording, uploads or raw camera data in logs. Stop/background cancels benchmark consumers.

### Go toolchain security hardening

The Alpha30 signed CI audit (4 December 2026, [run 47301361371](https://github.com/shbhmprdhi/MiCAMGo2rtc/actions/runs/47301361371)) reported 50 Go binary symbol findings on each ABI, including 46 standard-library findings, and one Maven Guava advisory. This does not establish exploitable paths or compromise. The Android build now explicitly selects Go 1.26.11 ([official release](https://go.dev/doc/devel/release#go1.26.11)), uses `GOTOOLCHAIN=local`, and verifies compiler metadata on both built and APK-packaged engines. The go2rtc source commit and module graph are unchanged. Same-repository unsigned PRs also produce report-only Security-Audit artifacts including both binaries' build metadata; signing and publishing remain restricted to trusted main. Review post-change scan results against the prior IDs before claiming remediation. Third-party Go modules, Guava, source reachability and complete release gating remain separate work. No blanket security claim.

### Targeted Go module remediation

Alpha33 unsigned CI ([run 47786532080](https://github.com/shbhmprdhi/MiCAMGo2rtc/actions/runs/47786532080)) verified Go 1.26.11 in both packaged engines; both binary scans reported four findings instead of 50. The remaining scanner-recommended fixes are x/net v0.62.0 (GO-2026-6866, GO-2026-6860), x/crypto v0.58.1-0.20261009181718-2f1f834330b2 (GO-2026-5932), and gorilla/websocket v1.5.4-0.20240701034025-d67f41855da4 (GO-2026-6278). CI resolves these exact versions together on the pinned upstream source, verifies module checksums and selected versions, and records the resolved module graph and both packaged binary build versions. Transitive minimum-version-selection changes must be reviewed from the CI diff and audit before integration; this is not a completely vendored dependency lock. Guava and source-level reachability remain separate work. Candidate verification is pending.

### Android dependency remediation

The first Alpha34 candidate ([run 47788586132](https://github.com/shbhmprdhi/MiCAMGo2rtc/actions/runs/47788586132)) resolved only the three selected Go module upgrades and reported zero affected binary symbols for both ABIs. Three additional module-level advisories without detected affected calls remain for review; binary results are not complete source-level reachability evidence. Its Maven audit still matched Guava 33.3.1-android (GHSA-xxph-c9ww-hj94). The combined candidate constrains Guava to 33.8.0-android, containing the 33.7.2 fix for CVE-2026-102554 and newer hash-flooding hardening (https://github.com/google/guava/releases/tag/v33.8.0). Android minSdk remains 26. Verify actual selected Guava in both runtime classpaths; same-repo PRs compile unsigned release and debug variants and repeat the audits. No release signing credentials in PR builds. Review resolved transitive changes and final combined scan before manual integration. No claim of a completely clean audit until that verification.

### Alpha51 signed dependency evidence (7 December 2026)

The signed [run 47894519688](https://github.com/shbhmprdhi/MiCAMGo2rtc/actions/runs/47894519688) resolved Guava 33.8.0-android in both runtime classpaths, with complete Maven OSV lookup and zero advisory matches. Both Go 1.26.11 packaged binaries reported zero detected affected calls, with three required-module-level advisories remaining. These are report-only scanner observations; source-level reachability, build-time dependencies and penetration testing are not established. Do not describe the historical Guava match as current or claim the APK is vulnerability-free.

### Fast alpha iteration (14 December 2026)
Maintainer authorizes a narrower routine alpha path. Trusted main routine releases may omit the redundant debug APK and its emulator/instrumentation run; exact path and version-only Gradle profile fails closed to full, and sensitive changes require full reviewed PR CI. All main builds retain focused Go/JS/migration checks, report-only dependency audit, same-run candidate staging, isolated signing, actual signed APK checks, both in-place upgrade baselines and startup before publication. Debug-only recovery/instrumentation is not exercised on fast releases; full checks remain available and required for sensitive changes. No signer, secret, IPC or runtime changes.
