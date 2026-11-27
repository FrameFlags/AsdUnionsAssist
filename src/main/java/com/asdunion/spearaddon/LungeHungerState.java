package com.asdunion.spearaddon;

/** Short-lived flag used by the HungerManager mixin to ignore Lunge exhaustion. */
public final class LungeHungerState {
    private static volatile long suppressUntilNanos;

    private LungeHungerState() {}

    public static void arm(long milliseconds) {
        suppressUntilNanos = System.nanoTime() + milliseconds * 1_000_000L;
    }

    public static boolean isSuppressed() {
        return System.nanoTime() < suppressUntilNanos;
    }

    public static void clear() {
        suppressUntilNanos = 0;
    }
}
