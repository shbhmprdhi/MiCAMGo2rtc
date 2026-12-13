#!/usr/bin/env python3
"""Promote only owner-approved, CI-green, versioned same-repo app changes.

Runs exclusively from the trusted default branch. Never executes PR source,
downloads PR artifacts, reads the APK signing key, or signs anything.
"""
import base64
import json
import os
import re
import sys
import urllib.error
import urllib.parse
import urllib.request

REPO = "shbhmprdhi/MiCAMGo2rtc"
OWNER = REPO.split("/")[0]
SHA = re.compile(r"[0-9a-f]{40}")
BRANCH = re.compile(r"agent/[1-9][0-9]*-[a-z0-9-]+")
PROJECT = "project/time-capsule"


def eligible_branch(branch):
    return branch == PROJECT or bool(BRANCH.fullmatch(branch))
VERSION = re.compile(r"[0-9]+\.[0-9]+\.[0-9]+(?:-[A-Za-z0-9.]+)?")
COMMAND = re.compile(r"/release ([0-9a-f]{40})")
ALLOWED_PREFIXES = ("app/src/", "engine/", "web/", "patches/go2rtc/", "tests/", "docs/")
ALLOWED_FILES = {"gradle.properties", "release-notes.txt", "README.md", "SECURITY.md", "AGENTS.md", "scripts/check-streaming-scope.py"}


class Hold(Exception):
    """Ineligible candidate, not a release failure."""


def need(condition, reason):
    if not condition:
        raise Hold(reason)


def api(path, method="GET", data=None, missing=False):
    request = urllib.request.Request(
        "https://api.github.com/repos/" + REPO + path,
        data=None if data is None else json.dumps(data).encode(),
        headers={"Authorization": "Bearer " + os.environ["GH_TOKEN"],
                 "Accept": "application/vnd.github+json",
                 "Content-Type": "application/json",
                 "X-GitHub-Api-Version": "2022-11-28"},
        method=method,
    )
    try:
        with urllib.request.urlopen(request, timeout=30) as response:
            raw = response.read()
            return json.loads(raw) if raw else None
    except urllib.error.HTTPError as exc:
        if missing and exc.code == 404:
            return None
        raise RuntimeError("GitHub API request failed: HTTP " + str(exc.code)) from None


def query(path, **kwargs):
    return path + "?" + urllib.parse.urlencode(kwargs)


def contents(path, sha):
    item = api(query("/contents/" + path, ref=sha))
    need(item.get("encoding") == "base64", "file encoding unavailable")
    return base64.b64decode(item["content"]).decode("utf-8")


def properties(text):
    values = {}
    for line in text.splitlines():
        if "=" in line and not line.lstrip().startswith("#"):
            key, value = line.split("=", 1)
            need(key not in values, "duplicate Gradle property")
            values[key] = value
    return values


def check_versions(old, new, notes):
    before, after = properties(old), properties(new)
    for p in (before, after):
        need(re.fullmatch(r"[1-9][0-9]{0,8}", p.get("homecamVersionCode", "")), "invalid version code")
        need(VERSION.fullmatch(p.get("homecamVersionName", "")), "invalid version name")
    code = int(after.pop("homecamVersionCode"))
    previous = int(before.pop("homecamVersionCode"))
    name, old_name = after.pop("homecamVersionName"), before.pop("homecamVersionName")
    need(code == previous + 1 and name != old_name, "candidate must increment version code by one and change version name")
    def non_version_lines(text):
        return [line for line in text.splitlines() if not line.startswith(("homecamVersionCode=", "homecamVersionName="))]
    need(before == after and non_version_lines(old) == non_version_lines(new), "non-version Gradle properties require manual integration")
    need(0 < len(notes.strip()) <= 6000, "missing or oversized release notes")
    return code


def approved(comments, sha):
    return any(c.get("author_association") == "OWNER"
               and c.get("user", {}).get("login") == OWNER
               and c.get("body", "").strip() == "/release " + sha
               for c in comments)


def standing_approval(pr):
    # Maintainer granted standing approval for ready, same-repo Time Capsule
    # milestone PRs only. Drafts are development, not release candidates.
    return (pr["head"]["ref"] == PROJECT and not pr["draft"]
            and pr.get("user", {}).get("login") == OWNER)


def check_pr(pr, sha):
    head, base = pr["head"], pr["base"]
    need(pr["state"] == "open" and not pr["draft"], "PR is closed or draft")
    need(head.get("repo", {}).get("full_name") == REPO and base.get("repo", {}).get("full_name") == REPO, "fork or foreign repository")
    need(base["ref"] == "main" and eligible_branch(head["ref"]), "not an eligible app development branch")
    need(SHA.fullmatch(sha) and head["sha"] == sha, "head changed")


