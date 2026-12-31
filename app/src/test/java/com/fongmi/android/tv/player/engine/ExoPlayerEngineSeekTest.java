package com.fongmi.android.tv.player.engine;

import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.exoplayer.ExoPlayer;

import org.junit.Before;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;

public class ExoPlayerEngineSeekTest {
    private ExoPlayerEngine engine;
    private long position = 10_000;
    private final List<EngineEvent> events = new ArrayList<>();
    private int state = Player.STATE_READY;
    private boolean playing = true;
    private boolean bufferOnSeek;
    private int seekCount;

    private PlaybackException failure;

    @Before public void setup() throws Exception {
        Class<?> unsafe = Class.forName("sun.misc.Unsafe");
        Field instance = unsafe.getDeclaredField("theUnsafe");
        instance.setAccessible(true);
        engine = (ExoPlayerEngine) unsafe.getMethod("allocateInstance", Class.class)
                .invoke(instance.get(null), ExoPlayerEngine.class);

        // PlaybackException's constructor reads Android's elapsedRealtime on the JVM.
        failure = (PlaybackException) unsafe.getMethod("allocateInstance", Class.class)
                .invoke(instance.get(null), PlaybackException.class);
        ExoPlayer player = (ExoPlayer) Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{ExoPlayer.class}, (proxy, method, args) -> {
            switch (method.getName()) {
                case "seekTo":
                    seekCount++;
                    if (bufferOnSeek) {
                        state = Player.STATE_BUFFERING;
                        engine.onPlaybackStateChanged(state);
                    } else position = (Long) args[args.length - 1];
                    return null;
                case "getPlaybackState": return state;
                case "getPlayWhenReady": return playing;
                case "getPlaybackSuppressionReason": return Player.PLAYBACK_SUPPRESSION_REASON_NONE;
                case "getCurrentPosition": case "getBufferedPosition": return position;
                case "getDuration": return 100_000L;
                case "isPlaying": return playing && state == Player.STATE_READY;
                case "getPlaybackParameters": return PlaybackParameters.DEFAULT;
                case "getVideoSize": return VideoSize.UNKNOWN;
                default: return null;
            }
        });
        set(engine, "player", player);
        set(engine, "phase", EnginePhase.PREPARING);
        set(engine, "requestedStartPosition", 10_000L);
        set(engine, "pendingStartSeek", true);

        set(engine, "sessionId", 1L);
        set(engine, "pendingReady", true);
        set(engine, "listener", (PlayerEngine.Listener) events::add);
    }

    @Test public void preparingSeekUpdatesSnapshotUsedByImmediateReload() throws Exception {
        position = 0;
        set(engine, "phase", EnginePhase.BUFFERING);
        assertEquals(10_000, engine.snapshot().getPosition());
        set(engine, "phase", EnginePhase.ERROR);
        assertEquals(10_000, engine.snapshot().getPosition());
        set(engine, "phase", EnginePhase.PREPARING);
        engine.seekTo(40_000);

        assertEquals(40_000, position);
        assertEquals(40_000, engine.snapshot().getPosition());
        position = 0;
        set(engine, "phase", EnginePhase.ERROR);
        assertEquals(40_000, engine.snapshot().getPosition());
        set(engine, "phase", EnginePhase.PREPARING);
        engine.seekTo(-1);
        assertEquals(0, engine.snapshot().getPosition());
    }

    @Test public void firstFrameBeforeReadyCorrectsResumeAndTracksProgress() {
        position = 0;
        engine.onRenderedFirstFrame();
        assertEquals(1, seekCount);
        assertEquals(10000, events.get(0).getPosition());
        position = 13500;
        assertEquals(13500, engine.snapshot().getPosition());
    }

    @Test public void playingCallbackBeforeStateDoesNotFreezeSnapshot() {
        engine.onIsPlayingChanged(true);
        position = 18000;
        assertEquals(18000, engine.snapshot().getPosition());
        engine.onPlaybackStateChanged(Player.STATE_READY);
        assertEquals(0, seekCount);
    }

    @Test public void correctiveSeekFailureKeepsTargetForFallback() {
        position = 0;
        bufferOnSeek = true;
        engine.onPlaybackStateChanged(Player.STATE_READY);
        assertEquals(EnginePhase.BUFFERING, events.get(0).getPhase());
        failPlayback();
        assertEquals(EnginePhase.ERROR, engine.snapshot().getPhase());
        assertEquals(10000, engine.snapshot().getPosition());
        assertEquals(10000, events.get(events.size() - 1).getPosition());
    }

    @Test public void correctiveSeekCannotLoopOnImpreciseSource() {
        position = 0;
        bufferOnSeek = true;
        engine.onPlaybackStateChanged(Player.STATE_READY);
        position = 6000;
        state = Player.STATE_READY;
        engine.onPlaybackStateChanged(state);
        engine.onIsPlayingChanged(true);
        assertEquals(1, seekCount);
        assertEquals(6000, engine.snapshot().getPosition());
    }

    @Test public void pausedResumeWithinToleranceDoesNotSeekAgain() {
        playing = false;
        position = 8500;
        engine.onPlaybackStateChanged(state);
        assertEquals(EnginePhase.PAUSED, events.get(0).getPhase());
        assertEquals(8500, events.get(0).getPosition());
        assertEquals(0, seekCount);
    }

    @Test public void fatalErrorSurvivesIdleAndLateFrame() {
        position = 0;
        failPlayback();
        state = Player.STATE_IDLE;
        engine.onPlaybackStateChanged(state);
        state = Player.STATE_READY;
        engine.onRenderedFirstFrame();
        engine.onIsPlayingChanged(true);
        assertEquals(1, events.size());
        assertEquals(EnginePhase.ERROR, events.get(0).getPhase());
        assertEquals(10000, events.get(0).getPosition());
    }

    @Test public void stoppedPlayerIgnoresStaleCallbacks() {
        engine.stop();
        engine.onPlaybackStateChanged(Player.STATE_READY);
        engine.onRenderedFirstFrame();
        failPlayback();
        assertEquals(1, events.size());
        assertEquals(EnginePhase.STOPPED, events.get(0).getPhase());
    }

    @Test public void seekAfterEndReopensPlayback() {
        state = Player.STATE_ENDED;
        engine.onPlaybackStateChanged(state);
        assertEquals(EnginePhase.ENDED, engine.snapshot().getPhase());
        engine.seekTo(2500);
        state = Player.STATE_READY;
        engine.onIsPlayingChanged(true);
        assertEquals(EnginePhase.READY, engine.snapshot().getPhase());
        assertEquals(2500, engine.snapshot().getPosition());
    }

    @Test public void userSeekDuringCorrectionReplacesFallbackPosition() {
        position = 0;
        bufferOnSeek = true;
        engine.onRenderedFirstFrame();
        assertEquals(EnginePhase.BUFFERING, engine.snapshot().getPhase());
        engine.seekTo(42000);
        failPlayback();
        assertEquals(42000, engine.snapshot().getPosition());
        assertEquals(2, seekCount);
    }

    @Test public void stalePlayingEventCannotConsumePausedResume() {
        playing = false;
        position = 0;
        engine.onIsPlayingChanged(true);
        assertEquals(0, events.size());
        assertEquals(0, seekCount);
        engine.pause();
        assertEquals(1, seekCount);
        assertEquals(10000, events.get(0).getPosition());
        assertEquals(EnginePhase.PAUSED, events.get(0).getPhase());
    }

    private void failPlayback() {
        engine.onPlayerError(failure);
    }

    private static void set(Object object, String name, Object value) throws Exception {
        Field field = object.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(object, value);
    }
}
