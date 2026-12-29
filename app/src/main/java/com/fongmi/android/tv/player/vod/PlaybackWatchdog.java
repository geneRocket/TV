package com.fongmi.android.tv.player.vod;

/** One sample per UI clock tick. Only contiguous, intentional playback counts. */
final class PlaybackWatchdog {
    enum Action { NONE, PREPARE, RECOVER, RESUMED, STABLE }

    /** How long rebuffering may last when there is nothing else to switch to. */
    static final long PATIENT_BUFFERING_MS = 60000;

    private long last = -1, movingSince, stalledSince, position;
    private float speed;
    private boolean buffering, warming, fired, stable;

    void reset() {
        last = -1;
        warming = fired = stable = false;
    }

    Action sample(long now, VodPlaybackCheckpoint snapshot, boolean waiting) {
        return sample(now, snapshot, waiting, false);
    }

    Action sample(long now, VodPlaybackCheckpoint snapshot, boolean waiting, boolean patient) {
        long current = snapshot.getPosition();
        long duration = snapshot.getDuration();
        if (!snapshot.wantsPlayback() || (!waiting && (duration <= 0 || current >= duration - 2000))) {
            reset();
            return Action.NONE;
        }
        boolean discontinuity = last < 0 || now < last || now - last > 3500 || speed != snapshot.getSpeed()
                || current < position || current - position > 2000 + (now - last) * snapshot.getSpeed() * 2;
        boolean moved = current > position;
        last = now;
        speed = snapshot.getSpeed();
        position = current;
        if (discontinuity || waiting != buffering || (!waiting && moved)) {
            boolean resumed = warming && !waiting && moved;
            if (discontinuity || waiting || buffering || stalledSince + 2500 < now) {
                movingSince = now;
                stable = false;
            }
            buffering = waiting;
            stalledSince = now;
            if (resumed || discontinuity) warming = fired = false;
            if (resumed) return Action.RESUMED;
            if (!waiting && !stable && now - movingSince >= 15000) {
                stable = true;
                return Action.STABLE;
            }
            return Action.NONE;
        }
        long elapsed = now - stalledSince;
        if (!fired && elapsed >= (waiting ? patient ? PATIENT_BUFFERING_MS : 15000 : 10000)) {
            fired = true;
            return Action.RECOVER;
        }
        if (!warming && elapsed >= (waiting ? 8000 : 5000)) {
            warming = true;
            return Action.PREPARE;
        }
        return Action.NONE;
    }
}
