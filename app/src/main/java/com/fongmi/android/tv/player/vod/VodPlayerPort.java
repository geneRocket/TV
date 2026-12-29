package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.bean.Sub;
import com.fongmi.android.tv.event.ErrorEvent;
import com.fongmi.android.tv.player.PlaybackController;

/** Shared platform effects. Pages implement presentation and navigation, never engine replacement ordering. */
public abstract class VodPlayerPort implements VodPlaybackFlow.Port {
    private final PlaybackController players;
    private final VodSessionAdapter adapter;
    protected VodPlayerPort(PlaybackController players, VodSessionAdapter adapter) {
        this.players = players;
        this.adapter = adapter;
    }
    @Override public boolean offline() {
        String url = players.getUrl();
        if (!url.isEmpty() && !url.startsWith("http://") && !url.startsWith("https://")) return false;
        try {
            android.net.ConnectivityManager manager = (android.net.ConnectivityManager)
                    com.fongmi.android.tv.App.get().getSystemService(android.content.Context.CONNECTIVITY_SERVICE);
            if (manager == null) return false;
            android.net.NetworkInfo network = manager.getActiveNetworkInfo();
            return network == null || !network.isConnectedOrConnecting();
        } catch (SecurityException unavailable) {
            return false;
        }
    }

    @Override public boolean isCurrent() { return players.isCurrent(); }
    @Override public boolean isEmpty() { return players.isEmpty(); }
    @Override public float speed() { return players.getSpeed(); }
    @Override public void recordError(ErrorEvent event, Throwable cause) { players.recordError(event, cause); }
    @Override public boolean errorAlreadyReported(Throwable error) {
        return error != null && players.session().state().getError() == error;
    }
    @Override public boolean selectSubtitle(Sub subtitle) { return players.selectSubtitle(subtitle); }
    @Override public void attachSubtitleSession() { adapter.ensureSubtitleSession(); }
    @Override public void selectPlayer(int player) { adapter.selectPlayer(player); }
    @Override public void toggleDecode(boolean persist) { adapter.decode(persist); }
    @Override public void nextPlayer() { adapter.nextPlayer(); }
    @Override public void clearForNewEpisode() { players.clear(); }
}
