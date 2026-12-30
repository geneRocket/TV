package com.fongmi.android.tv.player.live;

import com.fongmi.android.tv.player.engine.EnginePhase;
import com.fongmi.android.tv.player.engine.EngineSnapshot;
import com.fongmi.android.tv.player.session.PlaybackPhase;
import com.fongmi.android.tv.utils.TaskScheduler;
import org.junit.Test;
import static org.junit.Assert.*;

public class LiveStallMonitorTest implements TaskScheduler {
    private Runnable task;
    private long delay, position, buffered;
    private int width = 640;
    private long frames = -1;
    private boolean playing = true;
    private int timeouts;
    private final LiveStallMonitor monitor = new LiveStallMonitor(this, () ->
            new EngineSnapshot(1, EnginePhase.READY, position, -1, buffered, playing, 1, width, 480, frames), () -> timeouts++);

    @Override public void post(Runnable value, long millis) { task = value; delay = millis; }
    @Override public void remove(Runnable value) { if (task == value) task = null; }

    @Test public void startupPauseAndStaleTimersCannotTriggerRecovery() {
        monitor.update(PlaybackPhase.BUFFERING);
        assertNull(task);
        monitor.update(PlaybackPhase.READY);
        monitor.update(PlaybackPhase.BUFFERING);
        assertEquals(8000, delay);
        Runnable old = task;
        monitor.update(PlaybackPhase.PAUSED);
        old.run();
        assertEquals(0, timeouts);
        monitor.update(PlaybackPhase.READY);
        monitor.update(PlaybackPhase.BUFFERING);
        task.run();
        assertEquals(1, timeouts);
    }

    @Test public void readyWithoutAnyProgressRecovers() {
        monitor.update(PlaybackPhase.READY);
        for (int i = 0; i < 11; i++) task.run();
        assertEquals(1, timeouts);
        assertNull(task);
    }

    @Test public void unexpectedlyStoppedPlayerRecoversEvenIfBufferMoves() {
        playing = false;
        monitor.update(PlaybackPhase.READY);
        for (int i = 0; i < 7; i++) {
            buffered += 2000;
            task.run();
        }
        assertEquals(1, timeouts);
    }

    @Test public void frozenNonzeroClockDoesNotRequirePriorProgress() {
        position = 12000;
        monitor.update(PlaybackPhase.READY);
        for (int i = 0; i < 7; i++) task.run();
        assertEquals(1, timeouts);
    }

    @Test public void presentedFramesKeepClocklessStreamAliveUntilRenderingStops() {
        monitor.update(PlaybackPhase.READY);
        for (int i = 0; i < 25; i++) {
            frames += 50;
            task.run();
        }
        assertTrue(monitor.advancing());
        assertEquals(0, timeouts);
        for (int i = 0; i < 10; i++) {
            buffered += 2000;
            task.run();
        }
        assertEquals(1, timeouts);
    }

    @Test public void movingBufferCannotHideFrozenPlayback() {
        monitor.update(PlaybackPhase.READY);
        for (int i = 0; i < 11; i++) {
            buffered += 2000;
            task.run();
        }
        assertFalse(monitor.advancing());
        assertEquals(1, timeouts);
    }

    @Test public void audioClockCannotMaskFrozenVideo() {
        frames = 40;
        monitor.update(PlaybackPhase.READY);
        for (int i = 0; i < 7; i++) {
            position += 2000;
            task.run();
        }
        assertEquals(1, timeouts);
    }

    @Test public void audioOnlyAndUnavailableCountersUseClock() {
        monitor.update(PlaybackPhase.READY);
        for (int i = 0; i < 20; i++) {
            if (i == 10) { width = 0; frames = 0; }
            position += 2000;
            task.run();
        }
        assertEquals(0, timeouts);
    }

    @Test public void playingClockThenFrozenRecovers() {
        monitor.update(PlaybackPhase.READY);
        task.run();
        position = 2000;
        task.run();
        assertTrue(monitor.advancing());
        for (int i = 0; i < 6; i++) task.run();
        assertEquals(1, timeouts);
    }
}
