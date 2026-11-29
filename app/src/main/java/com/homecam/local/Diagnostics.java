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
    private static File recentFile, historyFile;
    private static String version = "unknown";
    private static boolean scheduled, dirtyRecent, dirtyHistory, storageError;
    private static final ScheduledExecutorService writer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "diagnostic-store"); t.setDaemon(true); return t;
    });
    static synchronized void initialize(File directory, String appVersion) {
        if (recentFile != null) return;
        version = appVersion.matches("[0-9A-Za-z.-]{1,48}") ? appVersion : "unknown";
        recentFile = new File(directory, "diagnostics-recent.v1");
        historyFile = new File(directory, "diagnostics-sessions.v1");
        try { lines.addAll(DiagnosticStore.read(recentFile, LIMIT)); } catch (Exception e) { storageError = true; }
        try { history.addAll(DiagnosticStore.read(historyFile, SESSION_LIMIT)); } catch (Exception e) { storageError = true; }
        while (lines.size() > LIMIT) lines.removeFirst();
        while (history.size() > SESSION_LIMIT) history.removeFirst();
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
        ArrayList<String> recent, sessions;
        File rf, hf;
        synchronized (Diagnostics.class) {
            rf = recentFile; hf = historyFile;
            recent = dirtyRecent ? new ArrayList<>(lines) : null;
            sessions = dirtyHistory ? new ArrayList<>(history) : null;
            dirtyRecent = dirtyHistory = false;
        }
        boolean failed = false;
        try { if (recent != null) DiagnosticStore.write(rf, recent); } catch (Exception e) { failed = true; }
        try { if (sessions != null) DiagnosticStore.write(hf, sessions); } catch (Exception e) { failed = true; }
        synchronized (Diagnostics.class) {
            if (failed) storageError = true;
            scheduled = false;
            if (dirtyRecent || dirtyHistory) schedule();
        }
    }
    static synchronized String snapshot() { return String.join("\n", lines); }
    static synchronized String sessionSnapshot() { return String.join("\n", history); }
    static synchronized boolean storageFailed() { return storageError; }
    static synchronized void clear() { lines.clear(); dirtyRecent = true; schedule(); }
    static synchronized void clearSessions() { history.clear(); dirtyHistory = true; schedule(); }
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
    static void engine(String line) {
        if (line.startsWith("homecam_rdt_file ")) {
            if (line.matches("homecam_rdt_file prefix [0-9]{1,3} boxes [0-9]{1,8} parsed [0-9]{1,8} size [0-9]{1,8} last (none|ftyp|moov|mdat|moof|free|skip|wide|sidx|styp|mfra|uuid|pdin|other) moov (true|false) mdat (true|false) eof (true|false)"))
                add("RDT file " + line.substring("homecam_rdt_file ".length()));
            return;
        }
        if (line.startsWith("homecam_rdt_wire ")) {
            if (line.matches("homecam_rdt_wire frames [0-9]{1,9} rdt [0-9]{1,9} wirebytes [0-9]{1,12} messages [0-9]{1,9} variants [0-9]{1,9} skipped [0-9]{1,9} expected [0-9]{1,10} received [0-9]{1,10} file-expected [0-9]{1,10} file-received [0-9]{1,10}"))
                add("RDT wire " + line.substring("homecam_rdt_wire ".length()));
            return;
        }
        if (line.startsWith("homecam_rdt ")) {
            if (line.matches("homecam_rdt (auth-failed|index-failed|no-completed-clip|file-failed|save-failed|candidate-saved) clips [0-9]{1,6} index [0-9]{1,8} ms bytes [0-9]{1,8} file [0-9]{1,8} ms mode (none|declared-length|idle-unverified) reason (none|cancelled|timeout|closed|truncated|limit|framing|tcp-frame|cs2-frame|cs2-data|short-command|short-encrypted|short-index|short-file|index-excess|file-excess|index-format|mp4-format|mp4-header|mp4-prefix|mp4-envelope|mp4-size|mp4-truncated|mp4-ftyp|mp4-boxes|key-material|transport|auth-write|auth-read|auth-unknown|auth-rejected|storage|other)"))
                add("RDT " + line.substring("homecam_rdt ".length()));
            return;
        }
        if (line.startsWith("homecam_session_detail ")) {
            if (line.matches("homecam_session_detail C[0-8] A[0-9]{1,10} age [0-9]{1,5} min (attempt|accepted|rejected|unreachable|failed) (none|key-material|transport|auth-write|auth-read|auth-unknown|auth-rejected|media-start|media-probe|other) (none|timeout|eof|network|other) [0-9]{1,8} ms"))
                session("Session " + line.substring("homecam_session_detail ".length()), verbose || line.contains(" rejected ") || line.contains(" unreachable "));
            return;
        }
        if (line.startsWith("homecam_session ")) {
            if (line.matches("homecam_session (0-1h|1-6h|6-12h|12-24h|1-2d|2-7d|unknown) (attempt|accepted|rejected|unreachable|failed)"))
                session("Session age " + line.substring("homecam_session ".length()), verbose || line.endsWith(" rejected") || line.endsWith(" unreachable"));
            return;
        }
        if (line.startsWith("homecam_miss_")) {
            if (verbose && (line.matches("homecam_miss_timing [0-9]{1,10} connect [0-9]{1,8} media [0-9]{1,8} probe [0-9]{1,8} ms") ||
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
    private static final String PLAYBACK = "Playback C[1-9][0-9]{0,3} (home|full) ";
    private static final String PROFILE = "(3|auto|hd|sd|unknown)";
    private static final String MODE = "(mse|webrtc|unknown)";
    private static final String NUMBER = "[0-9]{1,8}";
    private static final String DIM = "[0-9]{1,5}x[0-9]{1,5}";
    private static final String VIDEO = "(h264|h265|vp8|vp9|av1|unknown)";
    private static final String AUDIO = "(aac|flac|opus|pcma|pcmu|none|unknown)";
    static boolean isVerbose() { return verbose; }
    static void frontend(String event) {
        if (event.startsWith("Session renewal ")) {
            if (event.matches("Session renewal C[1-9][0-9]{0,3} (manual|automatic|setup) (requested|success|failed)")) session(event, true);
            return;
        }
        if (event.startsWith("Playback ")) {
            if (verbose && (event.matches(PLAYBACK + "start " + PROFILE + " " + MODE) ||
                event.matches(PLAYBACK + "first " + PROFILE + " " + MODE + " " + DIM + " " + NUMBER + " ms") ||
                event.matches(PLAYBACK + "sample " + PROFILE + " " + MODE + " " + DIM + " video " + VIDEO + " audio " + AUDIO + " fps " + NUMBER + " frames " + NUMBER + " dropped " + NUMBER + " buffered " + NUMBER + " ms") ||
                event.matches(PLAYBACK + "switch " + PROFILE + " to " + PROFILE + " (fullscreen|home|probe|best|fallback)") ||
                event.matches(PLAYBACK + "failure (socket|negotiation|media|watchdog|unknown) " + PROFILE + " " + MODE) ||
                event.matches(PLAYBACK + "media (playing|waiting|stalled|resize)") ||
                event.matches(PLAYBACK + "buffer relaxed") ||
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
