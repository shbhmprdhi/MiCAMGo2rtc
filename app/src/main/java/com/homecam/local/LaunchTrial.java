package com.homecam.local;

/** One passive, main-thread observation. Never initiates network or camera work. */
final class LaunchTrial {
    enum Link { NONE, UNVALIDATED, CELLULAR, WIFI, OTHER, UNKNOWN }
    enum State { WAITING, COMPLETE, EMPTY, INTERRUPTED, TIMEOUT, ENGINE_ERROR }
    static final long WINDOW_MS = 30_000;
    final boolean firstActivity;
    final Link link;
    private final long origin;
    private State status = State.WAITING;
    private long draw = -1, ready = -1, home = -1, first = -1, all = -1;
    private int expected = -1;

    LaunchTrial(long startedAt, boolean firstActivity, Link link) {
        this.origin = startedAt;
        this.firstActivity = firstActivity;
        this.link = link;
    }

    State status() { return status; }
    long firstMs() { return first; }
    long allMs() { return all; }
    int expected() { return expected; }
    boolean waiting() { return status == State.WAITING; }

    void drawn(long now) {
        if (waiting() && draw < 0 && now >= origin) draw = now - origin;
    }

    void engineReady(long now) {
        if (waiting() && ready < 0 && now >= origin) ready = now - origin;
    }

    void dashboard(long now, int cameras) {
        if (!waiting() || home >= 0 || now < origin || cameras < 0 || cameras > 16) return;
        if (ready >= 0 && now - origin < ready) return;
        home = now - origin;
        expected = cameras;
        if (cameras == 0) status = State.EMPTY;
    }

    void frame(long now, int count, int total) {
        if (!waiting() || home < 0 || total != expected || total < 1 ||
            (count != 1 && count != total) || now - origin < home) return;
        long elapsed = now - origin;
        if (elapsed - home >= WINDOW_MS) {
            status = State.TIMEOUT;
            return;
        }
        if (count == 1 && first < 0) first = elapsed;
        if (count == total && first >= 0 && elapsed >= first) {
            all = elapsed;
            status = State.COMPLETE;
        }
    }

    void interrupt() { if (waiting()) status = State.INTERRUPTED; }
    void failEngine() { if (waiting()) status = State.ENGINE_ERROR; }
    void timeout(long now) {
        if (waiting() && home >= 0 && now - origin - home >= WINDOW_MS) status = State.TIMEOUT;
    }
    static String time(long ms) { return ms < 0 ? "—" : ms + " ms"; }

    String headline() {
        switch (status) {
            case COMPLETE: return expected == 1 ? "One preview opened" : "All " + expected + " previews opened";
            case EMPTY: return "No cameras at launch";
            case INTERRUPTED: return "Measurement interrupted";
            case TIMEOUT: return "Preview deadline reached";
            case ENGINE_ERROR: return "Engine unavailable";
            default: return "Waiting for previews";
        }
    }

    String networkLabel() {
        switch (link) {
            case NONE: return "No default network";
            case UNVALIDATED: return "Internet unconfirmed";
            case CELLULAR: return "Cellular internet";
            case WIFI: return "Wi-Fi internet";
            case OTHER: return "Other internet";
            default: return "Network unknown";
        }
    }

    String stages() {
        return "Activity in process   " + (firstActivity ? "first" : "repeat")
            + "\nAt launch   " + networkLabel()
            + "\nInitial cameras   " + (expected < 0 ? "—" : expected)
            + "\nFirst draw   " + time(draw)
            + "\nEngine available   " + time(ready)
            + "\nHome ready   " + time(home);
    }

    String report() {
        return "MiCam / Launch 1\n" + headline() + "\n" + stages()
            + "\nFirst preview   " + time(first)
            + "\nAll previews   " + time(all);
    }
}
