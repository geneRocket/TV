package com.fongmi.android.tv.player.engine;

import com.fongmi.android.tv.utils.AppTaskScheduler;
import com.fongmi.android.tv.utils.TaskScheduler;
import com.fongmi.android.tv.bean.Track;
import com.fongmi.android.tv.player.IjkUtil;

import com.github.catvod.net.OkHttp;

import java.io.IOException;
import java.util.HashMap;

import tv.danmaku.ijk.media.player.MediaSource;
import tv.danmaku.ijk.media.player.IMediaPlayer;
import tv.danmaku.ijk.media.player.ui.IjkVideoView;

public final class IjkPlayerEngine implements PlayerEngine, IMediaPlayer.Listener {

    private static final long READY_FALLBACK_MS = 1000;

    private final IjkVideoView player;
    private final Runnable readyFallback;
    private final TaskScheduler scheduler;
    private Listener listener;
    private long sessionId;
    private long requestedStartPosition;
    private EnginePhase phase = EnginePhase.IDLE;
    private boolean playWhenReady;
    private boolean pendingStartSeek;
    private boolean pendingReady;
    private boolean released;
    private MpvHttpBridge bridge;

    public IjkPlayerEngine(IjkVideoView view, int playerType, int render, int decode) {
        this(view, playerType, render, decode, AppTaskScheduler.get());
    }

    IjkPlayerEngine(IjkVideoView view, int playerType, int render, int decode, TaskScheduler scheduler) {
        this.player = view.render(render).decode(decode);
        this.scheduler = scheduler;
        this.readyFallback = this::dispatchReadyFallback;
        player.addListener(this);
        player.setPlayer(playerType);
    }

    public IjkVideoView player() {
        return player;
    }

    @Override
    public void prepare(EngineRequest request, Listener listener) {
        prepare(request, listener, false);
    }

    @Override public void replaceMedia(EngineRequest request, Listener listener) {
        prepare(request, listener, true);
    }

    private void prepare(EngineRequest request, Listener listener, boolean replace) {
        requireActive();
        closeBridge();
        this.sessionId = request.getSessionId();
        this.requestedStartPosition = request.getStartPosition();
        this.listener = listener;
        this.phase = EnginePhase.PREPARING;
        this.playWhenReady = request.isPlayWhenReady();
        this.pendingStartSeek = requestedStartPosition > 0;
        this.pendingReady = true;
        scheduler.remove(readyFallback);
        MediaSource source = IjkUtil.getSource(request.getHeaders(), request.getUrl());
        String url = source.getUri().toString();
        if (OkHttp.selector().hasProxyRoutes() && MpvHttpBridge.supports(url, request.getFormat())) {
            try {
                bridge = new MpvHttpBridge(url, source.getHeaders());
                source = new MediaSource(new HashMap<>(), android.net.Uri.parse(bridge.wrap(url)));
            } catch (IOException failure) {
                pendingReady = false;
                phase = EnginePhase.ERROR;
                emit(failure);
                return;
            }
        }
        scheduler.post(readyFallback, READY_FALLBACK_MS);
        player.setMediaSource(source, Math.max(request.getStartPosition(), 0), playWhenReady, replace);
        if (phase == EnginePhase.PREPARING) { if (playWhenReady) player.start(); else player.pause(); }
    }

    @Override public void play() {
        requireActive();
        if (!acceptsCallbacks()) return;
        playWhenReady = true;
        player.start();
        if (phase == EnginePhase.PAUSED) {
            phase = player.isPlaying() ? EnginePhase.READY : EnginePhase.BUFFERING;
            emit(null);
        }
    }

    @Override public void pause() {
        requireActive();
        if (!acceptsCallbacks()) return;
        playWhenReady = false;
        player.pause();
        if (phase == EnginePhase.READY || (phase == EnginePhase.BUFFERING && !pendingReady)) {
            phase = EnginePhase.PAUSED;
            emit(null);
        }
    }

    @Override public void seekTo(long position) {
        requireActive();
        requestedStartPosition = Math.max(position, 0);
        if (pendingReady) {
            pendingStartSeek = true;
            player.seekTo(requestedStartPosition);
            return;
        }
        pendingStartSeek = false;
        player.seekTo(requestedStartPosition);
    }

    @Override
    public void stop() {
        if (released) return;
        removeReadyFallback();
        playWhenReady = false;
        pendingStartSeek = false;
        pendingReady = false;
        phase = EnginePhase.STOPPED;
        closeBridge();
        if (player.getPlaybackState() != IjkVideoView.STATE_IDLE) player.stop();
        emit(null);
    }

    @Override public void setSpeed(float speed) { requireActive(); player.setSpeed(speed); }

    @Override
    public void setTrack(Track track) {
        requireActive();
        if (track == null) return;
        if (track.isSelected()) player.selectTrack(track.getType(), track.getTrack());
        else player.deselectTrack(track.getType(), track.getTrack());
    }

