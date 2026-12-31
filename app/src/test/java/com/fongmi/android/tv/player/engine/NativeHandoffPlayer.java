package com.fongmi.android.tv.player.engine;

import com.fongmi.android.tv.bean.Track;
import com.fongmi.android.tv.player.PlayerType;

/** Stand-in for the native surface. Exercises MPV property conversion and the IJK prepared callback. */
public final class NativeHandoffPlayer implements PlayerEngine {
    private final MpvProperties mpv;
    private IjkInitialSeekTest.Fixture ijk;
    private EngineRequest request;
    private float speed = 1;
    private EnginePhase phase = EnginePhase.IDLE;
    public Track selected;

    public NativeHandoffPlayer(int type) {
        if (type != PlayerType.MPV && type != PlayerType.IJK) throw new IllegalArgumentException();
        mpv = type == PlayerType.MPV ? new MpvProperties() : null;
    }

    @Override public void prepare(EngineRequest item, Listener listener) {
        request = item;
        if (mpv != null) {
            mpv.reset(item.getStartPosition());
            mpv.started = true;
            mpv.setDouble("time-pos", item.getStartPosition() / 1000.0);
            phase = mpv.phase(item.isPlayWhenReady());
        } else {
            try {
                ijk = new IjkInitialSeekTest.Fixture(item.isPlayWhenReady(), item.getStartPosition());
                ijk.prepared();
                phase = ijk.engine.snapshot().getPhase();
            } catch (Exception failure) { throw new AssertionError(failure); }
        }
        listener.onEngineEvent(EngineEvent.state(item.getSessionId(), phase, snapshot().getPosition(), 100000));
    }

    @Override public EngineSnapshot snapshot() {
        if (request == null) return EngineSnapshot.EMPTY;
        long position = mpv != null ? mpv.position : ijk.engine.snapshot().getPosition();
        return new EngineSnapshot(request.getSessionId(), phase, position, 100000, position,
                phase == EnginePhase.READY, mpv != null ? speed : ijk.engine.snapshot().getSpeed(), 0, 0);
    }

    @Override public void setSpeed(float value) {
        speed = value;
        if (ijk != null) ijk.engine.setSpeed(value);
    }
    @Override public void setTrack(Track track) { selected = track; }
    @Override public void play() { phase = EnginePhase.READY; }
    @Override public void pause() { phase = EnginePhase.PAUSED; }
    @Override public void seekTo(long value) { if (mpv != null) mpv.seek(value); else ijk.position = value; }
    @Override public void stop() { phase = EnginePhase.STOPPED; }
    @Override public void release() { phase = EnginePhase.RELEASED; }
}
