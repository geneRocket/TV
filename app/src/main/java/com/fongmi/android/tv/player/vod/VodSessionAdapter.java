package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.bean.Drm;
import com.fongmi.android.tv.player.PlaybackController;
import com.fongmi.android.tv.player.PlayerType;
import com.fongmi.android.tv.player.session.SwitchablePlayerSession;

/** Low-level engine replacement shared by both pages; never prepares media itself. */
public final class VodSessionAdapter {
    private final PlaybackController players;
    private final SwitchablePlayerSession session;
    private final Runnable initialize;
    private final Runnable changed;

    public VodSessionAdapter(PlaybackController players, SwitchablePlayerSession session, Runnable initialize, Runnable changed) {
        this.players = players;
        this.session = session;
        this.initialize = initialize;
        this.changed = changed;
    }

    public void attach() { session.replace(players.session()); }
    private void replaceEngine(Runnable change) {
        session.replaceEngine(() -> {
            change.run();
            return players.session();
        });
    }

    public void attachPlayer(int type) { replaceEngine(() -> players.setPlayer(type)); }
    public void selectPlayer(int type) { attachPlayer(type); changed.run(); }
    public void nextPlayer() { replaceEngine(players::nextPlayer); changed.run(); }
    public void decode(boolean persist) { players.toggleDecode(persist); replaceEngine(initialize); changed.run(); }
    public void ensureSubtitleSession() { if (players.isIjk()) selectPlayer(PlayerType.EXO); }
    public void ensureCompatible(Drm drm) { if (drm != null && !players.isExo()) selectPlayer(PlayerType.EXO); }
}
