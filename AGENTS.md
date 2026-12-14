# AGENTS.md — start here

## Branch policy — 30 November 2026 (Time Capsule exception, 13 December UTC 2026)

`main` is the live-streaming app and sole official signing/update channel. Keep advanced video/playback, transport/protocol and credential/session diagnostics, including opt-in logging and bounded app-private history. Only RDT/SD-card recording access, recording storage/archive, sample export and **their own diagnostics** are paused on [`experimental/rdt-storage-diagnostics`](https://github.com/shbhmprdhi/MiCAMGo2rtc/tree/experimental/rdt-storage-diagnostics). Do not merge or resume those features without explicit maintainer authorization. Preserve the package/signer, streaming behavior, credential guards and immutable release history. Experimental builds are not published through the official channel.

**Time Capsule authorization:** maintainer explicitly resumed RDT on `project/time-capsule`, based on current main, not by merging the stale experiment. The explicitly reviewed Phase 2 Lab candidate may enter main after exact-head CI; later archive phases remain gated on physical evidence. Read [TIME_CAPSULE.md](docs/agent/TIME_CAPSULE.md) before archive work; it governs phased implementation and supersedes older pause/two-screen wording for this project only. Keep main the sole signer; topic CI is not a signed release. No automatic archive activity until opt-in and physical safety gates pass. Coordinate shared IPC/lifecycle and build workflow changes with streaming work. The legacy branch remains historical.

MiCamGo2RTC is a local-first Android viewer for Xiaomi/Mi Home cameras: native Kotlin host, bundled WebView dashboard, embedded pinned go2rtc (Go), private control/vault IPC, and an opt-in native Media3 video benchmark. The goal is immediate SD home previews and maximum-quality fullscreen without repetitive login or routine cloud traffic. The public repo has one canonical streaming branch, main, and a paused recording/storage experimental branch.

## Five-minute startup (in this order)
1. Verify repository identity, current remote main SHA, your checkout/base SHA, working tree and other open branches/PRs. Never assume a previous chat's head is current.
2. Run `python3 scripts/agent-context.py` (read-only live GitHub report), or use the equivalent connector/API calls in [PLAYBOOK.md](docs/agent/PLAYBOOK.md). If access fails, label state unknown; never substitute an old snapshot.
3. Read [README.md](README.md) for product requirements, hardware, architecture and measured behavior, [SECURITY.md](SECURITY.md) for security boundaries, and [DECISIONS.md](docs/agent/DECISIONS.md) for rationale.
4. Review open [issues](https://github.com/shbhmprdhi/MiCAMGo2rtc/issues) and [PRs](https://github.com/shbhmprdhi/MiCAMGo2rtc/pulls), including claim/handoff comments. Fix relevant red CI before new work.
5. Choose/claim one work order; use a short-lived topic branch from verified main. Read only the relevant implementation and tests. Confirm scope, acceptance criteria, overlapping files and dependencies.

## Sources of truth (never copy live facts into a second status file)
| Fact | Authority |
| --- | --- |
| Current source | Remote main SHA + files at that SHA |
| APK version and engine pin | [gradle.properties](gradle.properties) at the inspected SHA |
| Build status and artifacts | [Actions](https://github.com/shbhmprdhi/MiCAMGo2rtc/actions), exact run/head SHA/job results |
| Published signed APK | [Releases](https://github.com/shbhmprdhi/MiCAMGo2rtc/releases), numeric homecam-build-* tag, assets, update.json and signer |
| Active tasks/owners/blockers | GitHub issues, comments and PRs (not chat memory) |
| Intent and enduring constraints | README, SECURITY, decisions; implementation and tests for actual behavior |
| Physical measurements | Dated, sanitized evidence in README and [EVIDENCE.md](docs/agent/EVIDENCE.md); not inferred from CI |
| Changes over time | Git history, release notes, releases, [EVIDENCE.md](docs/agent/EVIDENCE.md) |

## Non-negotiable safeguards
- Keep package/signing identity, existing secret, encrypted vault and in-place updates. Never print/access signing material, camera keys or raw configuration; public issues/PRs/logs must contain sanitized data only.
- Local LAN first. Never add routine cloud fallback, scheduled credential probes, public HTTP/RTSP or public STUN. Do not weaken private IPC, media ticket, exact identity checks or cloud guard.
- No fixed success cooldown; preserve durable 12-action/10-minute budget, 15 min failure and 24 h security cooldowns unless maintainer explicitly approves a measured change. These are local safeguards, not documented Xiaomi API limits. Respect Retry-After and account consent.
- Current session experiment is bounded; preserve original issuance age; unknown/timeout failures are not auth rejection. Read code for exact policies.
- Keep Home, Calendar/Timeline and Me/Settings as primary destinations, with the explicit Phase 2 Lab in Settings, SD home, actual maximum 2K fullscreen, audio/PTZ/zoom/mute behavior, independent cameras and the working player until native parity is verified.
- Do not claim CI proves camera hardware behavior, buffer duration equals live latency, or an incomplete audit is clean. No speculative protocol commands.
- No force pushes, history rewriting, destructive cleanup, signing-key changes, unapproved dependency bulk upgrades or release asset replacement.

## Parallel work
- Issues are work orders; use [the work-order template](.github/ISSUE_TEMPLATE/work-order.md). Post a claim with unique session ID, base SHA, branch, file scope, acceptance criteria and UTC lease expiry; re-read issue/PR comments before editing. Claims are advisory, not a lock. If ownership overlaps or is ambiguous, coordinate before writing.
- Branch: `agent/<issue-number>-<short-slug>` (add session suffix if needed). Keep changes scoped; use separate worktrees/checkouts. Never alter another agent's branch or working tree.
- Shared hotspots: workflow, gradle.properties, release-notes, README, bridge/IPC, registry/offline, frontend player. Coordinate before changing these. Only the integration owner assigns a final version code and release notes when merging; parallel agents do not reserve the same release number.
- Use PRs for parallel work. Recheck remote main before publishing; use non-force updates with expected SHA, or normal git fast-forward. On conflict, inspect and reconcile, not overwrite. Main is the only trusted signing/publishing branch.
- Finish by posting evidence and remaining risks in issue/PR, link commit and CI, and explicitly release/extend the claim. No promises of future background work.

## Build and handoff

- Fast alpha lane (maintainer authorized 14 December 2026 IST; effective after reviewed workflow bootstrap): routine, narrowly allowlisted UI/RDT parser changes may be integrated by the owner via a reviewed non-force exact-base fast-forward to main, with next version/notes and prior signed assets verified, then one trusted build. No extra chat approval or separate full PR build required. Inspect semantic diff: private IPC, auth, live gate, migration, dependency, signing/build or other sensitive changes always take full reviewed PR CI. No unsigned install over user app. All main releases retain focused compile tests, audit, isolated signing, both signed upgrade baselines and immutable publication. Failed main builds must be repaired forward before publication; never reuse a published version. Draft PRs do not run the full build until ready. See PLAYBOOK for profile allowlist and explicit full option.

- Standing Time Capsule release authorization (14 December 2026 IST): a ready (non-draft), owner-authored same-repository `project/time-capsule` milestone PR with next version and release notes is automatically promoted after exact-head green CI, without another maintainer chat or approval comment. Drafts remain development; mark ready only when a coherent testable milestone is complete. Wait for the previous signed release assets before promoting; the prior trusted main completion rechecks pending green candidates. Signing/build policy modifications and stale ancestry still require reviewed manual integration. Other branches continue to use the exact owner-comment mechanism below.
- Automatic release promotion: for maintainer-authorized APK work on an eligible same-repo `agent/<issue>-<slug>` PR, assign the next version code/name and release notes, then post a standalone owner comment `/release <full 40-character PR head SHA>` **before** CI completes (or after it succeeds). The trusted default-branch promotion workflow rechecks exact-head Android CI, approval, main ancestry, file scope and version before fast-forwarding main and dispatching the existing signed release workflow. A changed head requires a new approval. Do not approve unrelated/experimental PRs. Workflow/build tooling changes and stale bases require manual review/integration. Check the promotion run and signed release; a skipped/in-progress run is not publication.
- The single [Android workflow](.github/workflows/android.yml) is the authoritative full build/test recipe; see [PLAYBOOK.md](docs/agent/PLAYBOOK.md).
- Add focused regression tests; report commands/results and any not run. Inspect actual CI jobs, not just a queued run.
- Maintainer release policy (2026-12-04): approved APK-affecting work is not complete merely because a PR is green. After exact-head CI passes and integration is authorized, integrate the reviewed candidate into main with a fresh monotonically increasing version and release notes; verify the trusted signed build and published update.json/APK. Report any pending or failed publication explicitly. Never sign arbitrary topic/PR builds or auto-merge unrelated dependency/experimental PRs.
- Code/dependency changes that affect APK require increasing version code and updating release-notes at integration; docs/tooling-only changes do not create a new APK. Never replace an existing immutable testing release.
- Update durable docs only when behavior/decisions change; timestamp historical evidence and link exact source. Do not write a static "latest" dashboard or regenerate a tracked context snapshot.
- Use the [PR/handoff template](.github/pull_request_template.md); record base/head, files, what changed, validation, release impact, physical evidence, blockers, and next concrete action.
- For agent context tooling changes run `python3 scripts/agent-context.py --self-test`; this is an offline fixture, not a live health check.
