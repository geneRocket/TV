package com.fongmi.android.tv.player.live;

import com.fongmi.android.tv.bean.Channel;
import com.fongmi.android.tv.event.ErrorEvent;
import com.fongmi.android.tv.player.engine.EnginePhase;
import com.fongmi.android.tv.player.engine.EngineSnapshot;
import com.fongmi.android.tv.player.session.PlaybackPhase;
import com.fongmi.android.tv.utils.TaskScheduler;

import org.junit.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.*;

public class LiveContinuityTest implements TaskScheduler {
    private final Map<Runnable, Long> jobs = new LinkedHashMap<>();
    private final LiveRecovery recovery = new LiveRecovery();
    private final Channel channel = new Channel();
    private long now, position = 9000, frames = 10;
    private int failures;
    private final LiveStallMonitor monitor = new LiveStallMonitor(this,
            () -> new EngineSnapshot(1, EnginePhase.READY, position, -1, now + 20000, true, 1, 640, 480, frames),
            () -> {
                failures++;
                recovery.failed(ErrorEvent.timeout());
                recovery.advance(channel);
            });

    @Override public void post(Runnable job, long delay) { jobs.put(job, now + delay); }
    @Override public void remove(Runnable job) { jobs.remove(job); }

    private void advance(long ms) {
        long end = now + ms;
        while (!jobs.isEmpty()) {
            Map.Entry<Runnable, Long> entry = java.util.Collections.min(jobs.entrySet(), Map.Entry.comparingByValue());
            if (entry.getValue() > end) break;
            now = entry.getValue();
            Runnable task = entry.getKey();
            jobs.remove(task);
            task.run();
        }
        now = end;
    }

    @org.junit.Before public void start() {
        channel.setUrls(Arrays.asList("https://watch-a.invalid/one", "https://watch-a.invalid/one", "https://watch-b.invalid/two"));
        channel.setLine(0);
        monitor.update(PlaybackPhase.READY);
    }

    @Test public void alternatingStatesWithFrozenFramesAdvanceToDistinctLine() {
        for (int i = 0; i < 24 && failures == 0; i++) {
            position += 1000;
            monitor.update(i % 2 == 0 ? PlaybackPhase.READY : PlaybackPhase.BUFFERING);
            advance(1000);
        }
        assertEquals(1, failures);
        assertEquals(2, channel.getLine());
        assertFalse(recovery.advance(channel));
        advance(30000);
        assertEquals(1, failures);
    }

    @Test public void shortBufferBurstsWithRealProgressKeepTheLine() {
        for (int i = 0; i < 20; i++) {
            monitor.update(PlaybackPhase.BUFFERING);
            advance(1500);
            monitor.update(PlaybackPhase.READY);
            position += 2500;
            frames += 50;
            advance(2500);
        }
        assertEquals(0, failures);
        assertEquals(0, channel.getLine());
    }

    @Test public void rebufferDeadlineSurvivesDuplicateCallbacksAndIgnoresOldChannel() {
        monitor.update(PlaybackPhase.BUFFERING);
        Runnable[] old = jobs.keySet().toArray(new Runnable[0]);
        monitor.reset();
        monitor.update(PlaybackPhase.READY);
        for (Runnable job : old) job.run();
        monitor.update(PlaybackPhase.BUFFERING);
        advance(7999);
        monitor.update(PlaybackPhase.BUFFERING);
        assertEquals(0, failures);
        advance(1);
        assertEquals(1, failures);
        assertTrue(jobs.isEmpty());
    }

    @Test public void backgroundTimeDoesNotCountTowardFreeze() {
        advance(12000);
        monitor.suspend();
        advance(60000);
        monitor.update(PlaybackPhase.READY);
        advance(4000);
        assertEquals(0, failures);
        monitor.reset();
        assertTrue(jobs.isEmpty());
    }
}
