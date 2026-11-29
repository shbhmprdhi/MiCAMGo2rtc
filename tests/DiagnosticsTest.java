package com.homecam.local;
public class DiagnosticsTest {
    public static void main(String[] args) {
        Diagnostics.clear();
        Diagnostics.engine("WARN xiaomi timeout xiaomi://1234567890:i2@192.168.1.4?did=secret V1:privateToken");
        Diagnostics.frontend("API POST xiaomi 401");
        Diagnostics.frontend("Connect HD mse");
        Diagnostics.frontend("First frame 830 ms");
        Diagnostics.frontend("secret V1:privateToken");
        String log=Diagnostics.snapshot();
        if (!log.contains("timeout") || !log.contains("API POST xiaomi 401") || !log.contains("830 ms")) throw new AssertionError(log);
        for (String secret : new String[]{"1234567890","192.168.1.4","privateToken","did=secret","xiaomi://"}) if(log.contains(secret)) throw new AssertionError("Sensitive log data");
        Diagnostics.frontend("Upstream cs2+tcp private bytes 1234");
        if(Diagnostics.snapshot().contains("bytes 1234")) throw new AssertionError("Verbose must default off");
        Diagnostics.setVerbose(true);
        Diagnostics.engine("INFO homecam_cloud_begin");
        Diagnostics.engine("INFO homecam_camera_ok");
        Diagnostics.frontend("Upstream cs2+tcp private bytes 1234");
        Diagnostics.frontend("Upstream cs2+tcp 192.168.1.4 bytes 1234");
        if(!Diagnostics.snapshot().contains("session credential request started") || !Diagnostics.snapshot().contains("private bytes 1234") || Diagnostics.snapshot().contains("192.168.1.4")) throw new AssertionError("Verbose allowlist");
        Diagnostics.frontend("Playback C1 home start sd mse");
        Diagnostics.frontend("Playback C2 full first 3 mse 2304x1296 3617 ms");
        Diagnostics.frontend("Playback C1 home sample sd mse 640x360 video h265 audio none fps 15 frames 150 dropped 0 buffered 300 ms");
        Diagnostics.frontend("Playback C1 full switch sd to 3 fullscreen");
        Diagnostics.frontend("Playback C1 full audio rtc-track");
        Diagnostics.frontend("Playback C1 full motor left sent");
        if(!Diagnostics.snapshot().contains("motor left sent"))throw new AssertionError("Motor log absent");
        Diagnostics.frontend("Playback C1 full failure watchdog 3 mse");
        Diagnostics.frontend("Playback C1 home start sd mse xiaomi://privateToken");
        Diagnostics.frontend("Playback C1 home sample sd mse 640x360 video h265 audio secret fps 15 frames 150 dropped 0 buffered 300 ms");
        log=Diagnostics.snapshot();
        if(!log.contains("C2 full first 3 mse 2304x1296 3617 ms") || !log.contains("fps 15 frames 150 dropped 0") || !log.contains("switch sd to 3 fullscreen") || !log.contains("audio rtc-track") || !log.contains("failure watchdog") || log.contains("privateToken") || log.contains("audio secret")) throw new AssertionError("Playback allowlist");
        Diagnostics.engine("homecam_miss_timing 15 connect 300 media 20 probe 800 ms");
        Diagnostics.engine("homecam_miss_first 15 keyframe 1200 ms");
        Diagnostics.engine("homecam_miss_first 15 packet 100 ms secret");
        if(!Diagnostics.snapshot().contains("Engine first 15 keyframe 1200 ms")||Diagnostics.snapshot().contains("ms secret"))throw new AssertionError("Engine timing allowlist");
        Diagnostics.engine("homecam_session 1-2d accepted");
        Diagnostics.engine("homecam_session 1-2d accepted privateToken");
        if(!Diagnostics.snapshot().contains("Session age 1-2d accepted")||Diagnostics.snapshot().contains("privateToken"))throw new AssertionError("Session diagnostic allowlist");
        Diagnostics.setVerbose(false);
        Diagnostics.frontend("Playback C3 home start sd mse");
        if(Diagnostics.snapshot().contains("C3 home")) throw new AssertionError("Playback verbosity");
        for (int i=0;i<300;i++) Diagnostics.frontend("Video error 1");
        if(Diagnostics.snapshot().split("\n").length!=250) throw new AssertionError("Log capacity");
        Diagnostics.clear();
        if(!Diagnostics.snapshot().isEmpty()) throw new AssertionError("Clear failed");
        System.out.println("PASS: diagnostic allowlist, secret exclusion, bounded buffer and clear");
    }
}
