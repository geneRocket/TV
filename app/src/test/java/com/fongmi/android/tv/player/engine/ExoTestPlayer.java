package com.fongmi.android.tv.player.engine;

import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.exoplayer.ExoPlayer;

import java.lang.reflect.Proxy;

/** Drives Media3 callbacks through the production engine without Android rendering. */
public final class ExoTestPlayer {
    public final ExoPlayerEngine engine;
    public int listeners, releases;
    public float speed = 1f;
    public long start = -1;
    public long position;
    public long duration = 100_000;
    private int state = Player.STATE_IDLE;
    private boolean play;
    private Player.Listener listener;

    public ExoTestPlayer() {
        ExoPlayer player = (ExoPlayer) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class[]{ExoPlayer.class}, (proxy, method, args) -> {
            switch (method.getName()) {
                case "addListener": listeners++; listener = (Player.Listener) args[0]; break;
                case "removeListener": if (listener == args[0]) listeners--; break;
                case "release": releases++; break;
                case "setPlaybackSpeed": speed = (float) args[0]; break;
                case "setMediaItem": start = position = (long) args[1]; break;
                case "setPlayWhenReady": play = (boolean) args[0]; break;
                case "seekTo": position = (long) args[0]; break;
                case "play": play = true; break;
                case "pause": play = false; break;
                case "prepare": buffering(); break;
                case "stop": state = Player.STATE_IDLE; break;
                case "getVolume": return 1f;
                case "setPlaybackParameters": speed = ((PlaybackParameters) args[0]).speed; break;
                case "getPlaybackState": return state;
                case "getPlayWhenReady": return play;
                case "getPlaybackSuppressionReason": return Player.PLAYBACK_SUPPRESSION_REASON_NONE;
                case "getCurrentPosition": case "getBufferedPosition": return position;
                case "getDuration": return duration;
                case "isPlaying": return play && state == Player.STATE_READY;
                case "getPlaybackParameters": return new PlaybackParameters(speed);
                case "getVideoSize": return VideoSize.UNKNOWN;
            }
            return null;
        });
        engine = new ExoPlayerEngine(null, 0, false, false, player, request -> null);
    }

    public void buffering() {
        state = Player.STATE_BUFFERING;
        listener.onPlaybackStateChanged(state);
    }

    public void ready(long at) {
        position = at;
        state = Player.STATE_READY;
        listener.onPlaybackStateChanged(state);
        listener.onIsPlayingChanged(play);
    }

    public void firstFrame(long at) {
        position = at;
        state = Player.STATE_READY;
        listener.onRenderedFirstFrame();
    }

    // PlaybackException's public constructor reads Android's elapsedRealtime.
    static PlaybackException networkFailure() {
        return new PlaybackException("offline", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                android.os.Bundle.EMPTY, 1000L) {};
    }

    public void fail() {
        listener.onPlayerError(networkFailure());
        state = Player.STATE_IDLE;
        listener.onPlaybackStateChanged(state);
    }
}
