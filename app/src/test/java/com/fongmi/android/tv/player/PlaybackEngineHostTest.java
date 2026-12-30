package com.fongmi.android.tv.player;

import com.fongmi.android.tv.player.session.PlaybackItem;
import com.fongmi.android.tv.player.session.PlaybackPhase;
import com.fongmi.android.tv.player.session.PlaybackState;
import com.fongmi.android.tv.player.session.PlayerSession;
import com.fongmi.android.tv.utils.TaskScheduler;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import java.lang.reflect.Proxy;
import static org.junit.Assert.*;

public class PlaybackEngineHostTest {
    @Test public void oldTimeoutCannotFailANewAttemptOrReleasedSession() {
        List<Runnable> pending = new ArrayList<>();
        TaskScheduler scheduler = new TaskScheduler() {
            @Override public void post(Runnable task, long delay) { pending.add(task); }
            @Override public void remove(Runnable task) { pending.remove(task); }
        };
        PlaybackState[] state = {PlaybackState.IDLE};
        PlayerSession session = (PlayerSession) Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{PlayerSession.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "state": return state[0];
                        case "prepare":
                            long id = state[0].getSessionId() + 1;
                            state[0] = new PlaybackState(id, PlaybackPhase.PREPARING, (PlaybackItem) args[0], 0, -1, null);
                            return id;
                        case "release": return null;
                        default: throw new AssertionError(method.getName());
                    }
                });
        PlaybackEngineHost host = new PlaybackEngineHost(session, scheduler);
        int[] failures = {0};
        Runnable start = () -> host.prepare(() -> new PlaybackItem("film", "url", null, null, null, null, 0, false),
                100, () -> true, () -> failures[0]++, error -> { throw new AssertionError(error); });
        start.run();
        Runnable old = pending.get(0);
        start.run();
        assertEquals(1, pending.size());
        old.run();
        assertEquals(0, failures[0]);
        Runnable current = pending.get(0);
        current.run();
        assertEquals(1, failures[0]);
        host.close();
        assertTrue(pending.isEmpty());
        current.run();
        assertEquals(1, failures[0]);
    }


    @Test public void temporaryReleaseAllowsRebuildButFinalDisposalIsTerminal() {
        PlaybackEngineHost host = new PlaybackEngineHost();
        host.releaseEngine();
        host.initialize(PlayerType.EXO, 0, ignored -> {});
        assertFalse(host.isClosed());
        host.close();
        assertTrue(host.isClosed());
        try { host.initialize(PlayerType.EXO, 0, ignored -> {}); fail("Disposed host was reopened"); }
        catch (IllegalStateException expected) { assertEquals("engine host is closed", expected.getMessage()); }
        try { host.views(null, null); fail("Disposed host accepted views"); }
        catch (IllegalStateException expected) { assertEquals("engine host is closed", expected.getMessage()); }
    }
    @Test public void teardownDetachesTheSessionBeforeReleasingItAndIsIdempotent() {
        int[] released = {0};
        PlaybackEngineHost[] host = new PlaybackEngineHost[1];
        PlayerSession session = (PlayerSession) Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{PlayerSession.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("release")) {
                        assertNull(host[0].session());
                        released[0]++;
                        return null;
                    }
                    throw new AssertionError("Unexpected command " + method.getName());
                });
        host[0] = new PlaybackEngineHost(session);
        host[0].close(); host[0].close();
        assertEquals(1, released[0]);
    }
    @Test public void aNativeTeardownFailureCannotLeaveTheOldSessionAttached() {
        PlayerSession session = (PlayerSession) Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{PlayerSession.class},
                (proxy, method, args) -> { throw new IllegalStateException("native player unavailable"); });
        PlaybackEngineHost host = new PlaybackEngineHost(session);
        host.close();
        assertNull(host.session());
        assertNull(host.engine());
    }
}
