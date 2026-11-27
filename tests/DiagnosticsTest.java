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
        for (int i=0;i<300;i++) Diagnostics.frontend("Video error 1");
        if(Diagnostics.snapshot().split("\n").length!=250) throw new AssertionError("Log capacity");
        Diagnostics.clear();
        if(!Diagnostics.snapshot().isEmpty()) throw new AssertionError("Clear failed");
        System.out.println("PASS: diagnostic allowlist, secret exclusion, bounded buffer and clear");
    }
}
