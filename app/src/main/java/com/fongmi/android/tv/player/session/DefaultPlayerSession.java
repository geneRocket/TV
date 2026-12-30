package com.fongmi.android.tv.player.session;

import com.fongmi.android.tv.player.engine.EngineEvent;
import com.fongmi.android.tv.player.engine.EnginePhase;
import com.fongmi.android.tv.player.engine.EngineRequest;
import com.fongmi.android.tv.player.engine.EngineSnapshot;
import com.fongmi.android.tv.player.engine.PlayerEngine;
import com.fongmi.android.tv.utils.ThreadPools;

import java.util.LinkedHashSet;
import java.util.Set;

public final class DefaultPlayerSession implements PlayerSession, PlayerEngine.Listener {

    private final Set<PlaybackObserver> observers = new LinkedHashSet<>();
    private final PlayerEngine engine;
    private PlaybackState state = PlaybackState.IDLE;
    private long nextSessionId;
    private boolean released;
    private boolean acceptingEvents;
    private EngineSnapshot releasedSnapshot;

    public DefaultPlayerSession(PlayerEngine engine) {
        if (engine == null) throw new IllegalArgumentException("engine must not be null");
        this.engine = engine;
    }

    @Override
    public synchronized long prepare(PlaybackItem item) {
        return prepare(item, false);
    }

    @Override public synchronized long replaceMedia(PlaybackItem item) {
        return prepare(item, true);
    }

    private long prepare(PlaybackItem item, boolean replace) {
        requireActive();
        if (item == null) throw new IllegalArgumentException("item must not be null");
        long sessionId = ++nextSessionId;
        acceptingEvents = true;
        publish(new PlaybackState(sessionId, PlaybackPhase.PREPARING, item, item.getStartPosition(), -1, null));
        if (released || !acceptingEvents || state.getSessionId() != sessionId) return sessionId;
        try {
            EngineRequest request = new EngineRequest(sessionId, item.getUrl(), item.getHeaders(), item.getFormat(), item.getDrm(), item.getSubtitles(), item.getStartPosition(), item.isForceLive(), item.isPlayWhenReady());
            if (replace) engine.replaceMedia(request, this);
            else engine.prepare(request, this);
        } catch (RuntimeException error) {
            if (!released && acceptingEvents && state.getSessionId() == sessionId) {
                publish(new PlaybackState(sessionId, PlaybackPhase.ERROR, item, item.getStartPosition(), -1, error));
            }
            throw error;
        }
        return sessionId;
    }

    @Override
    public synchronized void play() {
        requireActive();
        engine.play();
    }

    @Override
    public synchronized void pause() {
        requireActive();
        engine.pause();
    }

    @Override
    public synchronized void seekTo(long position) {
        requireActive();
        if (!acceptingEvents) return;
        long target = Math.max(position, 0);
        long sessionId = state.getSessionId();
        engine.seekTo(target);
        if (released || !acceptingEvents || state.getSessionId() != sessionId) return;
        publish(new PlaybackState(state.getSessionId(), state.getPhase(), state.getItem(), target, state.getDuration(), state.getError()));
    }

    @Override
    public synchronized void setSpeed(float speed) {
        requireActive();
        engine.setSpeed(speed);
    }

    @Override
    public synchronized void setTrack(com.fongmi.android.tv.bean.Track track) {
        requireActive();
        engine.setTrack(track);
    }

    @Override
    public synchronized EngineSnapshot snapshot() {
        return releasedSnapshot == null ? engine.snapshot() : releasedSnapshot;
    }

    @Override
    public synchronized void stop() {
        if (released) return;
        acceptingEvents = false;
        long sessionId = state.getSessionId();
        try {
            engine.stop();
        } catch (RuntimeException error) {
            ThreadPools.log(error, "Player engine stop failed.");
        }
        if (!released && state.getSessionId() == sessionId && state.getPhase() != PlaybackPhase.STOPPED) {
            publish(new PlaybackState(state.getSessionId(), PlaybackPhase.STOPPED, state.getItem(), state.getPosition(), state.getDuration(), null));
        }
    }

