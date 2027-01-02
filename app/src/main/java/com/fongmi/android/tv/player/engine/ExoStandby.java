package com.fongmi.android.tv.player.engine;

import androidx.annotation.NonNull;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;

import com.fongmi.android.tv.utils.ThreadPools;

import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** One paused, surface-free candidate per engine. All operations run on the player looper. */
final class ExoStandby {
    private Candidate pending;

    private final class Candidate implements Player.Listener {
        final EngineRequest request;
        final ExoPlayer player;
        Consumer<Boolean> callback;

        Candidate(EngineRequest request, ExoPlayer player, Consumer<Boolean> callback) {
            this.request = request;
            this.player = player;
            this.callback = callback;
        }

        @Override public void onPlaybackStateChanged(int state) {
            if (state == Player.STATE_READY) finish(true);
            else if (state == Player.STATE_ENDED) finish(false);
        }

        @Override public void onPlayerError(@NonNull PlaybackException error) {
            if (error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED) {
                // Some chipsets only offer one hardware codec instance. Use the original path.
                if (pending != this) return;
                Consumer<Boolean> done = callback;
                clear();
                if (done != null) done.accept(true);
                return;
            }
            finish(false);
        }

        void finish(boolean ready) {
            if (pending != this) return;
            Consumer<Boolean> done = callback;
            callback = null;
            if (!ready) clear();
            if (done != null) done.accept(ready);
        }
    }

    void start(EngineRequest request, MediaItem media, Supplier<ExoPlayer> factory, Consumer<Boolean> done) {
        clear();
        ExoPlayer player;
        try {
            player = factory.get();
        } catch (RuntimeException | LinkageError error) {
            // A device without a second player must still support normal single-player switching.
            done.accept(true);
            return;
        }
        Candidate candidate = new Candidate(request, player, done);
        pending = candidate;
        try {
            player.setPlayWhenReady(false);
            player.addListener(candidate);
            player.setMediaItem(media, request.getStartPosition());
            player.prepare();
        } catch (RuntimeException | LinkageError error) {
            candidate.finish(false);
        }
    }

    ExoPlayer take(EngineRequest request) {
        Candidate candidate = pending;
        if (candidate == null) return null;
        EngineRequest expected = candidate.request;
        if (candidate.callback != null || candidate.player.getPlaybackState() != Player.STATE_READY
                || !expected.getUrl().equals(request.getUrl()) || !expected.getHeaders().equals(request.getHeaders())
                || !Objects.equals(expected.getFormat(), request.getFormat())
                || !expected.getSubtitles().equals(request.getSubtitles())
                || request.getDrm() != null || request.isForceLive()) {
            clear();
            return null;
        }
        pending = null;
        candidate.player.removeListener(candidate);
        return candidate.player;
    }

    void clear() {
        Candidate candidate = pending;
        pending = null;
        if (candidate == null) return;
        candidate.player.removeListener(candidate);
        release(candidate.player);
    }

    static void release(ExoPlayer player) {
        try { player.release(); }
        catch (RuntimeException error) { ThreadPools.log(error, "Exo standby release failed."); }
    }
}
