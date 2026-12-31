package com.fongmi.android.tv.player.vod;

import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** Per-attempt timing on the coordinator lock. Only aggregate numbers leave the player. */
public final class PlaybackMetrics {
    private static volatile Totals current = new Totals();

    private static final class Timing {
        long count, total;
        void add(long ms) { total += Math.max(0, ms); count++; }
        String average() { return count == 0 ? "—" : total / count + " ms (" + count + ")"; }
    }

    private static final class Outcomes {
        long success, failure;
        @Override public String toString() {
            long count = success + failure;
            return count == 0 ? "—" : String.format(Locale.ROOT, "%d/%d (%.1f%%)", success, count, success * 100.0 / count);
        }
    }

    private static final class Totals {
        final Timing gateway = new Timing(), parse = new Timing(), prepare = new Timing(), startup = new Timing();
        final Timing http = new Timing(), frame = new Timing();
        final Outcomes vod = new Outcomes(), switches = new Outcomes();

        synchronized String report() {
            if (vod.success + vod.failure + startup.count + http.count + frame.count == 0) return "";
            return "点播起播成功 " + vod + "  换源成功 " + switches
                    + "\n平均耗时（样本数）  接口 " + gateway.average() + "  解析 " + parse.average()
                    + "  准备 " + prepare.average() + "  请求到就绪 " + startup.average()
                    + "\nExo 准备到首帧 " + frame.average() + "  OkHttp 请求到响应头 " + http.average();
        }
    }

    public static String report() { return current.report(); }
    public static void clear() { current = new Totals(); }

    public static void httpResponse(long nanos) {
        Totals totals = current;
        synchronized (totals) { totals.http.add(TimeUnit.NANOSECONDS.toMillis(nanos)); }
    }

    public static void firstFrame(long nanos) {
        Totals totals = current;
        synchronized (totals) { totals.frame.add(TimeUnit.NANOSECONDS.toMillis(nanos)); }
    }

    private final LongSupplier clock;
    private Totals totals;
    private long start, parsing, resolved, previous, frames;
    private boolean switching, ready;

    PlaybackMetrics() { this(() -> TimeUnit.NANOSECONDS.toMillis(System.nanoTime())); }
    PlaybackMetrics(LongSupplier clock) { this.clock = clock; }

    void begin(boolean handoff) {
        totals = current;
        switching = handoff;
        ready = false;
        parsing = resolved = previous = frames = -1;
        start = clock.getAsLong();
    }

    void parsing() { if (totals != null && parsing < 0) parsing = clock.getAsLong(); }
    void resolved() { if (totals != null) resolved = clock.getAsLong(); }

    void phase(VodPlaybackPhase phase) {
        if (totals == null) return;
        if (phase != VodPlaybackPhase.READY) resetSample();
        switch (phase) {
            case READY:
                if (ready || resolved < 0) return;
                ready = true;
                long now = clock.getAsLong();
                synchronized (totals) {
                    totals.gateway.add((parsing < 0 ? resolved : parsing) - start);
                    if (parsing >= 0) totals.parse.add(resolved - parsing);
                    totals.prepare.add(now - resolved);
                    totals.startup.add(now - start);
                }
                break;
            case ERROR: finish(false); break;
            case SUSPENDED: case RELEASED: case STOPPED: case IDLE: case ENDED:
                totals = null;
                break;
            default: break;
        }
    }

    void resetSample() { previous = frames = -1; }

    void sample(VodPlaybackCheckpoint sample) {
        if (totals == null || !ready) return;
        long position = sample.getPosition(), rendered = sample.getRenderedFrames();
        if (previous >= 0 && position > previous && (rendered < 0 || rendered > frames)) finish(true);
        previous = position;
        frames = rendered;
    }

    private void finish(boolean success) {
        synchronized (totals) {
            if (success) totals.vod.success++;
            else totals.vod.failure++;
            if (switching) {
                if (success) totals.switches.success++;
                else totals.switches.failure++;
            }
        }
        totals = null;
    }
}
