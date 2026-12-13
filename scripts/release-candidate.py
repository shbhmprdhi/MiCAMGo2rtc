#!/usr/bin/env python3
"""Same-run unsigned artifact contract. No secrets, network or APK execution."""
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile

APK = "unsigned.apk"
META = "candidate.json"
MAX_APK = 256 * 1024 * 1024


def need(condition, message):
    if not condition:
        raise ValueError(message)


def version(root):
    props = {}
    for line in (root / "gradle.properties").read_text(encoding="utf-8").splitlines():
        if line.startswith(("homecamVersionName=", "homecamVersionCode=")):
            key, value = line.split("=", 1)
            need(key not in props, "duplicate version property")
            props[key] = value
    name, code = props.get("homecamVersionName", ""), props.get("homecamVersionCode", "")
    need(re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+(?:-[A-Za-z0-9.]+)?", name), "invalid version name")
    need(re.fullmatch(r"[1-9][0-9]{0,8}", code), "invalid version code")
    return name, int(code)


def context(root, sha, run_id):
    need(re.fullmatch(r"[0-9a-f]{40}", sha), "invalid source SHA")
    need(re.fullmatch(r"[1-9][0-9]{0,19}", run_id), "invalid run ID")
    name, code = version(root)
    return {"schema": 1, "source": sha, "run": run_id, "package": "com.homecam.local",
            "versionName": name, "versionCode": code, "apk": APK}


def facts(path):
    need(path.is_file() and not path.is_symlink(), "missing or non-regular APK")
    size = path.stat().st_size
    need(0 < size <= MAX_APK, "APK size out of bounds")
    digest = hashlib.sha256()
    with path.open("rb") as file:
        for chunk in iter(lambda: file.read(1024 * 1024), b""):
            digest.update(chunk)
    return {"size": size, "sha256": digest.hexdigest()}


def check_manifest(path, expected):
    aapt = Path(os.environ["ANDROID_HOME"]) / "build-tools/35.0.0/aapt"
    result = subprocess.run([str(aapt), "dump", "badging", str(path)],
                            check=True, capture_output=True, text=True, timeout=30)
    packages = [line for line in result.stdout.splitlines() if line.startswith("package:")]
    need(len(packages) == 1, "invalid APK package declaration")
    match = re.match(r"^package: name='([^']+)' versionCode='([0-9]+)' versionName='([^']+)'(?: |$)", packages[0])
    need(match and match.groups() == (expected["package"], str(expected["versionCode"]), expected["versionName"]),
         "APK package/version mismatch")
    need(not any(line.startswith("application-debuggable") for line in result.stdout.splitlines()),
         "debuggable release APK")


def stage(source, folder, expected):
    facts(source)
    folder.mkdir(parents=True, exist_ok=False)
    shutil.copyfile(source, folder / APK)
    record = {**expected, **facts(folder / APK)}
    (folder / META).write_text(json.dumps(record, sort_keys=True) + "\n", encoding="utf-8")


def verify(folder, expected):
    need(folder.is_dir() and not folder.is_symlink(), "invalid candidate directory")
    need({p.name for p in folder.iterdir()} == {APK, META}, "unexpected candidate files")
    metadata = folder / META
    need(metadata.is_file() and not metadata.is_symlink() and 0 < metadata.stat().st_size <= 4096,
         "invalid candidate metadata")
    record = json.loads(metadata.read_text(encoding="utf-8"))
    need(record == {**expected, **facts(folder / APK)}, "candidate identity or checksum mismatch")
    return folder / APK


def self_test():
    def blocked(fn, *args):
        try:
            fn(*args)
        except (ValueError, OSError):
            return
        raise AssertionError("invalid candidate accepted")
    with tempfile.TemporaryDirectory() as temp:
        root = Path(temp)
        (root / "gradle.properties").write_text("homecamVersionName=0.2.0-alpha52\nhomecamVersionCode=62\n")
        expected = context(root, "a" * 40, "123")
        source, folder = root / "source.apk", root / "candidate"
        source.write_bytes(b"synthetic unsigned APK")
        stage(source, folder, expected)
        assert verify(folder, expected).read_bytes() == source.read_bytes()
        blocked(verify, folder, {**expected, "run": "124"})
        blocked(verify, folder, {**expected, "source": "b" * 40})
        blocked(verify, folder, {**expected, "versionCode": 63})
        blocked(stage, source, folder, expected)
        (folder / "extra").touch()
        blocked(verify, folder, expected)
        (folder / "extra").unlink()
        (folder / APK).write_bytes(b"tampered")
        blocked(verify, folder, expected)
        (folder / APK).unlink()
        (folder / APK).symlink_to(source)
        blocked(verify, folder, expected)
        (folder / APK).unlink()
        shutil.copyfile(source, folder / APK)
        (folder / META).write_text("{}")
        blocked(verify, folder, expected)
        blocked(context, root, "invalid", "123")
    print("PASS: same-run candidate identity, checksum and file boundary checks")


if __name__ == "__main__":
    args = sys.argv[1:]
    if args == ["--self-test"]:
        self_test()
    else:
        expected = context(Path.cwd(), os.environ["GITHUB_SHA"], os.environ["GITHUB_RUN_ID"])
        if len(args) == 3 and args[0] == "stage":
            source, folder = map(Path, args[1:])
            check_manifest(source, expected)
            stage(source, folder, expected)
            check_manifest(verify(folder, expected), expected)
        elif len(args) == 2 and args[0] == "verify":
            check_manifest(verify(Path(args[1]), expected), expected)
        elif len(args) == 2 and args[0] == "check-apk":
            path = Path(args[1])
            facts(path)
            check_manifest(path, expected)
        else:
            raise SystemExit("Usage: release-candidate.py stage SOURCE DIR | verify DIR | check-apk APK | --self-test")
        print("PASS: release candidate package, version and requested artifact checks")
