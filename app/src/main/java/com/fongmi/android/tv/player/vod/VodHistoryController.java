package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.Setting;
import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.repository.HistoryRepository;

import java.util.Objects;
import java.util.function.LongSupplier;

/** Owns VOD history mutation and throttled persistence rules. */
public final class VodHistoryController {

    private static final long SAVE_INTERVAL_MS = 3000;

    private long lastSaveAt;
    private long lastSavedPosition = -1;
    private long lastSavedDuration = -1;
    private boolean mutatedDuringLoad;
    private final Persistence persistence;
    private final LongSupplier clock;

    public interface Persistence {
        boolean enabled();
        void save(History snapshot, boolean async);
    }

    public VodHistoryController() {
        this(new Persistence() {
            @Override public boolean enabled() { return !Setting.isIncognito(); }
            @Override public void save(History snapshot, boolean async) {
                if (async) HistoryRepository.get().saveAsync(snapshot);
                else HistoryRepository.get().save(snapshot);
            }
        }, System::currentTimeMillis);
    }

    public VodHistoryController(Persistence persistence, LongSupplier clock) {
        this.persistence = persistence;
        this.clock = clock;
    }

    public void beginLoad() {
        mutatedDuringLoad = false;
        lastSaveAt = 0;
        lastSavedPosition = lastSavedDuration = -1;
    }

    public History applyLoaded(History current, History loaded) {
        return mutatedDuringLoad ? current : loaded;
    }

    public boolean shouldCommit(VodPlaybackPhase phase) {
        return VodHistoryPolicy.acceptsPhase(phase);
    }

    public void updateFields(History history, long position, long duration) {
        if (history == null) return;
        if (position >= 0) history.setPosition(position);
        if (duration > 0) history.setDuration(duration);
    }

    public boolean updateProgress(History history, boolean canCommit, long position, long duration) {
        if (history == null || !canCommit || position < 0) return false;
        updateFields(history, position, duration);
        return true;
    }

    public void saveSnapshot(History history) {
        saveSnapshot(history, true);
    }

    public void saveSnapshot(History history, boolean async) {
        if (history == null || !persistence.enabled()) return;
        mutatedDuringLoad = true;
        lastSavedPosition = history.getPosition();
        lastSavedDuration = history.getDuration();
        persistence.save(history.copy(), async);
    }

    public boolean saveNow(History history, boolean canCommit, long position, long duration) {
        if (history == null || !persistence.enabled()) return false;
        if (!updateProgress(history, canCommit, position, duration)) return false;
        markChanged(history, clock.getAsLong());
        saveSnapshot(history, true);
        return true;
    }

    public boolean saveTick(History history, boolean canCommit, long position, long duration, long now) {
        if (!persistence.enabled()) return false;
        if (!updateProgress(history, canCommit, position, duration)) return false;
        if (history.getPosition() == lastSavedPosition && history.getDuration() == lastSavedDuration) return false;
        if (now >= lastSaveAt && now - lastSaveAt < SAVE_INTERVAL_MS) return false;
        markChanged(history, now);
        saveSnapshot(history);
        return true;
    }

    public boolean commitEpisode(History history, String flag, Episode episode, VodPlaybackState state) {
        if (history == null || !persistence.enabled() || episode == null || state == null || (Objects.equals(history.getEpisodeUrl(), episode.getUrl())
                && Objects.equals(history.getVodFlag(), flag)
                && Objects.equals(history.getVodRemarks(), episode.getName()))) return false;
        history.setEpisodeUrl(episode.getUrl());
        history.setVodRemarks(episode.getName());
        history.setVodFlag(flag);
        history.setPosition(state.getPosition());
        history.setDuration(state.getDuration());
        markChanged(history, clock.getAsLong());
        saveSnapshot(history);
        return true;
    }

    private void markChanged(History history, long now) {
        if (history == null) return;
        // A seek to zero must be newer than an earlier save in the same clock tick,
        // or storage treats it as a duration-only update. Do not propagate a bad device clock.
        long previous = history.getCreateTime();
        history.setCreateTime(previous >= now && previous - now < SAVE_INTERVAL_MS ? previous + 1 : now);
        lastSaveAt = now;
    }
}
