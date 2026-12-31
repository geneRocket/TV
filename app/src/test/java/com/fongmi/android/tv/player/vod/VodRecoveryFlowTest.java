package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.event.ErrorEvent;
import com.fongmi.android.tv.player.RecoveryWindow;
import com.fongmi.android.tv.utils.TaskScheduler;

import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

public class VodRecoveryFlowTest {
    @Test public void userControlAfterReadyKeepsPlaybackAndStartsFreshBudget() {
        Fixture f = new Fixture();
        f.recovery.recover(ErrorEvent.url(1));
        f.recovery.onPhase(VodPlaybackPhase.READY);
        assertFalse(f.recovery.isRecovering());
        f.calls.clear();

        f.recovery.takeControl();

        assertTrue(f.calls.isEmpty());
        assertEquals(VodPlaybackPhase.IDLE, f.coordinator.state().getPhase());
        assertEquals(RecoveryWindow.Phase.IDLE, f.recovery.phase());
        assertTrue(f.tasks.isEmpty());
        f.recovery.recover(ErrorEvent.url(1));
        assertTrue(f.recovery.isRecovering());
    }

    @Test public void qualityRecoveryPrecedesParserAndSiteFallback() {
        Fixture f = new Fixture();
        f.quality = true;
        f.recovery.recover(ErrorEvent.timeout());
        assertEquals(java.util.Arrays.asList("started", "selectNextQuality"), f.calls);
    }

    @Test public void sourceFallbackDoesNotScheduleDeadline() {
        Fixture f = new Fixture();
        f.work = true;
        f.recovery.recover(ErrorEvent.url(0));
        assertEquals(java.util.Arrays.asList("started", "selectNextQuality", "stopWithError", "selectNextParse", "resetParse", "selectNextFlag", "recoverSource"), f.calls);
        assertTrue(f.tasks.isEmpty());
        f.recovery.recover(ErrorEvent.url(0));
        assertTrue(f.tasks.isEmpty());
        assertTrue(f.recovery.isRecovering());
    }

    @Test public void noMoreSourceWorkDoesNotKeepBackKeyOrLateDeadline() {
        Fixture f = new Fixture();
        f.recovery.recover(ErrorEvent.url(0));
        assertEquals(RecoveryWindow.Phase.CANCELLED, f.recovery.phase());
        assertFalse(f.recovery.isRecovering());
        assertTrue(f.tasks.isEmpty());
    }

    @Test public void cancellationAndClosedFlowRejectFurtherErrors() {
        Fixture f = new Fixture();
        f.recovery.recover(ErrorEvent.url(1));
        f.recovery.cancel();
        f.calls.clear();
        f.recovery.recover(ErrorEvent.url(1));
        assertTrue(f.calls.isEmpty());
        f.recovery.reset();
        f.recovery.recover(ErrorEvent.url(1));
        assertTrue(f.calls.contains("retry"));
        f.recovery.close();
        f.calls.clear();
        f.recovery.recover(ErrorEvent.url(1));
        assertTrue(f.calls.isEmpty());
        assertTrue(f.tasks.isEmpty());
    }

    @Test public void readyClearsActiveFlagButRetainsRetryPolicy() {
        Fixture f = new Fixture();
        f.recovery.recover(ErrorEvent.url(1));
        f.recovery.onPhase(VodPlaybackPhase.READY);
        assertFalse(f.recovery.isActive());
        assertTrue(f.tasks.isEmpty());
        f.calls.clear();
        f.recovery.recover(ErrorEvent.url(1));
        assertEquals(java.util.Arrays.asList("started", "selectNextQuality", "switchPlayer"), f.calls);
    }

    @Test public void sustainedReadyResetsRetryPolicyAndParallelParseFlag() {
        long[] now = {10_000L};
        Fixture f = new Fixture(() -> now[0]);
        assertEquals(-1, f.recovery.nextParseIndex(0, 2, i -> i == 0 ? 4 : 1));
        f.recovery.recover(ErrorEvent.url(1));
        f.recovery.onPhase(VodPlaybackPhase.READY);
        now[0] += 30_000L;
        f.calls.clear();
        f.recovery.recover(ErrorEvent.url(1));
        assertEquals(java.util.Arrays.asList("started", "retry"), f.calls);
        assertEquals(1, f.recovery.nextParseIndex(0, 2, i -> 1));
    }

    @Test public void resetClearsParallelParseFlag() {
        Fixture f = new Fixture();
        assertEquals(-1, f.recovery.nextParseIndex(0, 2, i -> i == 0 ? 4 : 1));
        f.recovery.reset();
        assertEquals(1, f.recovery.nextParseIndex(0, 2, i -> 1));
    }

