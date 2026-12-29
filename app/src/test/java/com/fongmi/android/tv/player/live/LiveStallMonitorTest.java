package com.fongmi.android.tv.player.live;

import com.fongmi.android.tv.player.engine.EnginePhase;
import com.fongmi.android.tv.player.engine.EngineSnapshot;
import com.fongmi.android.tv.player.session.PlaybackPhase;
import com.fongmi.android.tv.utils.TaskScheduler;
import org.junit.Test;
import static org.junit.Assert.*;

public class LiveStallMonitorTest implements TaskScheduler {
    private Runnable task;
    private long delay, position;
    private int timeouts;
    private final LiveStallMonitor monitor = new LiveStallMonitor(this, () ->
            new EngineSnapshot(1, EnginePhase.READY, position, -1, 0, true, 1, 640, 480), () -> timeouts++);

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

    @Test public void stationaryClockOnlyCountsAfterProgress() {
        monitor.update(PlaybackPhase.READY);
        for (int i = 0; i < 15; i++) task.run();
        assertEquals(0, timeouts);
        position = 2000;
        task.run();
        for (int i = 0; i < 6; i++) task.run();
        assertEquals(1, timeouts);
    }
}