    @Override
    public EngineSnapshot snapshot() {
        boolean starting = pendingReady || pendingStartSeek || phase == EnginePhase.PREPARING;
        long position = starting ? requestedStartPosition : player.getCurrentPosition();
        long buffered = starting ? requestedStartPosition : player.getBufferedPosition();
        return new EngineSnapshot(sessionId, phase, position, player.getDuration(), buffered, player.isPlaying(), player.getSpeed(), player.getVideoWidth(), player.getVideoHeight(), player.getRenderedFrames());
    }

    @Override
    public void release() {
        if (released) return;
        released = true;
        listener = null;
        phase = EnginePhase.RELEASED;
        pendingReady = false;
        EngineCleanup.release(this::removeReadyFallback, this::closeBridge,
                () -> player.removeListener(this), player::release);
    }

    @Override
    public void onPrepared(IMediaPlayer mp) {
        if (!acceptsCallbacks()) return;
        removeReadyFallback();
        pendingReady = false;
        // IjkVideoView applies its pending seek before forwarding onPrepared to us.
        pendingStartSeek = false;
        // The view also starts playback after this callback when its target is playing.
        phase = playWhenReady ? EnginePhase.READY : EnginePhase.PAUSED;
        emit(null);
    }

    @Override
    public void onCompletion(IMediaPlayer mp) {
        if (!acceptsCallbacks()) return;
        removeReadyFallback();
        pendingReady = false;
        playWhenReady = false;
        closeBridge();
        phase = EnginePhase.ENDED;
        emit(null);
    }

    @Override
    public void onInfo(IMediaPlayer mp, int what, int extra) {
        if (!acceptsCallbacks()) return;
        switch (what) {
            case IMediaPlayer.MEDIA_INFO_BUFFERING_START:
                // A paused initial seek may never produce BUFFERING_END until
                // playback resumes. Native buffering must not override user pause.
                if (!playWhenReady) break;
                phase = EnginePhase.BUFFERING;
                emit(null);
                break;
            case IMediaPlayer.MEDIA_INFO_BUFFERING_END:
            case IMediaPlayer.MEDIA_INFO_AUDIO_RENDERING_START:
            case IMediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START:
            case IMediaPlayer.MEDIA_INFO_VIDEO_SEEK_RENDERING_START:
            case IMediaPlayer.MEDIA_INFO_AUDIO_SEEK_RENDERING_START:
                removeReadyFallback();
                pendingReady = false;
                phase = playWhenReady && player.isPlaying() ? EnginePhase.READY : EnginePhase.PAUSED;
                ensureStartPositionApplied();
                emit(null);
                break;
        }
    }

    @Override
    public void onBufferingUpdate(IMediaPlayer mp, int percent) {
    }

    @Override
    public boolean onError(IMediaPlayer mp, int what, int extra) {
        if (!acceptsCallbacks()) return true;
        removeReadyFallback();
        playWhenReady = false;
        pendingReady = false;
        closeBridge();
        phase = EnginePhase.ERROR;
        emit(new IjkPlaybackException(what, extra));
        return true;
    }

    private boolean acceptsCallbacks() {
        return !released && sessionId > 0 && phase != EnginePhase.STOPPED
                && phase != EnginePhase.ERROR && phase != EnginePhase.ENDED;
    }

    private void dispatchReadyFallback() {
        if (!pendingReady || !acceptsCallbacks()) return;
        int state = player.getPlaybackState();
        if (state == IjkVideoView.STATE_IDLE || state == IjkVideoView.STATE_PREPARING || state == IjkVideoView.STATE_ERROR) return;
        pendingReady = false;
        phase = playWhenReady ? EnginePhase.READY : EnginePhase.PAUSED;
        emit(null);
    }

    private void closeBridge() {
        if (bridge == null) return;
        bridge.stop();
        bridge = null;
    }

    private void removeReadyFallback() {
        scheduler.remove(readyFallback);
    }

    private void emit(Throwable error) {
        if (listener == null || released) return;
        EngineSnapshot snapshot = snapshot();
        listener.onEngineEvent(error == null
                ? EngineEvent.state(sessionId, phase, snapshot.getPosition(), snapshot.getDuration())
                : EngineEvent.error(sessionId, error, snapshot.getPosition(), snapshot.getDuration()));
    }

    private void ensureStartPositionApplied() {
        if (!pendingStartSeek) return;
        pendingStartSeek = false;
        player.seekTo(requestedStartPosition);
    }

    private void requireActive() {
        if (released) throw new IllegalStateException("engine is released");
    }

    public static final class IjkPlaybackException extends RuntimeException {

        private final int what;
        private final int extra;

        IjkPlaybackException(int what, int extra) {
            super("IJK playback failed: what=" + what + ", extra=" + extra);
            this.what = what;
            this.extra = extra;
        }

        public int getWhat() { return what; }

        public int getExtra() { return extra; }
    }
}
