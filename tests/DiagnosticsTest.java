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
        Diagnostics.frontend("Media element error disposed aborted");
        Diagnostics.frontend("Media element error active decode");
        Diagnostics.frontend("Media element error active network privateToken");
        if(!Diagnostics.snapshot().contains("Media element error disposed aborted")||!Diagnostics.snapshot().contains("Media element error active decode")||Diagnostics.snapshot().contains("privateToken"))throw new AssertionError("Media element allowlist");
        Diagnostics.frontend("Playback C1 home start sd mse");
        Diagnostics.frontend("Playback C2 full first 3 mse 2304x1296 3617 ms");
        Diagnostics.frontend("Playback C1 home sample sd mse 640x360 video h265 audio none fps 15 frames 150 dropped 0 buffered 300 ms");
        Diagnostics.frontend("Playback C1 full switch sd to 3 fullscreen");
        Diagnostics.frontend("Playback C1 full audio rtc-track");
        Diagnostics.frontend("Playback C1 full motor left sent");
        if(!Diagnostics.snapshot().contains("motor left sent"))throw new AssertionError("Motor log absent");
        Diagnostics.frontend("Playback C1 full failure watchdog 3 mse");
        Diagnostics.frontend("Playback C2 home failure startup-timeout sd mse");
        Diagnostics.frontend("Playback C2 home local recovery admitted");
        Diagnostics.frontend("Playback C2 home local recovery admitted privateToken");
        if(!Diagnostics.snapshot().contains("startup-timeout")||!Diagnostics.snapshot().contains("local recovery admitted")||Diagnostics.snapshot().contains("privateToken"))throw new AssertionError("Recovery diagnostics");
        Diagnostics.frontend("Playback C1 home start sd mse xiaomi://privateToken");
        Diagnostics.frontend("Playback C1 home sample sd mse 640x360 video h265 audio secret fps 15 frames 150 dropped 0 buffered 300 ms");
        log=Diagnostics.snapshot();
        if(!log.contains("C2 full first 3 mse 2304x1296 3617 ms") || !log.contains("fps 15 frames 150 dropped 0") || !log.contains("switch sd to 3 fullscreen") || !log.contains("audio rtc-track") || !log.contains("failure watchdog") || log.contains("privateToken") || log.contains("audio secret")) throw new AssertionError("Playback allowlist");
        Diagnostics.engine("homecam_miss_timing 15 connect 300 media 20 probe 800 ms");
        Diagnostics.engine("homecam_miss_first 15 keyframe 1200 ms");
        Diagnostics.engine("homecam_miss_first 15 packet 100 ms secret");
        Diagnostics.engine("homecam_miss_stop 15 media ok 4 close error 8 ms");
        Diagnostics.engine("homecam_miss_exit 15 1234 ms");
        Diagnostics.engine("homecam_miss_stop 15 media ok 4 close error 8 ms privateToken");
        if(!Diagnostics.snapshot().contains("Engine stop 15 media ok 4 close error 8 ms")||!Diagnostics.snapshot().contains("Engine exit 15 1234 ms")||Diagnostics.snapshot().contains("privateToken"))throw new AssertionError("Producer stop allowlist");
        if(!Diagnostics.snapshot().contains("Engine first 15 keyframe 1200 ms")||Diagnostics.snapshot().contains("ms secret"))throw new AssertionError("Engine timing allowlist");
        Diagnostics.engine("homecam_session 1-2d accepted");
        Diagnostics.engine("homecam_session 1-2d accepted privateToken");
        if(!Diagnostics.snapshot().contains("Session age 1-2d accepted")||Diagnostics.snapshot().contains("privateToken"))throw new AssertionError("Session diagnostic allowlist");
        Diagnostics.engine("homecam_session_detail C2 A1 age 127 min unreachable auth-unknown other 120 ms");
        Diagnostics.engine("homecam_session_detail C2 A1 age 127 min unreachable auth-unknown other 120 ms privateToken");
        Diagnostics.frontend("Session renewal C2 manual requested");
        if(!Diagnostics.sessionSnapshot().contains("age 127 min unreachable auth-unknown")||!Diagnostics.sessionSnapshot().contains("manual requested")||Diagnostics.sessionSnapshot().contains("privateToken"))throw new AssertionError("Session history allowlist");
        Diagnostics.setVerbose(false);
        Diagnostics.engine("homecam_session_detail C2 A2 age 150 min accepted none none 50 ms");
        if(!Diagnostics.sessionSnapshot().contains("age 150 min accepted")||Diagnostics.snapshot().contains("age 150 min accepted"))throw new AssertionError("History independent of verbose");
        Diagnostics.frontend("Playback C3 home start sd mse");
        if(Diagnostics.snapshot().contains("C3 home")) throw new AssertionError("Playback verbosity");
        for (int i=0;i<300;i++) Diagnostics.frontend("Video error 1");
        if(Diagnostics.snapshot().split("\n").length!=250) throw new AssertionError("Log capacity");
        Diagnostics.clear();
        if(!Diagnostics.snapshot().isEmpty()) throw new AssertionError("Clear failed");
        try {
            java.io.File dir=java.nio.file.Files.createTempDirectory("homecam-diagnostic-test").toFile();
            java.io.File file=new java.io.File(dir,"history");
            java.util.ArrayDeque<String> ring=new java.util.ArrayDeque<>();
            for(int i=0;i<1100;i++)DiagnosticStore.append(ring,"safe "+i,1000);
            DiagnosticStore.append(ring,"unsafe\nline",1000);
            DiagnosticStore.write(file,new java.util.ArrayList<>(ring));
            java.util.ArrayDeque<String> restored=DiagnosticStore.read(file,1000);
            if(restored.size()!=1000||!"safe 100".equals(restored.peekFirst())||!"safe 1099".equals(restored.peekLast()))throw new AssertionError("Persisted ring");
            DiagnosticStore.write(file,java.util.Collections.emptyList());
            if(!DiagnosticStore.read(file,1000).isEmpty())throw new AssertionError("Persisted clear");
            java.nio.file.Files.delete(file.toPath());java.nio.file.Files.delete(dir.toPath());
        } catch(java.io.IOException e){throw new AssertionError(e);}
        Diagnostics.clearSessions();
        Diagnostics.frontend("Benchmark begin");
        Diagnostics.frontend("Benchmark C1 idle memory hostPssKiB 1234 goHeapKiB -1");
        Diagnostics.frontend("Benchmark C1 sd memory hostPssKiB 1234 goHeapKiB 567 enginePssKiB -1 engineRssKiB 2048");
        Diagnostics.frontend("Benchmark C1 sd memory hostPssKiB 1234 goHeapKiB 567 enginePssKiB -1 engineRssKiB 2048 privateToken");
        if(!Diagnostics.sessionSnapshot().contains("enginePssKiB -1 engineRssKiB 2048")||Diagnostics.sessionSnapshot().contains("privateToken"))throw new AssertionError("Memory allowlist");
        if(!Diagnostics.webViewError("Uncaught (in promise) AbortError: privateToken","video-rtc.js",77).equals("aborted @ video-rtc.js:77"))throw new AssertionError("Browser classification");
        if(!Diagnostics.webViewError("Uncaught TypeError: privateToken","http://127.0.0.1/privateToken",-1).equals("type error @ unknown:0"))throw new AssertionError("Browser secret exclusion");
        Diagnostics.frontend("Benchmark C1 overlap high 3 mse pass 2304x1296 firstMs 400 sampleMs 4000 frames 60 fps 15 dropped 0");
        Diagnostics.frontend("Benchmark C1 overlap high 3 mse pass 2304x1296 firstMs 400 sampleMs 4000 frames 60 fps 15 dropped 0 privateToken");
        Diagnostics.frontend("Benchmark C1 overlap cleanup 3 idle 200 ms");
        Diagnostics.frontend("Benchmark C1 overlap cleanup 3 idle 200 ms privateToken");
        if(!Diagnostics.sessionSnapshot().contains("cleanup 3 idle 200 ms")||Diagnostics.sessionSnapshot().contains("privateToken"))throw new AssertionError("Cleanup allowlist");
        Diagnostics.frontend("Benchmark complete");
        Diagnostics.engine("homecam_session_detail C2 A1 age 127 min unreachable auth-unknown other 120 ms");
        String report=Diagnostics.report();
        if(!report.contains("hostPssKiB 1234")||!report.contains("firstMs 400")||!report.contains("unreachable auth-unknown other: 1")||report.contains("privateToken"))throw new AssertionError(report);
        Diagnostics.frontend("Benchmark begin");
        Diagnostics.frontend("Benchmark cancelled");
        if(Diagnostics.report().contains("firstMs 400"))throw new AssertionError("Old benchmark included");
        Diagnostics.clearSessions();
        Diagnostics.clear();
        long first=Diagnostics.engineRunStarted();
        Diagnostics.frontend("Camera order C2 C1");
        Diagnostics.engineForRun(first,"homecam_session_detail C2 A1 age 20 min failed media-probe eof 100 ms");
        Diagnostics.add("Old generation event");
        long second=Diagnostics.engineRunStarted();
        Diagnostics.frontendForRun(second,"Camera order C1 C2");
        Diagnostics.frontendForRun(first,"Camera order C2 C1");
        Diagnostics.addForRun(first,"Late old generation event");
        Diagnostics.frontend("Camera order C1 privateToken");
        Diagnostics.engineForRun(first,"homecam_session_detail C2 A9 age 21 min unreachable transport timeout 50 ms");
        Diagnostics.engineForRun(second,"homecam_session_detail C1 A1 age 22 min accepted none none 100 ms");
        Diagnostics.engineForRun(second,"homecam_session_detail C1 A2 age 22 min accepted none none 101 ms");
        Diagnostics.nativeSample(first,1,"3","closed","true",2304,1296,1000,100,20,1);
        Diagnostics.nativeSample(second,2,"3","closed","true",2304,1296,1000,100,20,1,10,12,80,12345);
        Diagnostics.nativeSample(second,2,"3","closed","true",2304,1296,1000,100,20,1,1001,12,80,12345);
        Diagnostics.nativeSample(second,2,"3","error","unknown",0,0,1000,2000,-1,-1);
        Diagnostics.nativeSample(second,2,"privateToken","closed","true",2304,1296,1000,100,20,1);
        String correlated=Diagnostics.report();
        if(!correlated.contains("Native sample C2 3 closed hardware true 2304x1296 elapsed 1000 ms firstMs 100 rendered 20 dropped 1")||
            !correlated.contains("headerMs 10 firstReadMs 12 decoderMs 80 closeHostPssKiB 12345")||
            correlated.contains("headerMs 1001")||correlated.contains("Native sample C1")||correlated.contains("firstMs 2000"))throw new AssertionError("Native sample generation/bounds");
        for(int i=0;i<6;i++)Diagnostics.nativeSample(second,2,"sd","closed","true",640,360,2000+i,200,30,0);
        for(int i=0;i<300;i++)Diagnostics.add("native summary eviction test");
        String preserved=Diagnostics.report();
        if(preserved.contains("elapsed 2000 ms")||preserved.contains("elapsed 2001 ms")||!preserved.contains("elapsed 2005 ms")||
            !preserved.contains("Latest native video tests"))throw new AssertionError("Native summary report bound/persistence");
        if(!correlated.contains("Dashboard order, top to bottom: C1 C2")||!correlated.contains("failed media-probe eof: 1")||!correlated.contains("accepted none none: 2")||!correlated.contains("C1 A1 age 22")||!correlated.contains("C1 A2 age 22")||correlated.contains("C2 A1 age 20")||correlated.contains("C2 A9")||correlated.contains("Old generation event")||correlated.contains("Late old generation event")||correlated.contains("privateToken"))throw new AssertionError(correlated);
        Diagnostics.frontend("Benchmark begin");
        Diagnostics.nativeSample(second,1,"3","pass","true",2304,1296,6000,2000,80,0,100,110,1800,12345,true);
        Diagnostics.nativeEnergy(second,1,300,0,1);
        Diagnostics.nativeEnergy(first,1,999,0,1);
        Diagnostics.nativeEnergy(second,1,300,0,7);
        Diagnostics.frontend("Benchmark C1 high buffer samples 20 medianMs 650 maxMs 950 pendingPeakBytes 12345");
        Diagnostics.frontend("Benchmark C1 high buffer samples 25 medianMs 650 maxMs 950 pendingPeakBytes 12345");
        Diagnostics.frontend("MSE failure overflow");
        Diagnostics.frontend("MSE failure privateToken");
        Diagnostics.frontend("Benchmark C1 high energy hostCpuMs 250 thermal 0 to 1");
        Diagnostics.frontend("Benchmark C1 high energy hostCpuMs 250 thermal 0 to 9");
        Diagnostics.frontend("Benchmark C1 handoff sd-to-3 pass firstMs 500");
        Diagnostics.frontend("Benchmark C1 handoff 3-to-sd failed firstMs -1");
        Diagnostics.frontend("Benchmark C1 handoff cleanup sd idle 12 ms");
        Diagnostics.frontend("Benchmark C1 handoff 3-to-sd pass firstMs privateToken");
        Diagnostics.frontend("Benchmark C1 native cleanup 3 idle 12 ms");
        Diagnostics.frontend("Benchmark C1 native result pass");
        Diagnostics.frontend("Benchmark C2 native skipped");
        Diagnostics.frontend("Benchmark C1 native result privateToken");
        Diagnostics.frontend("Benchmark complete");
        String combined=Diagnostics.report();
        if(!combined.contains("C1 native 3 pass hardware true")||!combined.contains("sampleMs 4000")||
            !combined.contains("C1 native cleanup 3 idle 12 ms")||!combined.contains("C1 native result pass")||
            !combined.contains("C2 native skipped")||!combined.contains("handoff sd-to-3 pass firstMs 500")||
            !combined.contains("handoff 3-to-sd failed firstMs -1")||!combined.contains("handoff cleanup sd idle 12 ms")||!combined.contains("native energy hostCpuMs 300 thermal 0 to 1")||
            !combined.contains("high energy hostCpuMs 250 thermal 0 to 1")||!combined.contains("high buffer samples 20 medianMs 650 maxMs 950 pendingPeakBytes 12345")||
            combined.contains("high buffer samples 25")||combined.contains("hostCpuMs 999")||
            combined.contains("thermal 0 to 7")||combined.contains("thermal 0 to 9")||combined.contains("privateToken"))throw new AssertionError("Combined benchmark report");
        Diagnostics.setVerbose(true);
        Diagnostics.frontend("Playback C1 full retention selected held");
        Diagnostics.frontend("Playback C2 full handoff refused cooldown");
        Diagnostics.frontend("Playback C1 home retention selected reuse");
        Diagnostics.frontend("Playback C1 home retention selected privateToken");
        for(int i=0;i<30;i++)Diagnostics.add("unrelated event "+i);
        String continuity=Diagnostics.report();
        if(!continuity.contains("Recent continuity events")||
            !continuity.contains("Playback C1 full retention selected held")||
            !continuity.contains("Playback C2 full handoff refused cooldown")||
            !continuity.contains("Playback C1 home retention selected reuse")||
            continuity.contains("privateToken"))throw new AssertionError("Continuity diagnostics");
        Diagnostics.clearSessions();
        if(!Diagnostics.sessionSnapshot().isEmpty())throw new AssertionError("History clear");
        StartupHistory starts=new StartupHistory();
        for(int i=0;i<12;i++) {
            StartupHistory.Sample row=new StartupHistory.Sample("0.2.0-alpha51",java.time.Instant.ofEpochSecond(1800000000L+i).toString(),"fresh-engine");
            row.dashboardMs=100;row.expected=2;starts.accept(row.encode());
            row.firstMs=200+i;row.allMs=300+i;row.status="complete";starts.accept(row.encode());
        }
        if(starts.snapshot().size()!=10||!starts.report("0.2.0-alpha51").contains("First frame: n=10 median 206.5 ms max 211 ms"))throw new AssertionError("Startup cohort history");
        if(!starts.report("0.2.0-alpha51").contains("First under 1 s: 10/10")||
            !starts.report("0.2.0-alpha51").contains("All under 1 s: 10/10")||
            !starts.report("0.2.0-alpha51").contains("dashboard 100 ms")||
            !starts.report("0.2.0-alpha52").contains("Retained starts: 0")||
            !starts.report("0.2.0-alpha52").contains("[0.2.0-alpha51] complete"))throw new AssertionError("Startup phases and version separation");
        StartupHistory.Sample attached=new StartupHistory.Sample("0.2.0-alpha51","2027-01-16T00:00:00Z","existing-engine");
        attached.dashboardMs=90;attached.expected=2;attached.firstMs=130;attached.status="incomplete";starts.accept(attached.encode());
        starts.accept("secret http://127.0.0.1/privateToken");
        if(starts.snapshot().size()!=11||!starts.report("0.2.0-alpha51").contains("existing-engine incomplete")||starts.report("0.2.0-alpha51").contains("privateToken"))throw new AssertionError("Startup bounded schema");
        try {
            java.io.File dir=java.nio.file.Files.createTempDirectory("homecam-startup-test").toFile();
            java.io.File file=new java.io.File(dir,"startup");
            DiagnosticStore.write(file,starts.snapshot());
            StartupHistory loaded=new StartupHistory();
            for(String row:DiagnosticStore.read(file,11))loaded.accept(row);
            if(!loaded.report("0.2.0-alpha51").equals(starts.report("0.2.0-alpha51")))throw new AssertionError("Startup history round trip");
            java.nio.file.Files.delete(file.toPath());java.nio.file.Files.delete(dir.toPath());
        } catch(java.io.IOException ex) {throw new AssertionError(ex);}
        Diagnostics.startup(attached);
        for(int i=0;i<300;i++)Diagnostics.add("eviction "+i);
        if(!Diagnostics.report().contains("First initial camera frame: 130 ms"))throw new AssertionError("Startup independent of rolling log");
        Diagnostics.clearSessions();
        if(!Diagnostics.report().contains("Latest startup performance (Activity start; -1/unavailable = not measured)\nNot recorded."))throw new AssertionError("Startup clear");
        System.out.println("PASS: diagnostic allowlist, secret exclusion, bounded buffer and persistent history");
    }
}
