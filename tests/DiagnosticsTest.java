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
        Diagnostics.setVerbose(false);
        for (int i=0;i<300;i++) Diagnostics.frontend("Video error 1");
        if(Diagnostics.snapshot().split("\n").length!=250) throw new AssertionError("Log capacity");
        Diagnostics.clear();
        if(!Diagnostics.snapshot().isEmpty()) throw new AssertionError("Clear failed");
        System.out.println("PASS: diagnostic allowlist, secret exclusion, bounded buffer and clear");
    }
}
