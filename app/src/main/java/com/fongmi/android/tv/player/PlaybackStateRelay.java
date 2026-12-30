package com.fongmi.android.tv.player;

import com.fongmi.android.tv.player.session.PlaybackObserver;
import com.fongmi.android.tv.player.session.PlaybackPhase;
import com.fongmi.android.tv.player.session.PlaybackState;
import com.fongmi.android.tv.player.session.PlayerSession;
import com.fongmi.android.tv.player.session.Subscription;
import com.fongmi.android.tv.utils.ThreadPools;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.Supplier;

/** Delivers state changes only while the same player session still owns the snapshot. */
final class PlaybackStateRelay {
    private final Supplier<PlayerSession> session;
    private final Set<PlaybackObserver> observers = new LinkedHashSet<>();
    private PlaybackPhase phase = PlaybackPhase.IDLE;

    PlaybackStateRelay(Supplier<PlayerSession> session) {
        this.session = session;
    }

    boolean isCurrent(PlaybackState state) {
        PlayerSession active = session.get();
        return active != null && active.state() == state;
    }

    Subscription observe(PlaybackObserver observer) {
        if (observer == null) throw new IllegalArgumentException("observer must not be null");
        observers.add(observer);
        PlayerSession active = session.get();
        notifyObserver(observer, active == null ? PlaybackState.IDLE : active.state());
        return () -> observers.remove(observer);
    }

    private void notifyObserver(PlaybackObserver observer, PlaybackState state) {
        try {
            observer.onPlaybackState(state);
        } catch (RuntimeException error) {
            ThreadPools.log(error, "Playback observer failed.");
        }
    }

    boolean publish(PlaybackState state) {
        // Observers may synchronously load a new episode or replace the engine.
        for (PlaybackObserver observer : new LinkedHashSet<>(observers)) {
            if (!isCurrent(state)) return false;
            notifyObserver(observer, state);
        }
        if (!isCurrent(state)) return false;
        if (state.getPhase() != PlaybackPhase.RELEASED) phase = state.getPhase();
        return true;
    }

    boolean isBuffering() { return phase == PlaybackPhase.BUFFERING || phase == PlaybackPhase.PREPARING; }

    boolean isReady() { return phase == PlaybackPhase.READY || phase == PlaybackPhase.PAUSED; }

    void stopped() { phase = PlaybackPhase.STOPPED; }

    void clear() { observers.clear(); }
}
