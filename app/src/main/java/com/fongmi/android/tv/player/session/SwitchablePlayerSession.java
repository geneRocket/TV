package com.fongmi.android.tv.player.session;

import com.fongmi.android.tv.bean.Track;
import com.fongmi.android.tv.player.engine.EnginePhase;
import com.fongmi.android.tv.player.engine.EngineSnapshot;
import com.fongmi.android.tv.utils.ThreadPools;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.Supplier;

/** Stable session identity whose externally owned delegate can be replaced for player/decode changes. */
public final class SwitchablePlayerSession implements PlayerSession {

    private final Set<PlaybackObserver> observers = new LinkedHashSet<>();
    private PlayerSession delegate;
    private PlayerSession replacing;
    private Subscription delegateSubscription;
    private PlaybackState state = PlaybackState.IDLE;
    private boolean released;
    private EngineSnapshot releasedSnapshot;

    public SwitchablePlayerSession(PlayerSession delegate) { replace(delegate); }

    /** The host releases its old engine synchronously before returning the new session. */
    public synchronized void replaceEngine(Supplier<PlayerSession> create) {
        requireActive();
        PlayerSession previous = delegate;
        replacing = previous;
        try {
            replace(create.get());
        } finally {
            replacing = null;
            // A failed replacement must not hide the loss of the old engine.
            if (!released && delegate == previous && previous.state().getPhase() == PlaybackPhase.RELEASED) {
                accept(previous, previous.state());
            }
        }
    }

    public synchronized void replace(PlayerSession next) {
        if (released) throw new IllegalStateException("session is released");
        if (next == null) throw new IllegalArgumentException("delegate must not be null");
        if (next == delegate) return;
        PlayerSession previous = delegate;
        Subscription previousSubscription = delegateSubscription;
        PlaybackState[] initial = new PlaybackState[1];
        boolean[] installed = {false};
        Subscription nextSubscription;
        try {
            nextSubscription = next.observe(value -> {
                synchronized (SwitchablePlayerSession.this) {
                    if (!installed[0]) {
                        initial[0] = value;
                        return;
                    }
                    accept(next, value);
                }
            });
            if (nextSubscription == null) throw new IllegalStateException("delegate returned no subscription");
        } catch (RuntimeException error) {
            releaseDelegate(next);
            throw error;
        }
        if (previousSubscription != null) {
            try {
                previousSubscription.cancel();
            } catch (RuntimeException error) {
                ThreadPools.log(error, "Previous player session subscription cancel failed.");
            }
        }
        delegate = next;
        delegateSubscription = nextSubscription;
        installed[0] = true;
        accept(next, initial[0]);
        releaseDelegate(previous);
    }

    @Override public synchronized long replaceMedia(PlaybackItem item) { requireActive(); return delegate.replaceMedia(item); }
    @Override public synchronized long prepare(PlaybackItem item) { requireActive(); return delegate.prepare(item); }
    @Override public synchronized void play() { requireActive(); delegate.play(); }
    @Override public synchronized void pause() { requireActive(); delegate.pause(); }
    @Override public synchronized void seekTo(long position) { requireActive(); delegate.seekTo(position); }
    @Override public synchronized void setSpeed(float speed) { requireActive(); delegate.setSpeed(speed); }
    @Override public synchronized void setTrack(Track track) { requireActive(); delegate.setTrack(track); }
    @Override public synchronized EngineSnapshot snapshot() {
        return released ? releasedSnapshot : delegate.snapshot();
    }
    @Override public synchronized void stop() { if (!released) delegate.stop(); }
    @Override public synchronized PlaybackState state() { return state; }

    @Override public synchronized Subscription observe(PlaybackObserver observer) {
        requireActive();
        if (observer == null) throw new IllegalArgumentException("observer must not be null");
        observers.add(observer);
        try {
            observer.onPlaybackState(state);
        } catch (RuntimeException ignored) {
        }
        return () -> remove(observer);
    }

    private synchronized void remove(PlaybackObserver observer) { observers.remove(observer); }
    private void accept(PlayerSession source, PlaybackState value) {
        if (source != delegate || value == null) return;
        if (source == replacing && value.getPhase() == PlaybackPhase.RELEASED) return;
        // A freshly created engine always emits an empty IDLE snapshot. The
        // wrapper has stable identity, so replacement must not flicker to idle.
        if (value.getPhase() == PlaybackPhase.IDLE && value.getItem() == null) return;
        publish(value);
    }

    private synchronized void publish(PlaybackState next) {
        if (released || next == null) return;
        state = next;
        for (PlaybackObserver observer : new LinkedHashSet<>(observers)) {
            if (state != next) break;
            try {
                observer.onPlaybackState(next);
            } catch (RuntimeException ignored) {
                // One presentation observer must not interrupt state propagation.
            }
        }
    }

    @Override public synchronized void release() {
        if (released) return;
        released = true;
        try {
            if (delegateSubscription != null) delegateSubscription.cancel();
        } catch (RuntimeException error) {
            ThreadPools.log(error, "Player session subscription cancel failed.");
        }
        releasedSnapshot = captureFinalSnapshot();
        releaseDelegate(delegate);
        state = new PlaybackState(state.getSessionId(), PlaybackPhase.RELEASED, state.getItem(),
                releasedSnapshot.getPosition(), releasedSnapshot.getDuration(), null);
        for (PlaybackObserver observer : new LinkedHashSet<>(observers)) {
            try {
                observer.onPlaybackState(state);
            } catch (RuntimeException ignored) {
            }
        }
        observers.clear();
    }

    private EngineSnapshot captureFinalSnapshot() {
        long position = state.getPosition();
        long duration = state.getDuration();
        float speed = 1f;
        try {
            // During replacement the wrapper may still display the previous delegate's item.
            if (state.getItem() != null && delegate.state().getItem() == state.getItem()
                    && state.getPhase() != PlaybackPhase.STOPPED && state.getPhase() != PlaybackPhase.ERROR
                    && state.getPhase() != PlaybackPhase.ENDED) {
                EngineSnapshot current = delegate.snapshot();
                if (current != null && current.getSessionId() == state.getSessionId()) {
                    if (current.getPosition() >= 0) position = current.getPosition();
                    if (current.getDuration() >= 0) duration = current.getDuration();
                    speed = current.getSpeed();
                }
            }
        } catch (RuntimeException error) {
            ThreadPools.log(error, "Using last known progress for playback handoff.");
        }
        return new EngineSnapshot(state.getSessionId(), EnginePhase.RELEASED, position, duration,
                position, false, speed, 0, 0);
    }

    private void releaseDelegate(PlayerSession target) {
        if (target == null) return;
        try {
            target.release();
        } catch (RuntimeException error) {
            ThreadPools.log(error, "Player session release failed.");
        }
    }

    private void requireActive() {
        if (released) throw new IllegalStateException("session is released");
    }
}
