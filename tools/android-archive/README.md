# Android camera archive — experimental companion

This is an independent, read-only SMB **importer**, not an SMB server or direct Xiaomi SD downloader. It does not modify the existing Android APK, go2rtc, credentials, signing or live playback. No laptop-free support is claimed yet unless a separate always-on NAS already receives the footage.

## Try on Android
Install Termux from its official F-Droid/GitHub channel. In Termux:
```sh
pkg update
pkg install python git
termux-setup-storage
git clone -b agent/9-android-archive https://github.com/shbhmprdhi/MiCAMGo2rtc.git
cd MiCAMGo2rtc/tools/android-archive
python -m pip install pysmb
python archive.py probe-port
python -m unittest -v
python archive.py sync --host 192.168.1.20 --server-name MYPC --share CameraRecordings --user YOUR_SMB_USER --dest ~/storage/shared/Movies/MiCamArchive
```
Replace example address, PC name, SMB share and username with your own. Password is prompted and not saved. Use a dedicated read-only SMB account, SMB2+, trusted home Wi-Fi, and an archive folder dedicated to this importer. Optional --remote selects a folder in the share. The PC must be on while copying; its existing Xiaomi NAS setting is unchanged. The tool skips files modified less than five minutes ago and copies incrementally; source files are never deleted. On network failure rerun; completed files survive. A killed process can leave hidden .part files; delete those only after confirming no sync is running. Files with matching size/mtime are treated as already copied (not cryptographic verification); conflicting files are left untouched. Archive folder is shared storage, not an encrypted vault. Do not use public Wi-Fi. SMB2 is not necessarily encrypted; no public exposure or port forwarding. No automatic retention/deletion, background scheduling, timeline, or Android APK yet. Tests use a fake SMB connection; they do not establish physical compatibility.

## Laptop-free investigation
* Official Xiaomi India [FAQ](https://www.mi.com/in/product/xiaomi-360-home-security-camera-2k/faq/) confirms SD+NAS support. Existing laptop SMB is the known baseline. Android TCP 445 may be privileged; probe-port tests only bind permission, not LAN reachability or Xiaomi discovery. A high-port server such as [anSMBserver](https://github.com/mycccc/anSMBserver) is useful only if camera can connect to that port; test with dedicated share on trusted LAN, do not change the production NAS profile before validating.
* [xiaomi-camera-viewer](https://github.com/lubos-hnanicek/xiaomi-camera-viewer) documents a local RDT SD index/file-download path on selected CS2 models, not the target MJSXJ18CM. Review source and license and confirm target internal model/transport and firmware before porting anything. Read-only catalogue and one full MP4 transfer, checksum/codec/duration and speed against known SD recording, no extra cloud queries. Stop on unknown response, never invent commands; existing live viewer must remain unaffected.
* Once verified: implement bounded private engine endpoint using existing local session guard, one download at a time, oldest missing clips first; local archive ledger with stable camera/clip identity, length/integrity check, atomic publication, interruption handling, offline playback, explicit retention and space reserve. Use scheduled Wi-Fi/charging jobs subject to Android background limits; no perpetual background live stream by default. Never delete camera SD data.
* Physical acceptance: compare camera SD catalogue with local archive after Wi-Fi outage, check video/audio, duplicate detection, screen-off behavior, session expiry, both camera live viewing, and storage at 30/180 days. No release or claim of direct protocol compatibility until tests pass.
