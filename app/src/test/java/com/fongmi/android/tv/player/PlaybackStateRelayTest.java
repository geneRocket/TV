package com.fongmi.android.tv.player;

import com.fongmi.android.tv.player.session.PlaybackPhase;
import com.fongmi.android.tv.player.session.PlaybackState;
import com.fongmi.android.tv.player.session.PlayerSession;
import com.fongmi.android.tv.player.vod.TestVodFlow;
import com.fongmi.android.tv.player.vod.VodPlaybackPhase;
import com.fongmi.android.tv.ui.activity.BaseVideoActivity;
import com.fongmi.android.tv.ui.activity.VideoActivity;

import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class PlaybackStateRelayTest {
    private PlaybackState state = PlaybackState.IDLE;
    private final PlayerSession session = (PlayerSession) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{PlayerSession.class}, (proxy, method, args) -> {
                if ("state".equals(method.getName())) return state;
                throw new AssertionError(method.getName());
            });
    private final PlaybackStateRelay relay = new PlaybackStateRelay(() -> session);

    @Test public void retryInsideObserverSupersedesOldStateForRemainingListeners() {
        List<PlaybackPhase> seen = new ArrayList<>();
        relay.observe(update -> {
            if (update.getPhase() == PlaybackPhase.ERROR) {
                state = new PlaybackState(2, PlaybackPhase.PREPARING, null, 0, -1, null);
                relay.publish(state);
            }
        });
        relay.observe(update -> seen.add(update.getPhase()));
        state = new PlaybackState(1, PlaybackPhase.ERROR, null, 0, -1, null);
        assertFalse(relay.publish(state));
        assertEquals(Arrays.asList(PlaybackPhase.IDLE, PlaybackPhase.PREPARING), seen);
        assertTrue(relay.isBuffering());
        state = new PlaybackState(2, PlaybackPhase.PAUSED, null, 0, -1, null);
        assertTrue(relay.publish(state));
        assertTrue(relay.isReady());
        assertFalse(relay.isBuffering());
    }

    // Shared by leanback and mobile. Allocate without Android views or media services.
    @Test public void bufferingUiUsesFlowSnapshotInsteadOfControllerCache() throws Exception {
        Class<?> unsafe = Class.forName("sun.misc.Unsafe");
        Field singleton = unsafe.getDeclaredField("theUnsafe");
        singleton.setAccessible(true);
        Method allocate = unsafe.getMethod("allocateInstance", Class.class);
        VideoActivity activity = (VideoActivity) allocate.invoke(singleton.get(null), VideoActivity.class);
        PlaybackController player = (PlaybackController) allocate.invoke(singleton.get(null), PlaybackController.class);
        state = new PlaybackState(1, PlaybackPhase.BUFFERING, null, 0, -1, null);
        assertTrue(relay.publish(state));
        inject(PlaybackController.class, player, "states", relay);
        assertTrue(player.isBuffering());
        TestVodFlow playback = new TestVodFlow();
        inject(BaseVideoActivity.class, activity, "mPlayers", player);
        inject(BaseVideoActivity.class, activity, "mPlaybackFlow", playback.flow);
        Method buffering = BaseVideoActivity.class.getDeclaredMethod("isBuffering");
        buffering.setAccessible(true);
        assertEquals(VodPlaybackPhase.IDLE, playback.flow.state().getPhase());
        assertFalse((Boolean) buffering.invoke(activity));
    }

    private static void inject(Class<?> owner, Object instance, String name, Object value) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        field.set(instance, value);
    }
}
