package com.fongmi.android.tv.player.engine;

import androidx.annotation.NonNull;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Metadata;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.DecoderCounters;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.ui.PlayerView;

import com.fongmi.android.tv.player.ChapterDetector;
import com.fongmi.android.tv.player.MediaChapter;
import com.fongmi.android.tv.player.DecodeMode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Function;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.bean.Track;
import com.fongmi.android.tv.player.exo.ExoUtil;
import com.fongmi.android.tv.player.session.PlaybackItem;
import com.fongmi.android.tv.utils.UrlUtil;

public final class ExoPlayerEngine implements PlayerEngine, Player.Listener {

    private ExoPlayer player;
    private final ExoStandby standby = new ExoStandby();
    private final int decode;
    private final boolean playWithOthers;
    private final PlayerView view;
    private final boolean tunnel;
    private final Function<EngineRequest, MediaItem> mediaItems;
    private Listener listener;
    private long sessionId;
    private long frameStart;
    private boolean awaitingFrame;
    private long requestedStartPosition;
    private EnginePhase phase = EnginePhase.IDLE;
    private boolean pendingStartSeek;
    private boolean startSeekCorrected;
    private boolean pendingReady;
    private boolean released;
    private boolean retainingFrame;
    private volatile List<MediaChapter> chapters = Collections.emptyList();

    public ExoPlayerEngine(PlayerView view, int decode, boolean playWithOthers, boolean tunnel) {
        this(view, decode, playWithOthers, tunnel, buildPlayer(decode, tunnel, false), request -> ExoUtil.getMediaItem(request.getHeaders(), UrlUtil.uri(request.getUrl()),
                        request.getFormat(), request.getDrm(), request.getSubtitles(), decode, request.isForceLive()));
    }

