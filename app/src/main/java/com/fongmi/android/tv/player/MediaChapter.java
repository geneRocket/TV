package com.fongmi.android.tv.player;

/** Represents a media chapter boundary with title and millisecond range. */
public final class MediaChapter {

    private final String title;
    private final long startMs;
    private final long endMs;

    public MediaChapter(String title, long startMs, long endMs) {
        this.title = title == null ? "" : title;
        this.startMs = Math.max(0L, startMs);
        this.endMs = Math.max(this.startMs, endMs);
    }

    public String getTitle() {
        return title;
    }

    public long getStartMs() {
        return startMs;
    }

    public long getEndMs() {
        return endMs;
    }
}
