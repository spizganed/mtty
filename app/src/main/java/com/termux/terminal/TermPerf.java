package com.termux.terminal;

import android.util.Log;

/** MeowTTY: main-thread time of the terminal, logged once a second while it works. Debug builds only. */
public final class TermPerf {
    public static boolean enabled = false;
    private static long parseNs, renderNs, bytes, frames, windowStart;

    public static void parse(long ns, int n) { parseNs += ns; bytes += n; flush(); }
    public static void render(long ns) { renderNs += ns; frames++; flush(); }

    private static void flush() {
        long now = System.nanoTime();
        if (windowStart == 0) windowStart = now;
        if (now - windowStart < 1_000_000_000L) return;
        if (bytes > 0 || frames > 0) Log.d("TermPerf", "parse " + parseNs / 1_000_000 + " ms (" + bytes / 1024 + " KB), render " + renderNs / 1_000_000 + " ms (" + frames + " frames)");
        parseNs = renderNs = bytes = frames = 0;
        windowStart = now;
    }
}