def check_files(files, expected):
    need(0 < expected <= 300 and len(files) == expected, "incomplete file listing")
    def permitted(path):
        return path in ALLOWED_FILES or path.startswith(ALLOWED_PREFIXES)
    for f in files:
        need(permitted(f["filename"]) and permitted(f.get("previous_filename", f["filename"])),
             "workflow, build tooling or other restricted change requires manual integration")
    names = {f["filename"] for f in files}
    need({"gradle.properties", "release-notes.txt"} <= names, "version and release notes must change")
    need(any(f.startswith(("app/src/", "engine/", "web/", "patches/go2rtc/")) for f in names), "not an app change")


def check_run(run, sha, branch, workflow_id):
    need(run.get("event") == "pull_request" and run.get("head_sha") == sha
         and run.get("head_branch") == branch and run.get("workflow_id") == workflow_id
         and (run.get("head_repository") or {}).get("full_name") == REPO,
         "CI does not match candidate")
    need(run.get("status") == "completed" and run.get("conclusion") == "success", "exact-head Android CI not green")


def main():
    need(os.environ.get("GITHUB_REPOSITORY") == REPO, "wrong repository")
    with open(os.environ["GITHUB_EVENT_PATH"], encoding="utf-8") as file:
        event = json.load(file)
    kind = os.environ["GITHUB_EVENT_NAME"]
    workflow_id = api("/actions/workflows/android.yml")["id"]
    if kind == "issue_comment":
        c = event["comment"]
        cmd = COMMAND.fullmatch(c.get("body", "").strip())
        need(cmd and approved([c], cmd.group(1)), "not an exact owner release approval")
        need(event["issue"].get("pull_request"), "not a PR")
        sha, number = cmd.group(1), event["issue"]["number"]
    elif kind == "workflow_run":
        run = event["workflow_run"]
        sha, branch = run["head_sha"], run["head_branch"]
        if branch == "main":
            # A candidate can become green during the prior trusted release.
            # Re-evaluate it automatically after that release finishes.
            need(run.get("event") in ("push", "workflow_dispatch") and run.get("workflow_id") == workflow_id
                 and run.get("status") == "completed" and run.get("conclusion") == "success"
                 and (run.get("head_repository") or {}).get("full_name") == REPO,
                 "not a successful trusted main release run")
            branch = PROJECT
            prs = api(query("/pulls", state="open", base="main", head=OWNER + ":" + branch, per_page=100))
            need(len(prs) == 1 and standing_approval(prs[0]), "no ready Time Capsule milestone")
            sha = prs[0]["head"]["sha"]
        else:
            check_run(run, sha, branch, workflow_id)
        need(SHA.fullmatch(sha) and eligible_branch(branch), "not an eligible development branch")
        prs = api(query("/pulls", state="open", base="main", head=OWNER + ":" + branch, per_page=100))
        need(len(prs) == 1, "no unique open PR")
        number = prs[0]["number"]
    else:
        raise Hold("unsupported event")

    pr = api("/pulls/" + str(number))
    check_pr(pr, sha)
    branch = pr["head"]["ref"]
    # Other branches require exact owner approval on this head. The named
    # project has narrowly scoped standing approval for ready milestone PRs.
    comments = []
    for page in range(1, 11):
        batch = api(query("/issues/" + str(number) + "/comments", per_page=100, page=page))
        comments.extend(batch)
        if len(batch) < 100:
            break
    else:
        raise Hold("approval listing too large")
    need(standing_approval(pr) or approved(comments, sha), "awaiting exact-head owner release approval")
    runs = api(query("/actions/workflows/android.yml/runs", head_sha=sha, event="pull_request", per_page=100))["workflow_runs"]
    need(bool(runs), "Android CI has not started")
    latest = max(runs, key=lambda r: r["id"])
    check_run(latest, sha, branch, workflow_id)
    jobs = api(query("/actions/runs/" + str(latest["id"]) + "/jobs", per_page=100))["jobs"]
    apk = [j for j in jobs if j["name"] == "apk"]
    need(len(apk) == 1 and apk[0]["conclusion"] == "success", "Android APK job not green")
    for step in ("Check frontend syntax", "Compile embedded engine", "Build APK without signing secrets", "Install and launch APK on Android emulator"):
        need(any(s["name"] == step and s["conclusion"] == "success" for s in apk[0]["steps"]), "missing required CI step")
    files = []
    for page in range(1, 4):
        files.extend(api(query("/pulls/" + str(number) + "/files", per_page=100, page=page)))
        if len(files) >= pr["changed_files"]:
            break
    check_files(files, pr["changed_files"])

    current = api("/git/ref/heads/main")["object"]["sha"]
    comparison = api("/compare/" + current + "..." + sha)
    need(comparison["status"] == "ahead" and comparison["merge_base_commit"]["sha"] == current, "candidate is stale; rebase and rerun CI")
    notes = contents("release-notes.txt", sha)
    need(notes != contents("release-notes.txt", current), "release notes must change")
    code = check_versions(contents("gradle.properties", current), contents("gradle.properties", sha), notes)
    need(api("/releases/tags/homecam-build-" + str(code), missing=True) is None, "version already published")
    # Serialize milestones: prior signed release must be fully published before
    # moving main. Completion of the trusted main run re-evaluates a held PR.
    prior = api("/releases/tags/homecam-build-" + str(code - 1), missing=True)
    need(prior and not prior.get("draft"), "previous signed milestone not published")
    previous_name = properties(contents("gradle.properties", current))["homecamVersionName"]
    required = {"MiCamGo2RTC-v" + previous_name + ".apk", "update.json", "SHA256SUMS.txt", "SIGNING-CERTIFICATE.txt"}
    need(required <= {a["name"] for a in prior.get("assets", []) if a.get("state") == "uploaded" and a.get("size", 0) > 0}, "previous release assets incomplete")
    # Recheck live refs and PR immediately before the non-force fast-forward.
    fresh_pr = api("/pulls/" + str(number))
    check_pr(fresh_pr, sha)
    need(standing_approval(fresh_pr) or approved(comments, sha), "release authorization changed")
    need(api("/git/ref/heads/main")["object"]["sha"] == current, "main changed")
    api("/git/refs/heads/main", "PATCH", {"sha": sha, "force": False})
    # A GITHUB_TOKEN push does not start push workflows. Explicitly dispatch
    # the existing trusted main-only build; it verifies/signs/publishes as usual.
    try:
        api("/actions/workflows/android.yml/dispatches", "POST", {"ref": "main"})
    except Exception:
        print("Main advanced but dispatch failed. Run Build MiCamGo2RTC APK on main manually.")
        raise
    print("Approved PR #" + str(number) + " promoted; signed main build dispatched for version " + str(code))


