package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.bean.Danmaku;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.bean.Sub;
import com.fongmi.android.tv.player.PlaybackController;

/** Carries active playback preferences across cross-site source switches. */
public final class SourceSwitchCarryOver {

    private final float speed;
    private final int scale;
    private final long opening;
    private final long ending;
    private final Sub sub;
    private final long subtitleDelayMs;
    private final Danmaku danmaku;

    private SourceSwitchCarryOver(float speed, int scale, long opening, long ending,
                                  Sub sub, long subtitleDelayMs, Danmaku danmaku) {
        this.speed = speed;
        this.scale = scale;
        this.opening = opening;
        this.ending = ending;
        this.sub = sub;
        this.subtitleDelayMs = subtitleDelayMs;
        this.danmaku = danmaku;
    }

    public static SourceSwitchCarryOver capture(History history, PlaybackController players) {
        float speed = players != null && players.getSpeed() > 0 ? players.getSpeed()
                : (history != null && history.getSpeed() > 0 ? history.getSpeed() : 1f);
        int scale = history != null ? history.getScale() : -1;
        long opening = history != null ? history.getOpening() : 0L;
        long ending = history != null ? history.getEnding() : 0L;
        Sub sub = players != null ? players.getSub() : null;
        long subtitleDelayMs = players != null ? players.getSubtitleDelay() : 0L;
        Danmaku danmaku = players != null ? players.getDanmaku() : null;
        return new SourceSwitchCarryOver(speed, scale, opening, ending, sub, subtitleDelayMs, danmaku);
    }

    public void applyToHistory(History target) {
        if (target == null) return;
        if (speed > 0) target.setSpeed(speed);
        if (scale >= 0) target.setScale(scale);
        if (opening > 0 && target.getOpening() == 0) target.setOpening(opening);
        if (ending > 0 && target.getEnding() == 0) target.setEnding(ending);
    }

    public void applyToPlayer(PlaybackController players) {
        if (players == null) return;
        if (sub != null) players.selectSubtitle(sub);
        if (subtitleDelayMs != 0 && players.supportsSubtitleDelay()) {
            players.addSubtitleDelay(subtitleDelayMs - players.getSubtitleDelay());
        }
        if (danmaku != null) players.setDanmaku(danmaku);
    }

    /** A one-shot restore for engines that reset subtitle timing during prepare. */
    public static final class PendingSubtitleDelay {
        private String target;
        private long delayMs;

        public void prepare(SourceSwitchCarryOver source, String site, String flag, String episode) {
            delayMs = source == null ? 0 : source.getSubtitleDelayMs();
            target = delayMs == 0 ? null : VodEpisode.resumeIdentity(site, flag, episode);
        }

        public void restore(VodPlaybackState state, PlaybackController players) {
            if (target == null) return;
            if (state.getPhase() != VodPlaybackPhase.READY && state.getPhase() != VodPlaybackPhase.PAUSED) return;
            boolean matches = state.getEpisode() != null && target.equals(state.getEpisode().getIdentity());
            target = null;
            if (matches && players.supportsSubtitleDelay()) {
                players.addSubtitleDelay(delayMs - players.getSubtitleDelay());
            }
        }
    }

    public float getSpeed() { return speed; }
    public int getScale() { return scale; }
    public long getOpening() { return opening; }
    public long getEnding() { return ending; }
    public Sub getSub() { return sub; }
    public long getSubtitleDelayMs() { return subtitleDelayMs; }
    public Danmaku getDanmaku() { return danmaku; }
}