    @Test public void bufferingResetsSustainedReadyWindow() {
        long[] now = {10_000L};
        Fixture f = new Fixture(() -> now[0]);
        f.recovery.recover(ErrorEvent.url(1));
        f.recovery.onPhase(VodPlaybackPhase.READY);
        now[0] += 10_000L;
        f.recovery.onPhase(VodPlaybackPhase.BUFFERING);
        now[0] += 30_000L;
        f.calls.clear();
        f.recovery.recover(ErrorEvent.url(1));
        assertEquals(java.util.Arrays.asList("started", "selectNextQuality", "switchPlayer"), f.calls);
    }

    @Test public void errorPhaseAfterSustainedReadyStillResetsRetryPolicy() {
        long[] now = {10_000L};
        Fixture f = new Fixture(() -> now[0]);
        f.recovery.recover(ErrorEvent.url(1));
        f.recovery.onPhase(VodPlaybackPhase.READY);
        now[0] += 30_000L;
        // Production order: the ERROR phase is observed before the error is recovered.
        f.recovery.onPhase(VodPlaybackPhase.ERROR);
        f.calls.clear();
        f.recovery.recover(ErrorEvent.url(1));
        assertEquals(java.util.Arrays.asList("started", "retry"), f.calls);
    }

    @Test public void stallAfterStablePlaybackRetriesOnceThenAdvances() {
        long[] now = {10_000L};
        Fixture f = new Fixture(() -> now[0]);
        f.work = true;
        f.recovery.onPhase(VodPlaybackPhase.READY);
        now[0] += 30_000L;
        f.recovery.onPhase(VodPlaybackPhase.BUFFERING);
        f.recovery.onPhase(VodPlaybackPhase.ERROR);
        f.recovery.recover(ErrorEvent.timeout());
        assertEquals(java.util.Arrays.asList("started", "retry"), f.calls);
        f.recovery.onPhase(VodPlaybackPhase.RESOLVING);
        f.recovery.onPhase(VodPlaybackPhase.ERROR);
        f.calls.clear();
        f.recovery.recover(ErrorEvent.timeout());
        assertTrue(f.calls.contains("stopWithError"));
        assertFalse(f.calls.contains("retry"));
    }

    @Test public void newAttemptAfterExhaustionIsRecoveredAgain() {
        Fixture f = new Fixture();
        f.recovery.recover(ErrorEvent.url(0));
        assertEquals(RecoveryWindow.Phase.CANCELLED, f.recovery.phase());
        f.recovery.onPhase(VodPlaybackPhase.RESOLVING);
        f.calls.clear();
        f.recovery.recover(ErrorEvent.url(1));
        assertEquals(java.util.Arrays.asList("started", "retry"), f.calls);
    }

    @Test public void disabledSourceChangeStillTriesParsersAndLinesOnly() {
        Fixture f = new Fixture();
        f.allowSourceChange = false;
        f.work = true;
        f.recovery.recover(ErrorEvent.url(0));
        assertEquals(java.util.Arrays.asList("started", "selectNextQuality", "stopWithError", "selectNextParse", "resetParse",
                "selectNextFlag", "isSourceSwitching", "showError"), f.calls);
        assertEquals(RecoveryWindow.Phase.CANCELLED, f.recovery.phase());
    }

    @Test public void disallowedPlayerSwitchSkipsSwitchAndAdvances() {
        Fixture f = new Fixture();
        f.allowPlayerSwitch = false;
        f.work = true;
        f.recovery.recover(ErrorEvent.url(1));
        f.calls.clear();
        f.recovery.recover(ErrorEvent.url(1));
        assertFalse(f.calls.contains("switchPlayer"));
        assertTrue(f.calls.contains("stopWithError"));
    }

    @Test public void standbyRunsAlongsideRetryAndIsCancelledWhenReady() {
        Fixture f = new Fixture();
        f.recovery.recover(ErrorEvent.url(1));
        assertEquals(java.util.Arrays.asList("prepareBackups"), f.standby);
        f.recovery.onPhase(VodPlaybackPhase.READY);
        f.recovery.onPhase(VodPlaybackPhase.READY);
        assertEquals(java.util.Arrays.asList("prepareBackups", "cancelBackups"), f.standby);
    }

    @Test public void falseReadyKeepsStandbyAndRepeatedBufferingSkipsTransientRetry() {
        long[] now = {1000};
        Fixture f = new Fixture(() -> now[0]);
        f.work = true;
        f.recovery.onPhase(VodPlaybackPhase.READY);
        now[0] += 31000;
        f.recovery.onPhase(VodPlaybackPhase.BUFFERING);
        f.standby.clear();
        f.recovery.onSample(PlaybackWatchdog.Action.PREPARE);
        f.recovery.onPhase(VodPlaybackPhase.READY, true);
        assertEquals(java.util.Collections.singletonList("prepareBackups"), f.standby);
        f.recovery.onPhase(VodPlaybackPhase.BUFFERING);
        f.recovery.onSample(PlaybackWatchdog.Action.FREQUENT_BUFFERING);
        f.recovery.onPhase(VodPlaybackPhase.ERROR);
        f.recovery.recover(ErrorEvent.timeout());
        assertTrue(f.calls.contains("stopWithError"));
        assertFalse(f.calls.contains("retry"));
    }

