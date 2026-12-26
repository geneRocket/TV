package com.fongmi.android.tv.player;

import com.fongmi.android.tv.utils.TaskScheduler;
import org.junit.Test;
import java.util.LinkedHashMap;
import java.util.Map;
import static org.junit.Assert.*;

public class RecoveryWindowTest {
    @Test public void repeatedReadySnapshotsDoNotExtendStabilityWindow() {
        Scheduler scheduler = new Scheduler();
        RecoveryWindow window = new RecoveryWindow(scheduler, () -> {});
        window.begin();
        window.ready();
        int scheduled = scheduler.posts;
        window.ready();
        window.ready();
        assertEquals(scheduled, scheduler.posts);
        scheduler.run(5_000);
        assertFalse(window.isActive());
    }

    @Test public void readyPlaybackNoLongerInterceptsBackDuringStabilityWindow() {
        Scheduler scheduler = new Scheduler();
        RecoveryWindow window = new RecoveryWindow(scheduler, () -> {});
        window.begin();
        assertTrue(window.isRecovering());

        window.ready();

        assertTrue(window.isActive());
        assertFalse(window.isRecovering());
        window.unstable();
        assertFalse(window.isRecovering());
        window.begin();
        assertTrue(window.isRecovering());
        assertTrue(scheduler.tasks.isEmpty());
        window.cancel();
        assertFalse(window.isRecovering());
        assertFalse(window.begin());
    }

    @Test public void stabilityWindowFinishesRecoveryWithoutDeadline() {
        Scheduler scheduler = new Scheduler();
        int[] expired = {0};
        RecoveryWindow window = new RecoveryWindow(scheduler, () -> expired[0]++);
        window.begin();
        window.ready();

        scheduler.run(5_000);

        assertEquals(0, expired[0]);
        assertFalse(window.isActive());
        assertTrue(scheduler.tasks.isEmpty());
        assertTrue(window.begin());
    }

    private static class Scheduler implements TaskScheduler {
        int posts;
        Map<Runnable, Long> tasks = new LinkedHashMap<>();
        public void post(Runnable task, long delay) { posts++; tasks.put(task, delay); }
        public void remove(Runnable task) { tasks.remove(task); }
        void run(long delay) {
            for (Runnable task : tasks.keySet().toArray(new Runnable[0])) {
                if (Long.valueOf(delay).equals(tasks.get(task))) { tasks.remove(task); task.run(); }
            }
        }
    }
    @Test public void beginDoesNotScheduleDeadlineAndResetAllowsRestartAfterCancel() {
        Scheduler scheduler = new Scheduler();
        int[] expired = {0};
        RecoveryWindow window = new RecoveryWindow(scheduler, () -> expired[0]++);
        assertTrue(window.begin());
        assertTrue(scheduler.tasks.isEmpty());
        assertTrue(window.begin());
        assertTrue(scheduler.tasks.isEmpty());
        window.cancel();
        assertEquals(0, expired[0]);
        assertFalse(window.begin());
        window.reset();
        assertTrue(window.begin());
    }
    @Test public void cancelClearsStabilityTimerAndRejectsRetry() {
        Scheduler scheduler = new Scheduler();
        int[] expired = {0};
        RecoveryWindow window = new RecoveryWindow(scheduler, () -> expired[0]++);
        window.begin();
        window.ready();
        Runnable stale = scheduler.tasks.keySet().iterator().next();
        window.cancel();
        stale.run();
        assertEquals(0, expired[0]);
        assertFalse(window.begin());
        assertTrue(scheduler.tasks.isEmpty());
    }
    @Test public void briefReadyDoesNotResetBudget() {
        Scheduler scheduler = new Scheduler();
        RecoveryWindow window = new RecoveryWindow(scheduler, () -> {});
        window.begin();
        window.ready();
        window.unstable();
        scheduler.run(5_000);
        assertTrue(window.isActive());
        window.ready();
        scheduler.run(5_000);
        assertFalse(window.isActive());
        assertTrue(scheduler.tasks.isEmpty());
    }
}
