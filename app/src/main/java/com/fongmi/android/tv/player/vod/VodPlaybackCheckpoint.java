package com.fongmi.android.tv.player.vod;

/** Immutable playback handoff payload; user pause is independent of temporary playback permission. */
public final class VodPlaybackCheckpoint {
    private final VodEpisode episode;
    private final long position, duration, renderedFrames;
    private final float speed;
    private final boolean wantsPlayback;
    public VodPlaybackCheckpoint(VodEpisode episode, long position, long duration, float speed, boolean wantsPlayback) {
        this(episode, position, duration, speed, wantsPlayback, -1);
    }

    VodPlaybackCheckpoint(VodEpisode episode, long position, long duration, float speed, boolean wantsPlayback, long renderedFrames) {
        this.renderedFrames = renderedFrames;
        this.episode = episode;
        this.position = Math.max(0, position);
        this.duration = duration;
        this.speed = Float.isFinite(speed) && speed > 0 ? speed : 1;
        this.wantsPlayback = wantsPlayback;
    }
    public VodEpisode getEpisode() { return episode; }
    public long getPosition() { return position; }
    public long getDuration() { return duration; }
    long getRenderedFrames() { return renderedFrames; }
    public float getSpeed() { return speed; }
    public boolean wantsPlayback() { return wantsPlayback; }
}
