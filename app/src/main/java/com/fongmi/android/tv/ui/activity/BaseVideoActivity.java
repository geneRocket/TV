package com.fongmi.android.tv.ui.activity;

import android.view.ViewGroup;
import com.fongmi.android.tv.Setting;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Danmaku;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Sub;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.event.ErrorEvent;
import com.fongmi.android.tv.model.SiteSearchSession;
import com.fongmi.android.tv.model.SiteViewModel;
import com.fongmi.android.tv.player.PlaybackController;
import com.fongmi.android.tv.player.PlaybackInput;
import com.fongmi.android.tv.player.PlaybackSeekGesture;
import com.fongmi.android.tv.player.danmu.DanmakuLoadGate;
import com.fongmi.android.tv.player.resolver.VodPlaybackResolver;
import com.fongmi.android.tv.player.session.Subscription;
import com.fongmi.android.tv.player.session.SwitchablePlayerSession;
import com.fongmi.android.tv.player.vod.SourceSwitchCarryOver;
import com.fongmi.android.tv.player.vod.VodHistoryController;
import com.fongmi.android.tv.player.vod.VodHistorySession;
import com.fongmi.android.tv.player.vod.VodLineRecovery;
import com.fongmi.android.tv.player.vod.VodPlaybackCoordinator;
import com.fongmi.android.tv.player.vod.VodPlaybackFlow;
import com.fongmi.android.tv.player.vod.VodPlaybackLifecycle;
import com.fongmi.android.tv.player.vod.VodRecoveryFlow;
import com.fongmi.android.tv.player.vod.VodSessionAdapter;
import com.fongmi.android.tv.ui.base.BaseActivity;
import com.fongmi.android.tv.ui.dialog.VodLineDialog;
import com.fongmi.android.tv.ui.presenter.VodPagePresenter;
import com.fongmi.android.tv.utils.AppTaskScheduler;
import com.fongmi.android.tv.utils.CallbackScope;
import com.fongmi.android.tv.utils.Clock;
import com.fongmi.android.tv.utils.ThreadPools;
import java.util.List;
import java.util.Objects;
import master.flame.danmaku.danmaku.model.android.DanmakuContext;

/** Playback state, small helpers and recovery rules shared by the TV and mobile players. */
public abstract class BaseVideoActivity extends BaseActivity {

    protected static final int REQUEST_DANMAKU_FILE = 9998;
    protected static final long SOURCE_SWITCH_DETAIL_TIMEOUT_MS = 5000;
    protected ViewGroup.LayoutParams mFrameParams;
    protected DanmakuContext mDanmakuContext;
    protected SiteSearchSession mSiteSearch;
    protected SiteViewModel mViewModel;
    protected List<Danmaku> mDanmakus;
    protected boolean mAutoSearchExhausted;
    protected boolean mHardcodedParse;
    protected final VodLineRecovery mLineRecovery = new VodLineRecovery();
    protected final VodLineDialog mLineDialog = new VodLineDialog();
    protected PlaybackController mPlayers;
    protected VodPlaybackResolver mVodResolver;
    protected VodPlaybackCoordinator mPlaybackCoordinator;
    protected VodPlaybackFlow mPlaybackFlow;
    protected VodSessionAdapter mSessionAdapter;
    protected VodHistorySession mHistorySession;
    protected VodPlaybackLifecycle mPlaybackLifecycle;
    protected final CallbackScope mUiCallbacks = new CallbackScope(AppTaskScheduler.get());
    protected final VodHistoryController mHistoryController = new VodHistoryController();
    protected Subscription mPlaybackSubscription;
    protected SwitchablePlayerSession mPlayerSession;
    protected float mSpeedBeforeLongPress = Float.NaN;
    protected boolean fullscreen;
    protected boolean initTrack;
    protected boolean useParse;
    protected final DanmakuLoadGate mDanmakuLoad = new DanmakuLoadGate();
    protected final com.fongmi.android.tv.utils.DeferredTask<List<Vod>> mRecommendations =
            new com.fongmi.android.tv.utils.DeferredTask<>(ThreadPools.recommendations(),
                    com.fongmi.android.tv.utils.AppTaskScheduler.get(), error -> ThreadPools.log(error, "Recommendation failed."));
    protected final PlaybackSeekGesture mSeekGesture = new PlaybackSeekGesture();
    protected Runnable mR1;
    protected Runnable mR2;
    protected Runnable mR3;
    protected Runnable mR4;
    protected Runnable mR6;
    protected SourceSwitchCarryOver mCarryOver;
    protected final SourceSwitchCarryOver.PendingSubtitleDelay mSubtitleDelay = new SourceSwitchCarryOver.PendingSubtitleDelay();
    protected final com.fongmi.android.tv.player.vod.VodHealthTracker mHealthTracker = new com.fongmi.android.tv.player.vod.VodHealthTracker();
    protected Clock mClock;

    protected abstract VodPagePresenter getPage();

    protected abstract Flag getFlag();

    protected abstract String getCurrentSwitchEpisode();

    protected abstract String getVodTitle();

    protected abstract void capturePlaybackPosition();

    protected abstract void onDecode(boolean save);

    protected abstract void initParse();

    protected String getName() {
        return Objects.toString(getIntent().getStringExtra("name"), "");
    }

    protected String getPic() {
        return Objects.toString(getIntent().getStringExtra("pic"), "");
    }

    protected String getMark() {
        return Objects.toString(getIntent().getStringExtra("mark"), "");
    }

    protected String getKey() {
        return Objects.toString(getIntent().getStringExtra("key"), "");
    }

    protected String getId() {
        return Objects.toString(getIntent().getStringExtra("id"), "");
    }

    protected Site getSite() {
        return VodConfig.get().getSite(getKey());
    }

