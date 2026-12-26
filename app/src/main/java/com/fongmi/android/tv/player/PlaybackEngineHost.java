package com.fongmi.android.tv.player;

import android.view.View;
import android.view.ViewGroup;
import android.view.SurfaceView;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.ui.PlayerView;
import com.fongmi.android.tv.Setting;
import com.fongmi.android.tv.player.engine.ExoPlayerEngine;
import com.fongmi.android.tv.player.engine.IjkPlayerEngine;
import com.fongmi.android.tv.player.engine.MpvPlayerEngine;
import com.fongmi.android.tv.player.engine.PlayerEngine;
import com.fongmi.android.tv.player.session.DefaultPlayerSession;
import com.fongmi.android.tv.player.session.PlaybackObserver;
import com.fongmi.android.tv.player.session.PlayerSession;
import com.fongmi.android.tv.player.session.Subscription;
import com.fongmi.android.tv.utils.ThreadPools;
import tv.danmaku.ijk.media.player.ui.IjkVideoView;

/** Owns native engine, delegate session and their attachment lifetime as one unit. */
public final class PlaybackEngineHost implements AutoCloseable {
    private PlayerEngine engine;
    private PlayerSession session;
    private Subscription subscription;
    private PlayerView exo;
    private IjkVideoView ijk;
    private SurfaceView mpv;
    private int type, decode;
    private boolean closed;
    public PlaybackEngineHost() {}
    public PlaybackEngineHost(PlayerSession session) { this.session = session; }
    public void views(PlayerView exo, IjkVideoView ijk) {
        if (closed) throw new IllegalStateException("engine host is closed");
        this.exo = exo; this.ijk = ijk;
    }
    public boolean isClosed() { return closed; }
    public PlayerSession session() { return session; }
    public PlayerEngine engine() { return engine; }
    public IjkVideoView ijk() { return ijk; }
    public ExoPlayer exo() { return engine instanceof ExoPlayerEngine ? ((ExoPlayerEngine) engine).player() : null; }
    public MpvPlayerEngine mpv() { return engine instanceof MpvPlayerEngine ? (MpvPlayerEngine) engine : null; }
    public java.util.List<MediaChapter> getChapters() {
        if (engine instanceof MpvPlayerEngine) return ((MpvPlayerEngine) engine).getChapters();
        if (engine instanceof ExoPlayerEngine) return ((ExoPlayerEngine) engine).getChapters();
        return java.util.Collections.emptyList();
    }
    public void setScale(int scale) { if (engine instanceof MpvPlayerEngine) ((MpvPlayerEngine) engine).setScale(scale); }
    public boolean canAdjustSpeed() {
        return !(engine instanceof ExoPlayerEngine) || ((ExoPlayerEngine) engine).canAdjustSpeed();
    }
    public int type() { return type; }
    public int decode() { return decode; }

    public void initialize(int type, int decode, PlaybackObserver observer) {
        if (closed) throw new IllegalStateException("engine host is closed");
        releaseEngine();
        this.type = type;
        this.decode = decode;
        if (exo == null || ijk == null) return;
        if (type == PlayerType.MPV) {
            exo.setVisibility(View.GONE);
            ijk.setVisibility(View.GONE);
            try {
                ViewGroup parent = (ViewGroup) exo.getParent();
                mpv = new SurfaceView(exo.getContext());
                parent.addView(mpv, parent.indexOfChild(exo), new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                engine = new MpvPlayerEngine(mpv, decode);
            } catch (RuntimeException | LinkageError error) {
                ThreadPools.log(error, "MPV initialization failed; falling back to IJK.");
                removeMpvView();
                this.type = PlayerType.IJK;
                this.decode = Setting.getDecode(this.type);
            }
        }
        if (type == PlayerType.EXO) {
            exo.setVisibility(View.VISIBLE);
            ijk.setVisibility(View.GONE);
            try { engine = new ExoPlayerEngine(exo, decode, Setting.isPlayWithOthers(), Setting.isTunnel()); }
            catch (RuntimeException | LinkageError error) {
                ThreadPools.log(error, "Exo initialization failed; falling back to IJK.");
                this.type = PlayerType.IJK;
                this.decode = Setting.getDecode(this.type);
            }
        }
        if (engine == null) {
            exo.setVisibility(View.GONE);
            ijk.setVisibility(View.VISIBLE);
            ijk.playWithOthers(Setting.isPlayWithOthers())
                    .rtspTcp(Setting.getRtsp() == 1)
                    .maxBufferSize(Setting.getBufferBytes());
            engine = new IjkPlayerEngine(ijk, this.type, Setting.getRender(), this.decode);
        }
        session = new DefaultPlayerSession(engine);
        subscription = session.observe(observer);
    }

    public void releaseEngine() {
        PlayerSession previous = session;
        PlayerEngine previousEngine = engine;
        Subscription previousSubscription = subscription;
        session = null;
        engine = null;
        subscription = null;
        try { if (previousSubscription != null) previousSubscription.cancel(); }
        catch (RuntimeException error) { ThreadPools.log(error, "Player subscription release failed."); }
        try {
            if (previous != null) previous.release();
            else if (previousEngine != null) previousEngine.release();
        } catch (RuntimeException error) { ThreadPools.log(error, "Player release failed."); }
        removeMpvView();
    }

    private void removeMpvView() {
        if (mpv != null && mpv.getParent() instanceof ViewGroup) ((ViewGroup) mpv.getParent()).removeView(mpv);
        mpv = null;
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        releaseEngine();
        exo = null;
        ijk = null;
    }
}