    @Test public void offlineRecoveryWaitsWithoutChargingFailuresOrSwitching() {
        Fixture f = new Fixture();
        boolean[] offline = {true};
        f.recovery.networkStatus(() -> offline[0]);
        f.recovery.recover(ErrorEvent.timeout());
        assertEquals(java.util.Collections.singletonList("started"), f.calls);
        assertEquals(1, f.tasks.size());
        Runnable check = f.tasks.keySet().iterator().next();
        f.tasks.clear();
        offline[0] = false;
        check.run();
        assertEquals(java.util.Arrays.asList("started", "retry"), f.calls);
        assertTrue(f.tasks.isEmpty());
    }

    @Test public void manualControlCancelsOfflineRecoveryAndRejectsLateCheck() {
        Fixture f = new Fixture();
        f.recovery.networkStatus(() -> true);
        f.recovery.recover(ErrorEvent.timeout());
        Runnable check = f.tasks.keySet().iterator().next();
        f.recovery.takeControl();
        check.run();
        assertTrue(f.tasks.isEmpty());
        assertFalse(f.calls.contains("retry"));
    }

    @Test public void repeatedDisconnectsUseOneNetworkCheckAndOneRetryPerRecovery() {
        Fixture f = new Fixture();
        boolean[] offline = {true};
        f.recovery.networkStatus(() -> offline[0]);
        for (int round = 1; round <= 3; round++) {
            offline[0] = true;
            f.recovery.recover(ErrorEvent.timeout());
            for (int check = 0; check < 3; check++) {
                assertEquals(1, f.tasks.size());
                Runnable task = f.tasks.keySet().iterator().next();
                f.tasks.clear();
                if (check == 2) offline[0] = false;
                task.run();
            }
            assertEquals(round, java.util.Collections.frequency(f.calls, "retry"));
            assertTrue(f.tasks.isEmpty());
            f.recovery.onPhase(VodPlaybackPhase.READY, false);
        }
    }

    private static class Fixture {
        final List<String> standby = new ArrayList<>();
        final TestVodFlow core = new TestVodFlow();
        final VodPlaybackCoordinator coordinator = core.coordinator;
        final Map<Runnable, Long> tasks = new LinkedHashMap<>();
        final List<String> calls = new ArrayList<>();
        boolean quality;
        boolean work;
        boolean allowPlayerSwitch = true;
        boolean allowSourceChange = true;
        final VodRecoveryFlow recovery;

        Fixture() {
            this(System::currentTimeMillis);
        }

        Fixture(java.util.function.LongSupplier clock) {
            recovery = new VodRecoveryFlow(coordinator,
                    (VodRecoveryFlow.Port) Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{VodRecoveryFlow.Port.class}, (object, method, args) -> {
                        if (method.getName().equals("prepareBackups") || method.getName().equals("cancelBackups")) {
                            standby.add(method.getName());
                            return null;
                        }
                        if (method.getName().equals("playerType")) return 2;
                        if (method.getReturnType() == boolean.class) {
                            switch (method.getName()) {
                                case "selectNextQuality": calls.add(method.getName()); return quality;
                                case "mayRecover": case "usesParse": return true;
                                case "mayChangeSource": return allowSourceChange;
                                case "allowPlayerSwitch": return allowPlayerSwitch;
                                case "hasRecoveryWork": return work;
                                default: calls.add(method.getName()); return false;
                            }
                        }
                        calls.add(method.getName());
                        return null;
                    }), new TaskScheduler() {
                        @Override public void post(Runnable task, long delay) { tasks.put(task, delay); }
                        @Override public void remove(Runnable task) { tasks.remove(task); }
                    }, clock);
        }
    }

    @Test public void pausedTimeCannotRenewRetryBudget() {
        long[] now = {0};
        Fixture f = new Fixture(() -> now[0]);
        f.recovery.recover(ErrorEvent.url(1));
        f.recovery.onPhase(VodPlaybackPhase.READY);
        now[0] = 1000;
        f.recovery.onPhase(VodPlaybackPhase.PAUSED);
        now[0] = 60_000;
        f.recovery.onPhase(VodPlaybackPhase.READY);
        f.calls.clear();
        f.recovery.recover(ErrorEvent.url(1));
        assertEquals(java.util.Arrays.asList("started", "selectNextQuality", "switchPlayer"), f.calls);
    }
}
