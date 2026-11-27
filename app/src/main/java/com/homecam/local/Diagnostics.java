package com.homecam.local;

import java.util.ArrayDeque;
import java.util.Locale;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

final class Diagnostics {
    private static final int LIMIT = 250;
    private static final ArrayDeque<String> lines = new ArrayDeque<>();
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT);
    // Only fixed text or allowlisted, non-secret values.
    static synchronized void add(String event) {
        if (lines.size() == LIMIT) lines.removeFirst();
        lines.addLast(LocalTime.now().format(CLOCK) + " " + event);
    }
    static synchronized String snapshot() { return String.join("\n", lines); }
    static synchronized void clear() { lines.clear(); }
    static String classify(String text) {
        String s = text == null ? "" : text.toLowerCase(Locale.ROOT);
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
        String s = line.toLowerCase(Locale.ROOT);
        if (s.contains("error") || s.contains("warn") || s.contains("panic") || s.contains("fatal") || s.contains("failed")) {
            String module = s.contains("xiaomi") ? "Xiaomi" : s.contains("webrtc") ? "WebRTC" : s.contains("streams") ? "Streams" : "Engine";
            add(module + ": " + classify(line));
        } else if (s.contains("[api] listen")) add("Engine HTTP listener started");
        else if (s.contains("[webrtc] listen")) add("Engine WebRTC listener started");
    }
    static void frontend(String event) {
        if (event.matches("API (GET|PUT|POST|DELETE) (xiaomi|streams|preload) [1-5][0-9]{2}") ||
            event.matches("(Saved accounts|Discovered cameras) [0-9]{1,5}") ||
            event.matches("Connect (HD|SD) (mse|webrtc|webrtc,mse)") ||
            event.matches("First frame [0-9]{1,8} ms") ||
            event.matches("Video error [0-4]") ||
            event.matches("Stream error (timeout|codec mismatch|authentication|network|stream not found|other)") ||
            event.equals("Camera registered") || event.equals("MSE negotiated") || event.equals("WebRTC negotiated") ||
            event.equals("Frame timeout; reconnecting")) add(event);
    }
}
