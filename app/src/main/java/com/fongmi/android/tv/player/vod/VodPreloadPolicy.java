package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.player.session.PlaybackItem;

import java.net.URI;

/** Speculative work has lower priority than playback, recovery and user selections. */
public final class VodPreloadPolicy {
    private long generation = -1;
    private long since;
    private boolean attempted;

    public boolean shouldStart(long id, long now, long position, long duration, long buffered, boolean playing) {
        if (generation != id) {
            generation = id;
            since = now;
            attempted = false;
        }
        if (!playing) since = now;
        long remaining = duration - position;
        if (!playing || attempted || now - since < 15000 || position < 0 || duration <= 0
                || remaining > 90000 || remaining < 3000 || buffered - position < Math.min(10000, remaining)) return false;
        attempted = true;
        return true;
    }

    public static boolean supports(PlaybackItem item) {
        if (item == null || item.getDrm() != null || item.isForceLive()) return false;
        return remoteHttp(item.getUrl());
    }

    public static boolean remoteHttp(String url) {
        try {
            URI uri = URI.create(url);
            String host = uri.getHost();
            return ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    && host != null && !host.startsWith("127.") && !host.equalsIgnoreCase("localhost")
                    && !host.equals("[::1]") && !host.equals("0.0.0.0");
        } catch (IllegalArgumentException ignored) { return false; }
    }
}