    private static ExoPlayer buildPlayer(int decode, boolean tunnel, boolean standby) {
        return new ExoPlayer.Builder(App.get())
                .setLoadControl(standby ? new StandbyLoadControl(ExoUtil.buildLoadControl()) : ExoUtil.buildLoadControl())
                .setTrackSelector(ExoUtil.buildTrackSelector(tunnel && decode != DecodeMode.SOFTWARE))
                .setRenderersFactory(ExoUtil.buildRenderersFactory(decode))
                .setMediaSourceFactory(ExoUtil.buildMediaSourceFactory())
                .setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS)
                .build();
    }

    public boolean supportsStandby() {
        if (released || tunnel || view == null) return false;
        android.app.ActivityManager manager = (android.app.ActivityManager) App.get().getSystemService(android.content.Context.ACTIVITY_SERVICE);
        return manager != null && !manager.isLowRamDevice() && manager.getMemoryClass() >= 192;
    }

    public void clearStandby() { standby.clear(); }

    public void stage(PlaybackItem item, long position, java.util.function.Consumer<Boolean> done) {
        stage(item, position, done, () -> buildPlayer(decode, false, true));
    }

    void stage(PlaybackItem item, long position, java.util.function.Consumer<Boolean> done, java.util.function.Supplier<ExoPlayer> factory) {
        EngineRequest request = new EngineRequest(1, item.getUrl(), item.getHeaders(), item.getFormat(),
                null, item.getSubtitles(), Math.max(0, position), false, false);
        MediaItem media;
        try { media = mediaItems.apply(request); }
        catch (RuntimeException invalid) { done.accept(false); return; }
        standby.start(request, media, factory, done);
    }

    ExoPlayerEngine(PlayerView view, int decode, boolean playWithOthers, boolean tunnel, ExoPlayer player,
                    Function<EngineRequest, MediaItem> mediaItems) {
        this.view = view;
        this.decode = decode;
        this.playWithOthers = playWithOthers;
        this.tunnel = tunnel && decode != DecodeMode.SOFTWARE;
        this.player = player;
        this.mediaItems = mediaItems;
        try {
            player.setAudioAttributes(AudioAttributes.DEFAULT, !playWithOthers);
            player.setHandleAudioBecomingNoisy(true);
            player.setPlayWhenReady(false);
            player.addListener(this);
            if (view != null) view.setPlayer(player);
        } catch (RuntimeException | LinkageError failure) {
            try { release(); }
            catch (RuntimeException | LinkageError cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    public ExoPlayer player() {
        return player;
    }

    public List<MediaChapter> getChapters() {
        return chapters;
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
        if (replace && view != null) {
            view.setKeepContentOnPlayerReset(true);
            retainingFrame = true;
        }
        frameStart = System.nanoTime();
        awaitingFrame = true;
        this.sessionId = request.getSessionId();
        this.requestedStartPosition = request.getStartPosition();
        this.listener = listener;
        this.phase = EnginePhase.PREPARING;
        this.pendingStartSeek = requestedStartPosition > 0;
        this.startSeekCorrected = false;
        this.pendingReady = true;
        this.chapters = Collections.emptyList();
        ExoPlayer prepared = standby.take(request);
        if (prepared != null) {
            adopt(prepared, request);
            return;
        }
        MediaItem item = mediaItems.apply(request);
        player.setPlayWhenReady(request.isPlayWhenReady());
        player.setMediaItem(item, request.getStartPosition());
        player.prepare();
    }

    private void adopt(ExoPlayer prepared, EngineRequest request) {
        ExoPlayer previous = player;
        previous.removeListener(this);
        player = prepared;
        try {
            previous.pause();
            prepared.setAudioAttributes(AudioAttributes.DEFAULT, !playWithOthers);
            prepared.setHandleAudioBecomingNoisy(true);
            prepared.setPlaybackParameters(previous.getPlaybackParameters());
            prepared.setVolume(previous.getVolume());
            long position = request.getStartPosition();
            // The outgoing source may have advanced during verification.
            if (position >= 0 && position != prepared.getCurrentPosition()) prepared.seekTo(position);
            if (view != null) view.setPlayer(prepared);
            prepared.addListener(this);
            prepared.setPlayWhenReady(request.isPlayWhenReady());
            if (pendingReady) onPlaybackStateChanged(prepared.getPlaybackState());
            if (pendingReady && prepared.isPlaying()) onIsPlayingChanged(true);
        } finally {
            ExoStandby.release(previous);
        }
    }

    @Override public void play() { requireActive(); player.play(); }

    @Override public void pause() {
        requireActive();
        player.pause();
        if (phase != EnginePhase.PAUSED && readyAtStartPosition()) {
            pendingReady = false;
            phase = EnginePhase.PAUSED;
            emit(null);
        }
    }

    @Override public void seekTo(long position) {
        requireActive();
        requestedStartPosition = Math.max(position, 0);
        pendingStartSeek = pendingReady && requestedStartPosition > 0;
        startSeekCorrected = false;
        // Seeking back after the end replays the item, so listen to the player again.
        if (phase == EnginePhase.ENDED) phase = EnginePhase.BUFFERING;
        player.seekTo(requestedStartPosition);
    }

    @Override
    public void stop() {
        if (released) return;
        pendingStartSeek = false;
        pendingReady = false;
        chapters = Collections.emptyList();
        phase = EnginePhase.STOPPED;
        player.stop();
        clearRetention();
        player.clearMediaItems();
        emit(null);
    }

    private void clearRetention() {
        if (!retainingFrame) return;
        retainingFrame = false;
        view.setKeepContentOnPlayerReset(false);
    }

    public boolean canAdjustSpeed() { return !tunnel; }

    @Override public void setSpeed(float speed) { requireActive(); if (canAdjustSpeed()) player.setPlaybackSpeed(speed); }

    @Override
    public void setTrack(Track track) {
        requireActive();
        if (track == null) return;
        if (track.isSelected()) ExoUtil.selectTrack(player, track.getGroup(), track.getTrack());
        else ExoUtil.deselectTrack(player, track.getGroup(), track.getTrack());
    }

    @Override
    public EngineSnapshot snapshot() {
        // During initial buffering or an early failure Exo can still report zero.
        // Do not let that replace the resume point needed by recovery.
        boolean starting = phase == EnginePhase.PREPARING || pendingStartSeek;
        long position = starting ? requestedStartPosition : player.getCurrentPosition();
        long buffered = starting ? requestedStartPosition : player.getBufferedPosition();
        DecoderCounters counters = !starting ? player.getVideoDecoderCounters() : null;
        if (counters != null) counters.ensureUpdated();
        return new EngineSnapshot(sessionId, phase, position, player.getDuration(), buffered, player.isPlaying(), player.getPlaybackParameters().speed, player.getVideoSize().width, player.getVideoSize().height,
                // Nothing is drawn while the view is hidden (background audio), so the count is meaningless then.
                counters == null || view == null || view.getWindowVisibility() != android.view.View.VISIBLE || !view.isShown() ? -1 : counters.renderedOutputBufferCount);
    }

    @Override
    public void release() {
        if (released) return;
        released = true;
        standby.clear();
        pendingReady = false;
        pendingStartSeek = false;
        phase = EnginePhase.RELEASED;
        listener = null;
        try {
            player.removeListener(this);
        } finally {
            try {
                if (view != null && view.getPlayer() == player) {
                    clearRetention();
                    view.setPlayer(null);
                }
            } finally {
                player.release();
            }
        }
    }

    @Override
    public void onPlaybackStateChanged(int state) {
        // ExoPlayer follows a fatal error with IDLE. Keep the failure visible until prepare or stop.
        if (!acceptsCallbacks()) return;
        if (state != player.getPlaybackState()) return;
        switch (state) {
            case Player.STATE_IDLE:
                if (phase == EnginePhase.PREPARING) return;
                pendingReady = false;
                phase = EnginePhase.IDLE;
                break;
            case Player.STATE_BUFFERING: phase = EnginePhase.BUFFERING; break;
            case Player.STATE_READY:
                if (!readyAtStartPosition()) return;
                if (pendingReady && player.getPlayWhenReady() && player.getPlaybackSuppressionReason() == Player.PLAYBACK_SUPPRESSION_REASON_NONE) return;
                pendingReady = false;
                phase = player.isPlaying() ? EnginePhase.READY : EnginePhase.PAUSED;
                break;
            case Player.STATE_ENDED:
                pendingStartSeek = false;
                pendingReady = false;
                phase = EnginePhase.ENDED;
                break;
            default: return;
        }
        emit(null);
    }

    @Override
    public void onIsPlayingChanged(boolean isPlaying) {
        if (!acceptsCallbacks() || player.isPlaying() != isPlaying) return;
        // A synchronous seek can change the play state before we publish it.
        if (!readyAtStartPosition() || player.isPlaying() != isPlaying) return;
        pendingReady = false;
        phase = isPlaying ? EnginePhase.READY : EnginePhase.PAUSED;
        emit(null);
    }

    @Override
    public void onRenderedFirstFrame() {
        if (!acceptsCallbacks()) return;
        if (awaitingFrame) {
            awaitingFrame = false;
            com.fongmi.android.tv.player.vod.PlaybackMetrics.firstFrame(System.nanoTime() - frameStart);
        }
        clearRetention();
        if (!pendingReady) return;
        if (!readyAtStartPosition() || !pendingReady) return;
        pendingReady = false;
        phase = player.isPlaying() ? EnginePhase.READY : EnginePhase.PAUSED;
        emit(null);
    }

    private boolean acceptsCallbacks() {
        return !released && sessionId > 0 && phase != EnginePhase.STOPPED
                && phase != EnginePhase.ERROR && phase != EnginePhase.ENDED;
    }

    @Override
    public void onMetadata(@NonNull Metadata metadata) {
        if (!acceptsCallbacks()) return;
        List<MediaChapter> parsed = ChapterDetector.parseExoChapters(metadata, Math.max(0L, player.getDuration()));
        if (parsed.isEmpty()) return;
        if (chapters.isEmpty()) {
            chapters = parsed;
            return;
        }
        List<MediaChapter> merged = new ArrayList<>(chapters);
        for (MediaChapter candidate : parsed) {
            boolean exists = false;
            for (MediaChapter existing : merged) {
                if (existing.getStartMs() == candidate.getStartMs() && existing.getTitle().equals(candidate.getTitle())) {
                    exists = true;
                    break;
                }
            }
            if (!exists) merged.add(candidate);
        }
        merged.sort((a, b) -> Long.compare(a.getStartMs(), b.getStartMs()));
        chapters = merged;
    }

    @Override
    public void onPlayerError(@NonNull PlaybackException error) {
        if (!acceptsCallbacks()) return;
        pendingReady = false;
        phase = EnginePhase.ERROR;
        emit(error);
    }

    private void emit(Throwable error) {
        if (listener == null || released) return;
        EngineSnapshot snapshot = snapshot();
        listener.onEngineEvent(error == null
                ? EngineEvent.state(sessionId, phase, snapshot.getPosition(), snapshot.getDuration())
                : EngineEvent.error(sessionId, error, snapshot.getPosition(), snapshot.getDuration()));
    }

    // READY, playing and first-frame callbacks can arrive in different orders.
    private boolean readyAtStartPosition() {
        if (!acceptsCallbacks() || player.getPlaybackState() != Player.STATE_READY) return false;
        if (!pendingStartSeek) return true;
        if (!startSeekCorrected && Math.abs(player.getCurrentPosition() - requestedStartPosition) > 2000) {
            long expected = sessionId;
            startSeekCorrected = true;
            player.seekTo(requestedStartPosition);
            // Keep the requested position available for recovery while the seek buffers.
            if (expected != sessionId || !acceptsCallbacks() || player.getPlaybackState() != Player.STATE_READY) return false;
        }
        pendingStartSeek = false;
        return true;
    }

    private void requireActive() {
        if (released) throw new IllegalStateException("engine is released");
    }
}