def self_test():
    a, b = "a" * 40, "b" * 40
    owner = {"author_association": "OWNER", "user": {"login": OWNER}, "body": "/release " + a}
    assert approved([owner], a) and not approved([owner], b)
    assert not approved([{**owner, "author_association": "CONTRIBUTOR"}], a)
    assert not approved([{**owner, "user": {"login": "other"}}], a)
    old = "homecamVersionCode=39\nhomecamVersionName=0.2.0-alpha29\ngo2rtcVersion=1.9.15\n"
    new = old.replace("Code=39", "Code=40").replace("alpha29", "alpha30")
    assert check_versions(old, new, "new notes") == 40
    files = [{"filename": p} for p in ("gradle.properties", "release-notes.txt", "web/homecam.js")]
    check_files(files, 3)
    check_files(files + [{"filename": "scripts/check-streaming-scope.py"}], 4)
    def blocked(fn, *args):
        try:
            fn(*args)
        except Hold:
            return
        raise AssertionError("ineligible promotion accepted")
    blocked(check_versions, old, old, "notes")
    blocked(check_versions, old, new.replace("1.9.15", "1.9.16"), "notes")
    blocked(check_versions, old, new + "org.gradle.jvmargs:-Xmx4g\n", "notes")
    blocked(check_files, files + [{"filename": ".github/workflows/android.yml"}], 4)
    blocked(check_files, files + [{"filename": "docs/x", "previous_filename": "scripts/sign-apk.py"}], 4)
    blocked(check_files, files, 4)
    pr = {"state": "open", "draft": False, "head": {"repo": {"full_name": REPO}, "ref": "agent/30-update", "sha": a}, "base": {"repo": {"full_name": REPO}, "ref": "main"}}
    check_pr(pr, a)
    blocked(check_pr, pr, b)
    blocked(check_pr, {**pr, "draft": True}, a)
    project = {**pr, "head": {**pr["head"], "ref": PROJECT}, "user": {"login": OWNER}}
    check_pr(project, a)
    assert standing_approval(project) and not standing_approval(pr)
    assert not standing_approval({**project, "draft": True})
    assert not standing_approval({**project, "user": {"login": "other"}})
    blocked(check_pr, {**project, "head": {**project["head"], "repo": {"full_name": "fork/repo"}}}, a)
    blocked(check_pr, {**project, "head": {**project["head"], "ref": "project/other"}}, a)
    run = {"event": "pull_request", "head_sha": a, "head_branch": "agent/30-update", "workflow_id": 1, "head_repository": {"full_name": REPO}, "status": "completed", "conclusion": "success"}
    check_run(run, a, "agent/30-update", 1)
    blocked(check_run, {**run, "conclusion": "failure"}, a, "agent/30-update", 1)
    blocked(check_run, {**run, "head_repository": {"full_name": "fork/repo"}}, a, "agent/30-update", 1)
    print("Release promotion policy self-test passed")


if __name__ == "__main__":
    if sys.argv[1:] == ["--self-test"]:
        self_test()
    else:
        try:
            main()
        except Hold as exc:
            print("Not promoted: " + str(exc))
