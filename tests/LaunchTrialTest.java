package com.homecam.local;

public final class LaunchTrialTest {
    private static LaunchTrial trial(int total) {
        LaunchTrial t = new LaunchTrial(100, true, LaunchTrial.Link.NONE);
        t.drawn(121);
        t.engineReady(205);
        t.dashboard(400, total);
        return t;
    }

    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    public static void main(String[] args) {
        LaunchTrial a = trial(2);
        a.frame(600, 1, 2);
        a.frame(610, 1, 2);
        a.frame(620, 2, 3);
        a.frame(590, 2, 2);
        check(a.waiting() && a.firstMs() == 500 && a.allMs() == -1);
        a.frame(900, 2, 2);
        a.interrupt();
        a.timeout(50_000);
        check(a.status()==LaunchTrial.State.COMPLETE && a.allMs()==800);
        check(a.report().contains("No default network") && !a.report().contains("offline"));
        check(a.report().contains("21 ms") && a.report().contains("105 ms"));
        LaunchTrial b = trial(2);
        b.frame(555, 2, 2);
        check(b.waiting());
        b.frame(560, 1, 2);
        b.interrupt();
        b.frame(598, 2, 2);
        check(b.status()==LaunchTrial.State.INTERRUPTED && b.firstMs()==460 && b.allMs()<0);
        LaunchTrial c = trial(2);
        c.timeout(30_399); check(c.waiting());
        c.frame(30_400, 1, 2);
        check(c.status()==LaunchTrial.State.TIMEOUT && c.firstMs()<0);
        LaunchTrial d=trial(1);
        d.frame(405,1,1);
        check(d.firstMs()==305 && d.allMs()==305 && d.headline().contains("One"));
        check(trial(0).status()==LaunchTrial.State.EMPTY);
        LaunchTrial invalid=trial(17);
        invalid.frame(500,1,17);
        check(invalid.expected()==-1 && invalid.firstMs()==-1);
        invalid.failEngine();
        check(invalid.status()==LaunchTrial.State.ENGINE_ERROR);
        LaunchTrial e = trial(2);
        e.timeout(30_400);
        check(e.status()==LaunchTrial.State.TIMEOUT && e.allMs()==-1);
        System.out.println("PASS: launch boundaries, counts, cold observation, interruption and timeouts");
    }
}
