package com.fongmi.android.tv.ui.activity;

import android.view.View;
import android.widget.LinearLayout;

import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.databinding.ActivityVideoBinding;
import com.fongmi.android.tv.databinding.ViewWidgetVodBinding;
import com.fongmi.android.tv.player.vod.TestVodFlow;
import com.fongmi.android.tv.player.vod.VodPlaybackPhase;
import com.fongmi.android.tv.utils.CallbackScope;
import com.fongmi.android.tv.utils.TaskScheduler;

import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import static org.junit.Assert.*;

public class PlaybackReselectionTest {
    @Test public void pausedPlaybackHidesExistingLoadingIndicator() throws Exception {
        Fixture fixture = new Fixture();
        ActivityVideoBinding binding = allocate(ActivityVideoBinding.class);
        ViewWidgetVodBinding widget = allocate(ViewWidgetVodBinding.class);
        ProgressView progress = allocate(ProgressView.class);
        setField(ViewWidgetVodBinding.class, widget, "progress", progress);
        setField(ActivityVideoBinding.class, binding, "widget", widget);
        setField(VideoActivity.class, fixture.activity, "mBinding", binding);
        setField(BaseVideoActivity.class, fixture.activity, "mPlaybackCoordinator", fixture.playback.coordinator);
        setField(BaseVideoActivity.class, fixture.activity, "mUiCallbacks", new CallbackScope(new TaskScheduler() {
            @Override public void post(Runnable task, long delay) {}
            @Override public void remove(Runnable task) {}
        }));
        progress.setVisibility(View.VISIBLE);
        fixture.playback.coordinator.pause();

        Method render = VideoActivity.class.getDeclaredMethod("renderPlaybackProgress");
        render.setAccessible(true);
        render.invoke(fixture.activity);

        assertEquals(View.GONE, progress.visibility);
    }

    @Test public void bufferingUiUsesFlowSnapshotInsteadOfControllerCache() throws Exception {
        Fixture fixture = new Fixture();
        Class<?> unsafe = Class.forName("sun.misc.Unsafe");
        Field singleton = unsafe.getDeclaredField("theUnsafe");
        singleton.setAccessible(true);
        Object player = unsafe.getMethod("allocateInstance", Class.class).invoke(singleton.get(null),
                com.fongmi.android.tv.player.PlaybackController.class);
        Field cache = player.getClass().getDeclaredField("playerState");
        cache.setAccessible(true);
        cache.setInt(player, androidx.media3.common.Player.STATE_BUFFERING);
        Field players = BaseVideoActivity.class.getDeclaredField("mPlayers");
        players.setAccessible(true);
        players.set(fixture.activity, player);
        Method buffering = BaseVideoActivity.class.getDeclaredMethod("isBuffering");
        buffering.setAccessible(true);
        assertEquals(VodPlaybackPhase.IDLE, fixture.playback.flow.state().getPhase());
        assertFalse((Boolean) buffering.invoke(fixture.activity));
    }

    @Test public void takingControlAfterReadyDoesNotStopSuccessfulPlayback() throws Exception {
        Fixture fixture = new Fixture();
        Method takeControl = BaseVideoActivity.class.getDeclaredMethod("takePlaybackControl");
        takeControl.setAccessible(true);

        takeControl.invoke(fixture.activity);

        assertFalse(fixture.playback.recovery.isActive());
        assertTrue(fixture.playback.tasks.isEmpty());
        assertEquals(VodPlaybackPhase.IDLE, fixture.playback.coordinator.state().getPhase());
    }

    @Test public void currentRouteDoesNotStopPlaybackDuringRecoveryObservation() throws Exception {
        Fixture fixture = new Fixture();
        Flag current = new Flag();
        current.setActivated(current);

        fixture.activity.onItemClick(current);

        assertFalse(fixture.playback.recovery.isActive());
        assertTrue(fixture.playback.tasks.isEmpty());
    }

    private static class Fixture {
        final VideoActivity activity;
        final TestVodFlow playback = new TestVodFlow();

        Fixture() throws Exception {
            activity = allocate(VideoActivity.class);
            setField(BaseVideoActivity.class, activity, "mPlaybackFlow", playback.flow);
            setField(VideoActivity.class, activity, "mBroken", new java.util.HashSet<>());
            setField(BaseVideoActivity.class, activity, "mLineRecovery", new com.fongmi.android.tv.player.vod.VodLineRecovery());
            playback.recovery.onPhase(VodPlaybackPhase.READY);
        }
    }

    private static final class ProgressView extends LinearLayout {
        int visibility;
        private ProgressView() { super(null); }
        @Override public void setVisibility(int visibility) { this.visibility = visibility; }
    }

    private static <T> T allocate(Class<T> type) throws Exception {
        Class<?> unsafe = Class.forName("sun.misc.Unsafe");
        Field instance = unsafe.getDeclaredField("theUnsafe");
        instance.setAccessible(true);
        return type.cast(unsafe.getMethod("allocateInstance", Class.class).invoke(instance.get(null), type));
    }

    private static void setField(Class<?> owner, Object target, String name, Object value) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
