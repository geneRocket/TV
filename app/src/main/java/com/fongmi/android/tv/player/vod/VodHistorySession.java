package com.fongmi.android.tv.player.vod;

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
    }
    public boolean canCommit() { return history.get() != null && flow.canCommitHistory(); }
    public void save() {
        VodPlaybackCheckpoint snapshot = coordinator.checkpoint();
        controller.saveNow(history.get(), canCommit(), snapshot.getPosition(), snapshot.getDuration());
    }
    public void tick(long now) {
        History current = history.get();
        VodPlaybackCheckpoint snapshot = coordinator.checkpoint();
        controller.saveTick(current, canCommit(), snapshot.getPosition(), snapshot.getDuration(), now);
        if (current != null) {
            long opening = current.getOpening();
            long ending = current.getEnding();
            if (opening == 0 || ending == 0) {
                List<MediaChapter> items = chapters.get();
                if (opening == 0) opening = ChapterDetector.findOpeningEndMs(items);
                if (ending == 0) ending = ChapterDetector.findEndingOffsetMs(items, snapshot.getDuration());
            }
            flow.onPosition(snapshot.getPosition(), snapshot.getDuration(), opening, ending);
        }
    }
}