    @Override
    public synchronized PlaybackState state() {
        return state;
    }

    @Override
    public synchronized Subscription observe(PlaybackObserver observer) {
        requireActive();
        if (observer == null) throw new IllegalArgumentException("observer must not be null");
        observers.add(observer);
        try {
            observer.onPlaybackState(state);
        } catch (RuntimeException ignored) {
        }
        return () -> removeObserver(observer);
    }

    private synchronized void removeObserver(PlaybackObserver observer) {
        observers.remove(observer);
    }

    @Override
    public synchronized void release() {
        if (released) return;
        released = true;
        long position = state.getPosition();
        long duration = state.getDuration();
        float speed = 1;
        // A new playback owner (e.g. cast) can release us between state callbacks.
        // Capture live progress before engine.release() stops and clears it.
        try {
            EngineSnapshot snapshot = engine.snapshot();
            if (acceptingEvents && state.getItem() != null && snapshot != null
                    && snapshot.getSessionId() == state.getSessionId()) {
                if (snapshot.getPosition() >= 0) position = snapshot.getPosition();
                if (snapshot.getDuration() >= 0) duration = snapshot.getDuration();
                speed = snapshot.getSpeed();
            }
        } catch (RuntimeException error) {
            ThreadPools.log(error, "Player progress capture before release failed.");
        }
        releasedSnapshot = new EngineSnapshot(state.getSessionId(), EnginePhase.RELEASED,
                position, duration, position, false, speed, 0, 0);
        try {
            engine.release();
        } catch (RuntimeException error) {
            ThreadPools.log(error, "Player engine release failed.");
        }
        state = new PlaybackState(state.getSessionId(), PlaybackPhase.RELEASED, state.getItem(), position, duration, null);
        for (PlaybackObserver observer : snapshotObservers()) {
            try {
                observer.onPlaybackState(state);
            } catch (RuntimeException ignored) {
            }
        }
        observers.clear();
    }

    @Override
    public synchronized void onEngineEvent(EngineEvent event) {
        if (released || !acceptingEvents || event == null || event.getSessionId() != state.getSessionId()) return;
        PlaybackPhase phase = map(event.getPhase());
        if (phase == state.getPhase() && event.getPosition() == state.getPosition()
                && event.getDuration() == state.getDuration() && event.getError() == state.getError()) return;
        publish(new PlaybackState(event.getSessionId(), phase, state.getItem(), event.getPosition(), event.getDuration(), event.getError()));
    }

    private PlaybackPhase map(EnginePhase phase) {
        switch (phase) {
            case IDLE: return PlaybackPhase.IDLE;
            case PREPARING: return PlaybackPhase.PREPARING;
            case BUFFERING: return PlaybackPhase.BUFFERING;
            case READY: return PlaybackPhase.READY;
            case PAUSED: return PlaybackPhase.PAUSED;
            case ENDED: return PlaybackPhase.ENDED;
            case ERROR: return PlaybackPhase.ERROR;
            case STOPPED: return PlaybackPhase.STOPPED;
            case RELEASED: return PlaybackPhase.RELEASED;
            default: throw new IllegalStateException("Unsupported engine phase: " + phase);
        }
    }

    private void publish(PlaybackState next) {
        // Close the attempt before notifying observers: a callback may prepare another item.
        switch (next.getPhase()) {
            case ERROR:
            case ENDED:
            case STOPPED:
            case RELEASED:
                acceptingEvents = false;
                break;
            default: break;
        }
        state = next;
        for (PlaybackObserver observer : snapshotObservers()) {
            if (state != next) break;
            try {
                observer.onPlaybackState(next);
            } catch (RuntimeException ignored) {
                // State publication is authoritative; one UI observer cannot break the engine callback.
            }
        }
    }

    private Set<PlaybackObserver> snapshotObservers() {
        return new LinkedHashSet<>(observers);
    }

    private void requireActive() {
        if (released) throw new IllegalStateException("session is released");
    }
}
