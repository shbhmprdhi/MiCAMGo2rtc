# Retired NAS Lab — rootless Android feasibility (14 December 2026 IST)

**Retired at maintainer request.** Alpha60 physical Android API36 preflight: TCP 139/445 and UDP 137/138 permission denied; TCP 4450 loopback available. No camera traffic or LAN listener. Do not pursue NAS, SMB relays, root, or camera-push archiving. Runtime UI and port probe removed in Alpha62 candidate. Prior research below is historical only.

Maintainer requests a separate research experiment, not replacement of selective RDT retrieval. Xiaomi [model-family FAQ](https://www.mi.com/in/product/xiaomi-360-home-security-camera-2k/faq/) and [NAS setup](https://www.mi.com/global/support/article/KA-10233/) describe camera-pushed video to SMB storage on same LAN with an SD card. No evidence that it pushes JPEG, event indexes or arbitrary files, accepts custom port, or which SMB dialect the exact firmware uses. Push is camera-controlled; receiver limits cannot guarantee camera workload or retry behavior.

Rootless Android SMB2/3 servers such as [anSMBserver](https://github.com/mycccc/anSMBserver) use high port 4450. [SimbaDroid](https://f-droid.org/packages/de.buttercookie.simbadroid/) documents root requirement for standard port. SMB1 dialect and privileged port restrictions are independent. No root, SELinux changes, external public share, new permissions or automatic NAS configuration.

Alpha59 candidate: Me > Performance & diagnostics > NAS Lab (experimental) > Test ports > Copy report. Explicit bounded loopback binds only, TCP 139/445/4450 and UDP 137/138, close each immediately; no accept/read, network peer, camera operation or file transfer. A loopback success is not proof of LAN reachability or SMB interoperability. An unavailable standard port is a rootless direct-receiver blocker unless camera allows custom port or user supplies a LAN-only relay. Report records Android API, version and fixed outcomes only; no IPs or secrets. No listener survives the test; closing the app does not configure NAS.

No further NAS experiments authorized. Selective RDT retrieval is the primary path.
