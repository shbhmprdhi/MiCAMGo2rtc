#!/usr/bin/env python3
"""Conservative alpha CI profile: exact path allowlist, no authorization or signing."""
import subprocess
import sys

ROUTINE = {
    "app/src/main/java/com/homecam/local/ArchiveLab.kt",
    "app/src/androidTest/java/com/homecam/local/ArchiveFrameTest.kt",
    "engine/rdt_probe.go", "engine/rdt_probe_test.go",
    "web/homecam.html", "web/homecam.js", "web/session-policy.js",
    "tests/session-policy.test.mjs",
}
META = {"gradle.properties", "release-notes.txt", "README.md"}
def props(raw):
    lines = raw.decode("utf-8").splitlines()
    values = {}
    kept = []
    for line in lines:
        key, sep, value = line.partition("=")
        if key in ("homecamVersionCode", "homecamVersionName") and sep:
            if key in values:
                raise ValueError("duplicate version")
            values[key] = value
        else:
            kept.append(line)
    return kept, int(values["homecamVersionCode"]), values["homecamVersionName"]

def routine(paths, before, after):
    names = set(paths)
    if not names.intersection(ROUTINE) or not {"gradle.properties","release-notes.txt"} <= names:
        return False
    if any(p not in ROUTINE and p not in META and not p.startswith("docs/agent/") for p in names):
        return False
    try:
        old, c1, n1 = props(before)
        new, c2, n2 = props(after)
        return old == new and c2 == c1 + 1 and n1 != n2
    except (ValueError, KeyError, UnicodeError):
        return False

def git(*args):
    return subprocess.check_output(["git", *args])

def self_test():
    old=b"homecamVersionCode=73\nhomecamVersionName=0.2.0-alpha63\ngo2rtcVersion=1.9.15\n"
    new=old.replace(b"Code=73",b"Code=74").replace(b"alpha63",b"alpha64")
    p=["engine/rdt_probe.go","gradle.properties","release-notes.txt"]
    assert routine(p,old,new)
    for name in [".github/workflows/android.yml","scripts/sign-apk.py","engine/offline.go","engine/camera_registry.go","app/src/main/java/com/homecam/local/EngineControl.kt","app/build.gradle","SECURITY.md","AGENTS.md"]:
        assert not routine(p+[name],old,new), name
    assert not routine(p,old,old)
    assert not routine(p,old,new.replace(b"1.9.15",b"1.9.16"))
    assert not routine(["gradle.properties","release-notes.txt"],old,new)
    assert not routine(p,old,b"invalid")
    print("Alpha release profile self-test passed")

if __name__ == "__main__":
    if sys.argv[1:] == ["--self-test"]:
        self_test()
    elif len(sys.argv) == 3:
        try:
            before, after = sys.argv[1:]
            names = git("diff","--name-only","--no-renames","-z",before,after).decode("utf-8").split("\0")
            names = [p for p in names if p]
            print("fast" if routine(names,git("show",before+":gradle.properties"),git("show",after+":gradle.properties")) else "full")
        except (subprocess.CalledProcessError, OSError, UnicodeError):
            print("full")
    else:
        raise SystemExit("usage: alpha-release-profile.py BASE HEAD | --self-test")
