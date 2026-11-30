package com.homecam.local;
public final class DiagnosticsTest {
    public static void main(String[] args) {
        if (!Diagnostics.classify("timeout secret-token").equals("timeout")) throw new AssertionError("timeout category");
        if (!Diagnostics.classify("privateSecret123").equals("unclassified (details withheld)")) throw new AssertionError("raw error exposed");
        if (!Diagnostics.classify("unauthorized").equals("authentication error")) throw new AssertionError("auth category");
        System.out.println("Fixed operational error categories passed");
    }
}
