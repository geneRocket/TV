package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.player.ChapterDetector;
import com.fongmi.android.tv.player.MediaChapter;
import java.util.Collections;
import java.util.List;
import java.util.function.Supplier;

/** Shared progress sampling and persistence boundary; the page supplies only its current history object. */
public final class VodHistorySession {
    private final VodPlaybackCoordinator coordinator;
    private final VodPlaybackFlow flow;
    private final VodHistoryController controller;
    private final Supplier<History> history;
    private final Supplier<List<MediaChapter>> chapters;
    public VodHistorySession(VodPlaybackCoordinator coordinator, VodPlaybackFlow flow,
                             VodHistoryController controller, Supplier<History> history) {
        this(coordinator, flow, controller, history, Collections::emptyList);
    }
    public VodHistorySession(VodPlaybackCoordinator coordinator, VodPlaybackFlow flow,
                             VodHistoryController controller, Supplier<History> history,
                             Supplier<List<MediaChapter>> chapters) {
        this.coordinator = coordinator;
        this.flow = flow;
        this.controller = controller;
        this.history = history;
        this.chapters = chapters == null ? Collections::emptyList : chapters;
        flow.setHandoff(this::save);
        flow.setSaveCompletion(this::save);
    }
    public boolean canCommit() { return history.get() != null && flow.canCommitHistory(); }

    public void sync(VodPlaybackState state, Flag flag, Episode episode) {
        if (!canCommit()) return;
        History current = history.get();
        controller.updateFields(current, state.getPosition(), state.getDuration());
        if (episode != null && flag != null) controller.commitEpisode(current, flag.getFlag(), episode, state);
    }

    private long savedPosition(VodPlaybackCheckpoint snapshot) {
        return flow.skippedEnding() && snapshot.getDuration() > 0 ? snapshot.getDuration() : snapshot.getPosition();
    }

    public void save() {
        VodPlaybackCheckpoint snapshot = coordinator.checkpoint();
        controller.saveNow(history.get(), canCommit(), savedPosition(snapshot), snapshot.getDuration());
    }
    public void tick(long now) {
        History current = history.get();
        VodPlaybackCheckpoint snapshot = coordinator.checkpoint();
        if (coordinator.confirmResume(snapshot.getDuration())) {
            snapshot = coordinator.checkpoint();
            VodEpisode episode = snapshot.getEpisode();
            if (episode != null && canCommit()) {
                VodPlaybackState state = coordinator.state();
                controller.commitEpisode(current, episode.getFlag(), Episode.create(episode.getName(), episode.getResolverUrl()),
                        new VodPlaybackState(state.getPhase(), episode, state.getEpisodeIndex(), snapshot.getPosition(), snapshot.getDuration(), null));
            }
        }
        coordinator.sampleStartup(snapshot);
        flow.monitor(snapshot);
        controller.saveTick(current, canCommit(), savedPosition(snapshot), snapshot.getDuration(), now);
        if (current != null) {
            long opening = current.getOpening();
            long ending = current.getEnding();
            // Saved values belong to the series. Ignore out-of-range markers for
            // this short episode only, without changing the user's settings.
            long duration = snapshot.getDuration();
            if (duration <= 0) return;
            if (opening > duration / 2) opening = 0;
            if (ending > duration / 2) ending = 0;
            if (opening == 0 || ending == 0) {
                List<MediaChapter> items = chapters.get();
                if (opening == 0) opening = ChapterDetector.openingAtPosition(items, snapshot.getPosition(), duration);
                if (ending == 0) ending = ChapterDetector.findEndingOffsetMs(items, duration);
            }
            flow.onPosition(snapshot.getPosition(), snapshot.getDuration(), opening, ending);
        }
    }
}