    protected boolean isReplay() {
        return Setting.getReset() == 1;
    }

    protected boolean isFromCollect() {
        return getIntent().getBooleanExtra("collect", false);
    }

    protected void replacePlayerSession() {
        if (mSessionAdapter != null) mSessionAdapter.attach();
    }

    protected void ensureCompatiblePlayer(Result result) {
        mSessionAdapter.ensureCompatible(result.getDrm());
    }

    protected void checkNext() {
        mPlaybackFlow.dispatch(PlaybackInput.action(PlaybackInput.Type.NEXT));
    }

    protected void checkPrev() {
        mPlaybackFlow.dispatch(PlaybackInput.action(PlaybackInput.Type.PREVIOUS));
    }

    protected boolean isBuffering() {
        if (mPlaybackFlow == null) return mPlayers.isBuffering();
        return mPlaybackFlow.state().getPhase().isLoading();
    }

    public String subtitleEpisode() {
        com.fongmi.android.tv.player.vod.VodEpisode episode = mPlaybackFlow.state().getEpisode();
        return episode == null ? "" : episode.getName();
    }

    public void onSubtitleSelected(com.fongmi.android.tv.bean.Subtitle subtitle) {
        if (mPlayers.isCurrent()) mPlayers.setSub(Sub.from(subtitle.getUrl()));
    }

    protected void setSubtitle(Sub subtitle) {
        mPlaybackFlow.dispatch(PlaybackInput.subtitle(subtitle));
    }

    protected void onPlaybackError(ErrorEvent event) {
        mPlaybackFlow.onError(event);
    }

    protected boolean canAutoSwitch() {
        return Setting.isChange() && getSite().isChangeable();
    }

    protected boolean isSourceSwitching() {
        return mPlaybackFlow.sourceSwitch().isActive();
    }

    protected boolean isSourceLoading() {
        return mPlaybackFlow.sourceSwitch().isLoading();
    }

    protected void clearSourceSwitch() {
        clearSourceSwitchTimeout();
        mCarryOver = null;
        mPlaybackFlow.sourceSwitch().clear();
    }

    protected void scheduleSourceSwitchTimeout() {
        clearSourceSwitchTimeout();
        if (!isSourceSwitching()) return;
        mUiCallbacks.post(mR6, SOURCE_SWITCH_DETAIL_TIMEOUT_MS);
    }

    protected void clearSourceSwitchTimeout() {
        mUiCallbacks.remove(mR6);
    }

    protected boolean isCurrentPlayer() {
        return mPlayers.isCurrent();
    }

    protected void clearPlaybackTimeout() {
        if (mPlaybackCoordinator != null) mPlaybackCoordinator.clearTimeout();
    }

    protected boolean isInitTrack() {
        return initTrack;
    }

    protected void setInitTrack(boolean initTrack) {
        this.initTrack = initTrack;
    }

    public boolean isUseParse() {
        return useParse;
    }

    public void setUseParse(boolean useParse) {
        this.useParse = useParse;
    }

    public void onPlayerClick(Integer item) {
        mPlaybackFlow.dispatch(PlaybackInput.player(item));
    }

    protected void takePlaybackControl() {
        mPlaybackFlow.sources().cancelAutoSelection();
        mPlaybackFlow.recovery().takeControl();
    }

    protected void updateRecommendationReadiness() {
        mRecommendations.setReady(!mSeekGesture.isActive());
    }

    protected boolean canCommitCurrentHistory() {
        return mHistorySession != null && mHistorySession.canCommit();
    }

    protected void saveHistoryNow() {
        if (mHistorySession != null) mHistorySession.save();
    }

    /** Recovery decisions that must not differ between the TV and mobile players. */
    protected abstract class SharedRecoveryPort implements VodRecoveryFlow.Port {
        @Override public void prepareBackups() {
            if (mVodResolver == null) return;
            mPlaybackFlow.sources().prepareBackups(mVodResolver.backups(), getKey(), getFlag(), backupLine(),
                    getCurrentSwitchEpisode(), getVodTitle(), canAutoSwitch(), mAutoSearchExhausted);
        }
        @Override public void cancelBackups() {
            if (mVodResolver != null) mVodResolver.backups().cancel();
            if (mPlaybackFlow != null) mPlaybackFlow.sources().cancelWarm();
        }
        private Flag backupLine() {
            return mLineRecovery.peek(getPage().flags(), getFlag(), getCurrentSwitchEpisode(),
                    line -> mHealthTracker.isFlagCircuitOpen(getKey(), line));
        }
        @Override public boolean hasAlternative() {
            return (mVodResolver != null && mVodResolver.quality().available()) || backupLine() != null || (canAutoSwitch() && mVodResolver != null
                    && mPlaybackFlow.sources().hasStandby(mVodResolver.backups(), getCurrentSwitchEpisode()));
        }
        @Override public void stablePlayback() {
            mHealthTracker.onStable(mPlayers.getVideoHeight(), mPlayers.getPlayer());
        }
        @Override public int playerType() { return mPlayers.getPlayer(); }
        @Override public boolean allowPlayerSwitch() { return !mPlayers.hasDrm(); }
        @Override public void capturePosition() { capturePlaybackPosition(); }
        @Override public void toggleDecode() { onDecode(false); }
        @Override public boolean mayChangeSource() { return canAutoSwitch(); }
        @Override public boolean usesParse() { return isUseParse(); }
        @Override public void resetParse() { initParse(); }
        @Override public boolean selectNextQuality() {
            if (mVodResolver == null || !mVodResolver.quality().advance()) return false;
            capturePlaybackPosition();
            mPlaybackFlow.reload();
            return true;
        }
        @Override public boolean isSourceSwitching() { return BaseVideoActivity.this.isSourceSwitching(); }
    }
}
