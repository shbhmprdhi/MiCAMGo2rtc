"""Sign an AGP-aligned APK with the private Actions secret. Never print it."""
import base64, json, os, pathlib, subprocess, sys, tempfile

source, target = sys.argv[1:]
secret = json.loads(os.environ.pop("HOMECAM_SIGNING_KEY"))
env = os.environ.copy()
env["HOMECAM_KEY_PASSWORD"] = secret["password"]
sdk = pathlib.Path(env["ANDROID_HOME"]) / "build-tools" / "35.0.0"
with tempfile.TemporaryDirectory() as tmp:
    key = pathlib.Path(tmp) / "homecam.p12"
    key.write_bytes(base64.b64decode(secret["keystore"], validate=True))
    key.chmod(0o600)
    subprocess.run([str(sdk / "apksigner"), "sign", "--ks", str(key),
                    "--ks-type", "PKCS12", "--ks-key-alias", "homecam",
                    "--ks-pass", "env:HOMECAM_KEY_PASSWORD",
                    "--key-pass", "env:HOMECAM_KEY_PASSWORD",
                    "--out", target, source], env=env, check=True)
