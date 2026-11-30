package com.homecam.local;

import java.util.Locale;

/** Fixed operational error categories only. No event collection or storage. */
final class Diagnostics {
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
    private Diagnostics() {}
}
