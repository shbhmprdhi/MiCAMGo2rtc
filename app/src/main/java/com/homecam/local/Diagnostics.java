package com.homecam.local;

import java.util.ArrayDeque;
import java.util.Locale;
import java.time.Instant;
import java.io.File;
import java.util.ArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

final class Diagnostics {
    private static final int LIMIT = 250;
    private static volatile boolean verbose;
    static void setVerbose(boolean enabled) { verbose=enabled; add(enabled ? "Verbose diagnostics enabled" : "Verbose diagnostics disabled"); }
    private static final int SESSION_LIMIT = 1000;
    private static final ArrayDeque<String> lines = new ArrayDeque<>(), history = new ArrayDeque<>();
    private static File recentFile, historyFile, startupFile;
    private static final StartupHistory startupHistory = new StartupHistory();
    private static String version = "unknown";
    private static long engineGeneration;
    private static final String ENGINE_RUN = "Engine diagnostic generation started";
    static synchronized long engineRunStarted() {
        session(ENGINE_RUN,true);
        return ++engineGeneration;
    }
    static synchronized void engineForRun(long generation,String line) {
        if(generation==engineGeneration)engine(line);
    }
    static synchronized long currentEngineGeneration(){return engineGeneration;}
    static synchronized void frontendForRun(long generation,String event){if(generation==engineGeneration)frontend(event);}
    static synchronized void addForRun(long generation,String event){if(generation==engineGeneration)add(event);}
    private static boolean scheduled, dirtyRecent, dirtyHistory, dirtyStartup, storageError;
    private static final ScheduledExecutorService writer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "diagnostic-store"); t.setDaemon(true); return t;
    });
    static synchronized void initialize(File directory, String appVersion) {
        if (recentFile != null) return;
        version = appVersion.matches("[0-9A-Za-z.-]{1,48}") ? appVersion : "unknown";
        recentFile = new File(directory, "diagnostics-recent.v1");
        historyFile = new File(directory, "diagnostics-sessions.v1");
        startupFile = new File(directory, "diagnostics-startup.v1");
        try { for (String row : DiagnosticStore.read(startupFile, 11)) startupHistory.accept(row); }
        catch (Exception e) { storageError = true; }
        try { lines.addAll(DiagnosticStore.read(recentFile, LIMIT)); } catch (Exception e) { storageError = true; }
        try { history.addAll(DiagnosticStore.read(historyFile, SESSION_LIMIT)); } catch (Exception e) { storageError = true; }
        while (lines.size() > LIMIT) lines.removeFirst();
        while (history.size() > SESSION_LIMIT) history.removeFirst();
    }
    static synchronized void startup(StartupHistory.Sample sample) {
        startupHistory.accept(sample.encode());
        // Keep interim measurements in RAM; defer new file writes until the
        // cohort completes or is abandoned, avoiding startup-time disk sync.
        if (!sample.status.equals("pending")) {
            dirtyStartup = true;
            schedule();
        }
    }
    static synchronized void add(String event) {
        DiagnosticStore.append(lines, Instant.now() + " [" + version + "] " + event, LIMIT);
        dirtyRecent = true;
        schedule();
    }
    private static synchronized void session(String event, boolean showRecent) {
        DiagnosticStore.append(history, Instant.now() + " [" + version + "] " + event, SESSION_LIMIT);
        dirtyHistory = true;
        if (showRecent) add(event);
        schedule();
    }
    private static synchronized void schedule() {
        if (recentFile == null || scheduled) return;
        scheduled = true;
        writer.schedule(Diagnostics::save, 250, TimeUnit.MILLISECONDS);
    }
    private static void save() {
        ArrayList<String> recent, sessions, starts;
        File rf, hf, sf;
        synchronized (Diagnostics.class) {
            rf = recentFile; hf = historyFile; sf = startupFile;
            recent = dirtyRecent ? new ArrayList<>(lines) : null;
            sessions = dirtyHistory ? new ArrayList<>(history) : null;
            starts = dirtyStartup ? startupHistory.snapshot() : null;
            dirtyRecent = dirtyHistory = dirtyStartup = false;
        }
        boolean failed = false;
        try { if (recent != null) DiagnosticStore.write(rf, recent); } catch (Exception e) { failed = true; }
        try { if (sessions != null) DiagnosticStore.write(hf, sessions); } catch (Exception e) { failed = true; }
        try { if (starts != null) DiagnosticStore.write(sf, starts); } catch (Exception e) { failed = true; }
        synchronized (Diagnostics.class) {
            if (failed) storageError = true;
            scheduled = false;
            if (dirtyRecent || dirtyHistory || dirtyStartup) schedule();
        }
    }
    static synchronized void nativeSample(long generation,int camera,String profile,String reason,String hardware,int width,int height,long elapsed,long first,int rendered,int dropped) {
        nativeSample(generation,camera,profile,reason,hardware,width,height,elapsed,first,rendered,dropped,-1,-1,-1,-1);
    }
    static synchronized void nativeSample(long generation,int camera,String profile,String reason,String hardware,int width,int height,long elapsed,long first,int rendered,int dropped,long header,long read,long decoder,long hostPss) {
        nativeSample(generation,camera,profile,reason,hardware,width,height,elapsed,first,rendered,dropped,header,read,decoder,hostPss,false);
    }
    static synchronized void nativeSample(long generation,int camera,String profile,String reason,String hardware,int width,int height,long elapsed,long first,int rendered,int dropped,long header,long read,long decoder,long hostPss,boolean automated) {
        if(generation!=engineGeneration||camera<0||camera>9999||profile==null||!profile.matches("sd|hd|3|auto|unknown")||
            reason==null||!reason.matches("closed|error|timeout|limit|pass|failed|resolution|cancelled")||hardware==null||!hardware.matches("true|false|unknown")||
            width<0||width>99999||height<0||height>99999||elapsed<0||elapsed>999999||first< -1||first>elapsed||
            rendered< -1||dropped< -1||header< -1||header>elapsed||read< -1||read>elapsed||
            decoder< -1||decoder>elapsed||hostPss< -1||hostPss>99999999)return;
        String metrics=profile+" "+reason+" hardware "+hardware+" "+width+"x"+height+
            " elapsed "+elapsed+" ms firstMs "+first+" rendered "+rendered+" dropped "+dropped+
            " headerMs "+header+" firstReadMs "+read+" decoderMs "+decoder+" closeHostPssKiB "+hostPss;
        if(automated)session("Benchmark C"+camera+" native "+metrics+" sampleMs "+(first<0?-1:elapsed-first),false);
        else session("Native sample C"+camera+" "+metrics,true);
    }
    static synchronized void nativeEnergy(long generation,int camera,long cpu,int before,int after){
        if(generation!=engineGeneration||camera<1||camera>9999||cpu< -1||cpu>99999999||before< -1||before>6||after< -1||after>6)return;
        session("Benchmark C"+camera+" native energy hostCpuMs "+cpu+" thermal "+before+" to "+after,false);
    }
    static synchronized String snapshot() { return String.join("\n", lines); }
    static synchronized String sessionSnapshot() { return String.join("\n", history); }
    // One compact report; preserve the bounded historical stores, but never dump them.
    static synchronized String report() {
        StringBuilder out = new StringBuilder(startupHistory.report(version));
        out.append("\nLatest benchmark (may predate current engine run; local only; -1 = unavailable)\n");
        ArrayList<String> bench = new ArrayList<>(), nativeSamples = new ArrayList<>();
        java.util.LinkedHashMap<String,Integer> sessionCounts = new java.util.LinkedHashMap<>();
        java.util.LinkedHashMap<String,String> latest = new java.util.LinkedHashMap<>();
        String prefix = "[" + version + "] ";
        String generationStart = "unknown", cameraOrder = "unknown";
        for (String line : history) {
            if (!line.contains(prefix)) continue;
            String e = line.substring(line.indexOf(prefix)+prefix.length());
            if(e.equals(ENGINE_RUN)){latest.clear();cameraOrder="unknown";generationStart=line.substring(0,line.indexOf(prefix)).trim();continue;}
            if(e.startsWith("Camera order")){cameraOrder=e.substring("Camera order".length()).trim();continue;}
            if (e.equals("Benchmark begin")) { bench.clear(); bench.add("Started UTC: "+line.substring(0,line.indexOf(prefix)).trim()); }
            if (e.startsWith("Benchmark ")) { if (bench.size()<64) bench.add(e.substring(10)); continue; }
            if (e.startsWith("Native sample ")) {
                if(nativeSamples.size()>=4)nativeSamples.remove(0);
                nativeSamples.add(line);continue;
            }
            if (e.startsWith("Session C")) {
                String[] parts=e.split(" ");
                if(parts.length==11 && !parts[6].equals("attempt")) {
                    String key=parts[6]+" "+parts[7]+" "+parts[8];
                    sessionCounts.merge(key,1,Integer::sum);
                    String id=parts[1]+" "+parts[2]; latest.remove(id); latest.put(id,line);
                }
            } else if(e.startsWith("Xiaomi cloud:")||e.startsWith("Account protection:")) sessionCounts.merge(e,1,Integer::sum);
        }
        if(bench.isEmpty())out.append("Not run on this version.\n");else for(String e:bench)out.append(e).append('\n');
        out.append("\nLatest native video tests (current version; may predate current engine run; C0 = unknown)\n");
        if(nativeSamples.isEmpty())out.append("Not recorded on this version.\n");else for(String e:nativeSamples)out.append(e).append('\n');
        out.append("\nCamera labels (latest engine run only; C0 = unknown)\nEngine start UTC: ").append(generationStart).append("\nDashboard order, top to bottom: ").append(cameraOrder.isEmpty()?"none":cameraOrder).append("\n");
        out.append("\nSession outcomes (retained events, current version; recent attempts from latest engine run)\n");
        for(var item:sessionCounts.entrySet())out.append(item.getKey()).append(": ").append(item.getValue()).append('\n');
        ArrayList<String> outcomes=new ArrayList<>(latest.values()); 
        for(int i=Math.max(0,outcomes.size()-12);i<outcomes.size();i++)out.append(outcomes.get(i)).append('\n');
        out.append("\nRecent continuity events (latest engine run; detailed diagnostics)\n");
        ArrayList<String> continuity=new ArrayList<>();
        for(String line:lines){
            if(!line.contains(prefix))continue;
            String e=line.substring(line.indexOf(prefix)+prefix.length());
            if(e.equals(ENGINE_RUN)){continuity.clear();continue;}
            if(e.matches(PLAYBACK+"(handoff runtime (start|pass|fallback|blocked|cancelled)|handoff refused (limit|ineligible|profile|disabled|busy|cooldown|stale)|retention (peer (held|expired|reuse|stale)|selected (held|expired|reuse|stale|original)))")){
                if(continuity.size()>=24)continuity.remove(0);
                continuity.add(line.substring(0,line.indexOf(prefix)).trim()+" "+e);
            }
        }
        if(continuity.isEmpty())out.append("Not recorded.\n");else for(String e:continuity)out.append(e).append('\n');
        out.append("\nRecent useful events (latest engine run; last UTC per event)\n");
        java.util.LinkedHashMap<String,Integer> counts=new java.util.LinkedHashMap<>();
        java.util.HashMap<String,String> timestamps=new java.util.HashMap<>();
        for(String line:lines){
            if(!line.contains(prefix))continue;
            String e=line.substring(line.indexOf(prefix)+prefix.length());
            if(e.equals(ENGINE_RUN)){counts.clear();timestamps.clear();continue;}
            if(e.startsWith("Benchmark ")||e.startsWith("Native sample ")||e.startsWith("Session ")||e.startsWith("Camera order")||e.startsWith("API GET ")||e.startsWith("Playback ")&&e.contains(" media "))continue;
            timestamps.put(e,line.substring(0,line.indexOf(prefix)).trim());
            int count=counts.getOrDefault(e,0);counts.remove(e);counts.put(e,count+1);
        }
        ArrayList<String> keys=new ArrayList<>(counts.keySet());
        for(int i=Math.max(0,keys.size()-24);i<keys.size();i++){
            String key=keys.get(i);out.append(timestamps.get(key)).append(" ").append(key);if(counts.get(key)>1)out.append(" (x").append(counts.get(key)).append(')');out.append('\n');
        }
        return out.toString();
    }
    static synchronized boolean storageFailed() { return storageError; }
    static synchronized void clear() { lines.clear(); dirtyRecent = true; schedule(); }
    static synchronized void clearSessions() {
        history.clear(); startupHistory.clear(); dirtyHistory = dirtyStartup = true; schedule();
    }
    static String classify(String text) {
        String s = text == null ? "" : text.toLowerCase(Locale.ROOT);
        if (s.contains("no such host") || s.contains("name resolution") || s.contains("err_name_not_resolved") || s.contains("dns lookup")) return "DNS resolution failure";
        if (s.contains("err_internet_disconnected") || s.contains("network is down")) return "internet unavailable";
        if (s.contains("websocket") && (s.contains("closed") || s.contains("closing"))) return "WebSocket closed";
        if (s.contains("sourcebuffer") || s.contains("mediasource")) return "MSE buffer error";
        if (s.contains("timeout") || s.contains("deadline") || s.contains("timed out")) return "timeout";
        if (s.contains("permission denied") || s.contains("eacces")) return "permission denied";
        if (s.contains("no route") || s.contains("unreachable") || s.contains("refused")) return "network connection failure";
        if (s.contains("codec") || s.contains("unsupported media") || s.contains("decode")) return "codec or media error";
        if (s.contains("yaml") || s.contains("mapping") || s.contains("unmarshal")) return "configuration format error";
        if (s.contains("auth") || s.contains("token") || s.contains("login") || s.contains("unauthorized")) return "authentication error";
        if (s.contains("certificate") || s.contains("tls")) return "TLS error";
        if (s.contains("stream not found")) return "stream not found";
        if (s.contains("cs2")) return "CS2 transport error";
        if (s.contains("tutk")) return "TUTK transport error";
        return "unclassified (details withheld)";
    }
    // Browser exception names and a fixed bundled asset/line only. Never retain
    // the original message, arbitrary source URL, stack, or connection details.
    static String webViewError(String message,String asset,int line) {
        String m=message==null?"":message.toLowerCase(Locale.ROOT);
        String kind;
        if(m.contains("play() request was interrupted")||m.contains("play() was interrupted"))kind="play interrupted";
        else if(m.contains("aborterror")||m.contains("err_aborted"))kind="aborted";
        else if(m.contains("invalidstateerror")||m.contains("invalid state"))kind="invalid state";
        else if(m.contains("quotaexceedederror"))kind="quota exceeded";
        else if(m.contains("notallowederror"))kind="not allowed";
        else if(m.contains("notsupportederror"))kind="not supported";
        else if(m.contains("typeerror"))kind="type error";
        else if(m.contains("referenceerror"))kind="reference error";
        else if(m.contains("syntaxerror"))kind="syntax error";
        else if(m.contains("rangeerror"))kind="range error";
        else if(m.contains("uncaught (in promise)"))kind="promise rejection";
        else kind=classify(message);
        String file=asset!=null&&asset.matches("homecam\\.(html|js)|video-rtc\\.js|session-policy\\.js")?asset:"unknown";
        return kind+" @ "+file+":"+(line>=1&&line<=999999?line:0);
    }
    static void engine(String line) {
        if (line.startsWith("homecam_session_detail ")) {
            if (line.matches("homecam_session_detail C(?:0|[1-9][0-9]{0,3}) A[0-9]{1,10} age [0-9]{1,5} min (attempt|accepted|rejected|unreachable|failed) (none|key-material|transport|auth-write|auth-read|auth-unknown|auth-rejected|media-start|media-probe|other) (none|timeout|eof|network|other) [0-9]{1,8} ms"))
                session("Session " + line.substring("homecam_session_detail ".length()), verbose || line.contains(" rejected ") || line.contains(" unreachable "));
            return;
        }
        if (line.startsWith("homecam_session ")) {
            if (line.matches("homecam_session (0-1h|1-6h|6-12h|12-24h|1-2d|2-7d|unknown) (attempt|accepted|rejected|unreachable|failed)"))
                session("Session age " + line.substring("homecam_session ".length()), verbose || line.endsWith(" rejected") || line.endsWith(" unreachable"));
            return;
        }
        if (line.startsWith("homecam_miss_")) {
            if (line.matches("homecam_miss_stop [0-9]{1,10} media (ok|error) [0-9]{1,8} close (ok|error) [0-9]{1,8} ms")) {
                if (verbose || line.contains(" error ")) add("Engine " + line.substring("homecam_miss_".length()));
                return;
            }
            if (verbose && (line.matches("homecam_miss_exit [0-9]{1,10} [0-9]{1,12} ms") ||
                line.matches("homecam_miss_timing [0-9]{1,10} connect [0-9]{1,8} media [0-9]{1,8} probe [0-9]{1,8} ms") ||
                line.matches("homecam_miss_first [0-9]{1,10} (packet|video|keyframe) [0-9]{1,8} ms") ||
                line.matches("homecam_miss_replay [0-9]{1,10} (hit|miss) [0-9]{1,3} packets")))
                add("Engine " + line.substring("homecam_miss_".length()));
            return;
        }
        String s = line.toLowerCase(Locale.ROOT);
        if (s.contains("homecam_cloud_guard_locked")) { session("Account protection: cloud requests paused", true); return; }
        if (s.contains("homecam_cloud_guard_cooldown")) { session("Account protection: cloud cooldown active", true); return; }
        if (s.contains("homecam_offline_blocked")) { add("Offline policy: blocked connection (credentials unavailable or non-local source)"); return; }
        if (s.contains("homecam_offline_cache_hit")) { if (verbose) add("Offline policy: cached credentials used; no cloud request"); return; }
        if (s.contains("homecam_cloud_begin")) { session("Xiaomi cloud: session credential request started", verbose); return; }
        if (s.contains("homecam_cloud_ok")) { session("Xiaomi cloud: session credentials received", verbose); return; }
        if (s.contains("homecam_cloud_failed")) { session("Xiaomi cloud: session credential request failed", verbose); return; }
        if (s.contains("homecam_camera_begin")) { if (verbose) add("Camera: direct protocol connection started"); return; }
        if (s.contains("homecam_camera_ok")) { if (verbose) add("Camera: protocol connection established"); return; }
        if (s.contains("homecam_camera_failed")) { if (verbose) add("Camera: protocol connection failed"); return; }
        if (s.contains("error") || s.contains("warn") || s.contains("panic") || s.contains("fatal") || s.contains("failed")) {
            String module = s.contains("xiaomi") ? "Xiaomi" : s.contains("webrtc") ? "WebRTC" : s.contains("streams") ? "Streams" : "Engine";
            add(module + ": " + classify(line));
        } else if (s.contains("[api] listen")) add("Engine HTTP listener started");
        else if (s.contains("[webrtc] listen")) add("Engine WebRTC listener started");
    }
    // Never accept names, identifiers, URLs, SDP, raw codec strings or exception text.
    private static final String PLAYBACK = "Playback C(?:0|[1-9][0-9]{0,3}) (home|full) ";
    private static final String PROFILE = "(3|auto|hd|sd|unknown)";
    private static final String MODE = "(mse|webrtc|unknown)";
    private static final String NUMBER = "[0-9]{1,8}";
    private static final String DIM = "[0-9]{1,5}x[0-9]{1,5}";
    private static final String VIDEO = "(h264|h265|vp8|vp9|av1|unknown)";
    private static final String AUDIO = "(aac|flac|opus|pcma|pcmu|none|unknown)";
    static boolean isVerbose() { return verbose; }
    static void frontend(String event) {
        if(event.matches("MSE failure (overflow|append|buffer|init)")){add(event);return;}
        if(event.startsWith("Media element error")) {
            if(event.matches("Media element error (active|disposed) (aborted|network|decode|unsupported|unknown)") &&
                (verbose || event.startsWith("Media element error active "))) add(event);
            return;
        }
        if(event.startsWith("Camera order")) {
            if(event.matches("Camera order(?: C(?:0|[1-9][0-9]{0,3})){0,16}")) session(event,false);
            return;
        }
        if(event.matches("Native cold handoff (unavailable|idle "+NUMBER+" ms)")){add(event);return;}
        if(event.startsWith("Benchmark ")) {
            if(event.matches("Benchmark (begin|complete|cancelled|unavailable)") ||
                event.matches("Benchmark cancel reason (user|navigation|hidden|background|native|deadline|unknown)") ||
                event.matches("Benchmark C(?:0|[1-9][0-9]{0,3}) handoff (sd-to-3|3-to-sd) ((pass|failed) firstMs (-1|[0-9]{1,8})|skipped)") ||
                event.matches("Benchmark C(?:0|[1-9][0-9]{0,3}) (preflight|sd|high|overlap|native|handoff) cleanup "+PROFILE+" (idle|busy|retained|unknown) "+NUMBER+" ms") ||
                event.matches("Benchmark C(?:0|[1-9][0-9]{0,3}) (idle|sd|high|overlap) memory hostPssKiB (-1|[0-9]{1,8}) goHeapKiB (-1|[0-9]{1,8})( enginePssKiB (-1|[0-9]{1,8}) engineRssKiB (-1|[0-9]{1,8}))?") ||
                event.matches("Benchmark C(?:0|[1-9][0-9]{0,3}) (sd|high|overlap|native) skipped") ||
                event.matches("Benchmark C(?:0|[1-9][0-9]{0,3}) native result (pass|failed|resolution|error|timeout|unavailable)") ||
                event.matches("Benchmark C(?:0|[1-9][0-9]{0,3}) high buffer samples (?:[0-9]|1[0-9]|2[0-4]) medianMs (-1|[0-9]{1,8}) maxMs (-1|[0-9]{1,8}) pendingPeakBytes (-1|[0-9]{1,8})") ||
                event.matches("Benchmark C(?:0|[1-9][0-9]{0,3}) high energy hostCpuMs (-1|[0-9]{1,8}) thermal (-1|[0-6]) to (-1|[0-6])") ||
                event.matches("Benchmark C(?:0|[1-9][0-9]{0,3}) (sd|high|overlap) (sd|high) "+PROFILE+" "+MODE+" (pass|failed|resolution) "+DIM+" firstMs (-1|[0-9]{1,8}) sampleMs "+NUMBER+" frames "+NUMBER+" fps "+NUMBER+" dropped (-1|[0-9]{1,8})")) session(event,false);
            return;
        }
        if (event.startsWith("Session renewal ")) {
            if (event.matches("Session renewal C(?:0|[1-9][0-9]{0,3}) (manual|automatic|setup) (requested|success|failed)")) session(event, true);
            return;
        }
        if (event.startsWith("Playback ")) {
            if (verbose && (event.matches(PLAYBACK + "start " + PROFILE + " " + MODE) ||
                event.matches(PLAYBACK + "first " + PROFILE + " " + MODE + " " + DIM + " " + NUMBER + " ms") ||
                event.matches(PLAYBACK + "sample " + PROFILE + " " + MODE + " " + DIM + " video " + VIDEO + " audio " + AUDIO + " fps " + NUMBER + " frames " + NUMBER + " dropped " + NUMBER + " buffered " + NUMBER + " ms") ||
                event.matches(PLAYBACK + "switch " + PROFILE + " to " + PROFILE + " (fullscreen|home|probe|best|fallback)") ||
                event.matches(PLAYBACK + "handoff reuse " + PROFILE + " " + MODE) ||
                event.matches(PLAYBACK + "handoff runtime (start|pass|fallback|blocked|cancelled)") ||
                event.matches(PLAYBACK + "handoff refused (limit|ineligible|profile|disabled|busy|cooldown|stale)") ||
                event.matches(PLAYBACK + "retention (peer (held|expired|reuse|stale)|selected (held|expired|reuse|stale|original))") ||
                event.matches(PLAYBACK + "warm held") ||
                event.matches(PLAYBACK + "local recovery (admitted|refused|unavailable)") ||
                event.matches(PLAYBACK + "failure (socket|negotiation|media|watchdog|startup-timeout|stall-timeout|unknown) " + PROFILE + " " + MODE) ||
                event.matches(PLAYBACK + "media (playing|waiting|stalled|resize)") ||
                event.matches(PLAYBACK + "buffer (relaxed|normal)") ||
                event.matches(PLAYBACK + "audio (requested|muted|rtc-start|rtc-track|rtc-failed|mse-track|unavailable|embedded-rtc)") ||
                event.matches(PLAYBACK + "motor (left|right|up|down) (requested|sent|failed)") ||
                event.matches(PLAYBACK + "motor capability (ready|inactive|unsupported|missing|unavailable)") ||
                event.matches(PLAYBACK + "stop (switch|failure|pause|refresh|dispose|other|hidden)"))) add(event);
            return;
        }
        if (event.matches("Upstream (cs2\\+tcp|cs2\\+udp|tutk\\+udp|other) (private|public|loopback|link-local|unknown) bytes [0-9]{1,16}") || event.equals("Upstream not connected") || event.equals("Upstream sample unavailable") || event.matches("Player (playing|waiting|stalled|pause|ended)")) { if (verbose) add(event); return; }
        if (event.matches("API (GET|PUT|POST|DELETE) (xiaomi|streams|preload|homecam/prepare|homecam/cameras|homecam/warm|homecam/session-retry) [1-5][0-9]{2}") ||
            event.matches("(Saved accounts|Discovered cameras) [0-9]{1,5}") ||
            event.matches("Connect (HD|SD) (mse|webrtc|webrtc,mse)") ||
            event.matches("(Camera first frame|First frame) [0-9]{1,8} ms") ||
            event.matches("Quality (3|auto|hd|sd) [0-9]{1,5}x[0-9]{1,5}") ||
            event.matches("Video error [0-4]") ||
            event.matches("Stream error (timeout|codec mismatch|authentication|network|stream not found|dns|cloud|camera handshake|no video|no audio|offline credentials|other)") ||
            event.equals("Camera registered") || event.equals("MSE negotiated") || event.equals("WebRTC negotiated") ||
            event.equals("Frame timeout; reconnecting")) add(event);
    }
}
