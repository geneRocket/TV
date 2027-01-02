package com.fongmi.android.tv.ui.activity;

import android.text.TextUtils;
import android.view.ViewGroup;

import androidx.media3.ui.PlayerView;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.player.resolver.ResolveRequest;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.ui.custom.VodMarkerControls;
import com.fongmi.android.tv.ui.presenter.VodDetailPresenter;
import com.fongmi.android.tv.Constant;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.Setting;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Danmaku;
import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Sub;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.event.ErrorEvent;
import com.fongmi.android.tv.model.SiteSearchSession;
import com.fongmi.android.tv.model.SearchRequestToken;
import com.fongmi.android.tv.model.SiteViewModel;
import com.fongmi.android.tv.player.PlaybackController;
import com.fongmi.android.tv.player.engine.ExoPlayerEngine;
import com.fongmi.android.tv.player.engine.EngineSnapshot;
import com.fongmi.android.tv.player.session.PlaybackItem;
import com.fongmi.android.tv.player.vod.VodEpisode;
import com.fongmi.android.tv.player.vod.VodPreloadPolicy;
import com.fongmi.android.tv.player.vod.VodPlaybackPhase;
import com.fongmi.android.tv.player.PlaybackInput;
import com.fongmi.android.tv.player.PlaybackSeekGesture;
import com.fongmi.android.tv.player.danmu.DanmakuLoadGate;
import com.fongmi.android.tv.player.resolver.SpiderPlaybackGateway;
import com.fongmi.android.tv.player.resolver.VodPlaybackResolver;
import com.fongmi.android.tv.player.session.Subscription;
import com.fongmi.android.tv.player.session.SwitchablePlayerSession;
import com.fongmi.android.tv.player.vod.DefaultPlaybackItemFactory;
import com.fongmi.android.tv.player.vod.SourceSwitchCarryOver;
import com.fongmi.android.tv.player.vod.VodHistoryController;
import com.fongmi.android.tv.player.vod.VodHistoryPolicy;
import com.fongmi.android.tv.player.vod.VodHistorySession;
import com.fongmi.android.tv.player.vod.VodLineRecovery;
import com.fongmi.android.tv.player.vod.VodPlaybackCoordinator;
import com.fongmi.android.tv.player.vod.VodPlaybackFlow;
import com.fongmi.android.tv.player.vod.VodPlaybackLifecycle;
import com.fongmi.android.tv.player.vod.VodPlaybackState;
import com.fongmi.android.tv.player.vod.VodPlayerPort;
import com.fongmi.android.tv.player.vod.VodRecoveryFlow;
import com.fongmi.android.tv.player.vod.VodSessionAdapter;
import com.fongmi.android.tv.player.vod.VodSourceSearch;
import com.fongmi.android.tv.repository.TrackRepository;
import com.fongmi.android.tv.ui.base.BaseActivity;
import com.fongmi.android.tv.ui.dialog.VodLineDialog;
import com.fongmi.android.tv.ui.presenter.VodPagePresenter;
import com.fongmi.android.tv.utils.AppTaskScheduler;
import com.fongmi.android.tv.utils.CallbackScope;
import com.fongmi.android.tv.utils.Clock;
import com.fongmi.android.tv.utils.MainThreadExecutor;
import com.fongmi.android.tv.utils.ThreadPools;

import java.util.List;
import java.util.Objects;

import master.flame.danmaku.danmaku.model.android.DanmakuContext;

import tv.danmaku.ijk.media.player.ui.IjkVideoView;

/** Playback lifecycle, session state and recovery rules shared by the TV and mobile players. */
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
    private DefaultPlaybackItemFactory itemFactory;
    protected VodPlaybackCoordinator mPlaybackCoordinator;
    protected VodPlaybackFlow mPlaybackFlow;
    protected VodSessionAdapter mSessionAdapter;
    protected VodHistorySession mHistorySession;
    protected VodMarkerControls mMarkers;
    protected VodPlaybackLifecycle mPlaybackLifecycle;
    protected final CallbackScope mUiCallbacks = new CallbackScope(AppTaskScheduler.get());
    protected final VodHistoryController mHistoryController = new VodHistoryController();
    private Subscription mPlaybackSubscription;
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

    protected abstract PlayerView getExo();

    protected abstract IjkVideoView getIjk();

    protected abstract void setPlayerView();

    protected abstract void setDecodeView();

    protected abstract void restoreSelection();

    protected abstract void onEpisodeBoundary(int message);

    protected abstract void showSkipNotice(boolean opening);

    protected abstract void renderResolvedResult(Result result);

    protected abstract void renderPlayback(VodPlaybackState state);

    protected void onSeekPresentation() {}

    protected void onPlaybackInteraction() {}

    protected abstract Flag getFlag();

    protected abstract Episode selectedEpisode();

    protected abstract void hideDanmakuView();

    protected abstract void prepareDanmaku(Danmaku item);

    protected abstract String getVodTitle();

    protected final void createPlaybackFlow(VodRecoveryFlow.Port recovery, VodSourceSearch.Port sources) {
        mVodResolver = new VodPlaybackResolver(ThreadPools.newSingle("vod-resolver"), App::post, new SpiderPlaybackGateway(),
                this::prepareResolvedResult, this::shouldParse);
        mPlayerSession = new SwitchablePlayerSession(mPlayers.session());
        itemFactory = new DefaultPlaybackItemFactory(mPlayers::getSub);
        mPlaybackCoordinator = new VodPlaybackCoordinator(mVodResolver, itemFactory, mPlayerSession);
        mPlaybackCoordinator.configureTimeout(AppTaskScheduler.get(), Constant.TIMEOUT_VOD,
                () -> getSite().getTimeout() > 0 ? getSite().getTimeout() : Constant.TIMEOUT_PLAY);

        mSessionAdapter = new VodSessionAdapter(mPlayers, mPlayerSession, () -> mPlayers.init(getExo(), getIjk()), () -> {
            setPlayerView();
            setDecodeView();
            onPlaybackInteraction();
        });
        mPlaybackFlow = new VodPlaybackFlow(mPlaybackCoordinator, new VodPlayerPort(mPlayers, mSessionAdapter) {
            @Override public void seekPresentation(long position) {
                onSeekPresentation();
                mPlayers.syncDanmakuPosition(position);
            }
            @Override public boolean reversePlayback() { return getPage().history() != null && getPage().history().isRevPlay(); }
            @Override public void resetLineAttempts() { mLineRecovery.reset(); }
            @Override public void navigated(boolean next, boolean moved) {
                onPlaybackInteraction();
                if (!moved) onEpisodeBoundary(next != reversePlayback() ? R.string.error_play_next : R.string.error_play_prev);
            }
            @Override public void saveBeforeStop() { saveHistoryNow(); }
            @Override public void onAutoSkip(boolean opening, long positionMs) {
                showSkipNotice(opening);
            }
            @Override public void finish() { BaseVideoActivity.this.finish(); }
        }, MainThreadExecutor.get());
        mMarkers = new VodMarkerControls(() -> getPage().history(), mPlayers, mPlaybackFlow,
                this::saveHistoryNow, this::onPlaybackInteraction);
        mPlaybackFlow.installRecovery(recovery, AppTaskScheduler.get());
        mPlaybackFlow.installSources(sources);
        mHistorySession = new VodHistorySession(mPlaybackCoordinator, mPlaybackFlow, mHistoryController, () -> getPage().history(), mPlayers::getChapters);
        mPlaybackLifecycle = new VodPlaybackLifecycle(mPlaybackFlow, new VodPlaybackLifecycle.Port() {
            @Override public void acquireOwnership() { mPlayers.activateAsCurrentPlayer(); }
            @Override public void restoreInitialSelection() { if (getPage().history() != null) restoreSelection(); }
            @Override public boolean needsEngine() { return mPlayers.isRelease(); }
            @Override public void rebuildAndAttachEngine() {
                mPlayers.init(getExo(), getIjk());
                replacePlayerSession();
                setPlayerView();
                setDecodeView();
            }
        });
        mPlayers.setInputHandler(mPlaybackFlow);
        mPlaybackSubscription = mPlaybackFlow.observe(state -> {
            if (expirePreload != null && speculativeGeneration == mPlaybackFlow.requestGeneration()
                    && state.getPhase() != VodPlaybackPhase.READY && state.getPhase() != VodPlaybackPhase.ENDED) {
                cancelPreload();
            }
            renderPlayback(state);
        });
    }

    protected final void releasePlaybackFlow() {
        cancelStage();
        if (mPlaybackSubscription != null) mPlaybackSubscription.cancel();
        mPlayers.setInputHandler(null);
        if (mPlaybackFlow != null) mPlaybackFlow.close();
        if (mPlaybackCoordinator != null) mPlaybackCoordinator.close();
        if (mVodResolver != null) mVodResolver.close();
        mPlayers.release();
    }

    private boolean shouldParse(Result result) {
        return VodConfig.hasParse() && ((result.getPlayUrl().isEmpty()
                && VodConfig.get().getFlags().contains(result.getFlag())) || result.getJx() == 1);
    }

    private void prepareResolvedResult(Result result) {
        ensureCompatiblePlayer(result);
        String playUrl = result.getPlayUrl();
        mHardcodedParse = playUrl.startsWith("json:") || playUrl.startsWith("parse:");
        setUseParse(shouldParse(result));
        renderResolvedResult(result);
    }

    protected final void syncPlaybackHistory(VodPlaybackState state, Episode episode) {
        mHistorySession.sync(state, getFlag(), episode);
    }

    protected final int getSiteCid() {
        return getPage().configId(getKey(), getId(), VodConfig.getCid());
    }

    protected final String getHistoryKey() {
        return History.historyKey(getKey(), getId(), getName(), getSiteCid());
    }

    protected final int getPlayer() {
        return getPage().history() != null && getPage().history().getPlayer() != -1 ? getPage().history().getPlayer()
                : com.fongmi.android.tv.player.SourceHealthRegistry.get().preferredPlayer(getKey(), Setting.getPlayer());
    }

    protected final int getScale() {
        return getPage().history() != null && getPage().history().getScale() != -1 ? getPage().history().getScale() : Setting.getScale();
    }

    protected final String getCurrentSwitchEpisode() {
        if (mPlaybackCoordinator != null && mPlaybackFlow.state().getEpisode() != null)
            return mPlaybackFlow.state().getEpisode().getName();
        Episode selected = selectedEpisode();
        if (selected != null) return selected.getName();
        if (getPage().history() != null && !TextUtils.isEmpty(getPage().history().getVodRemarks())) return getPage().history().getVodRemarks();
        return getMark();
    }

    protected final long getCurrentSwitchPosition() {
        if (mPlaybackCoordinator != null && mPlaybackFlow.state().getEpisode() != null)
            return mPlaybackCoordinator.currentPosition();
        long position = mPlayers == null ? 0 : mPlayers.getPosition();
        History history = getPage().history();
        return VodHistoryPolicy.fallbackPosition(position, history == null ? 0 : history.getPosition());
    }

    protected final void capturePlaybackPosition() {
        long position = getCurrentSwitchPosition();
        mPlaybackFlow.preservePosition(position);
        mPlayers.setPosition(position);
        mHistorySession.save();
    }

    protected final void setDefaultTrack() {
        if (isInitTrack()) {
            setInitTrack(false);
            mPlayers.prepared();
            mPlayers.setTrack(TrackRepository.get().find(getHistoryKey()));
        }
    }

    protected final void setDanmakus(List<Danmaku> items) {
        mPlayers.setDanmakus(items);
        mDanmakus = mPlayers.getDanmakus();
        prepareDanmaku(mPlayers.getDanmaku());
    }

    public final void setDanmaku(Danmaku item) {
        if (item == null || item.isEmpty()) {
            mPlayers.setDanmakus(null);
            clearDanmakuView();
            return;
        }
        mPlayers.setDanmaku(item);
        mDanmakus = mPlayers.getDanmakus();
        mDanmakuLoad.invalidate();
        prepareDanmaku(mPlayers.getDanmaku());
    }

    protected final void clearDanmakuView() {
        mDanmakus = mPlayers.getDanmakus();
        mPlayers.resetDanmu();
        hideDanmakuView();
        mDanmakuLoad.invalidate();
    }

    protected final String getDanmakuScope() {
        com.fongmi.android.tv.player.vod.VodEpisode stateEp = mPlaybackFlow.state().getEpisode();
        Episode selected = stateEp == null ? selectedEpisode() : null;
        String epName = stateEp != null ? stateEp.getName() : selected != null ? selected.getName() : "";
        return getKey() + "|" + getId() + "|" + epName;
    }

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

    protected final void selectSource(Vod item, VodDetailPresenter detail) {
        capturePlaybackPosition();
        mPlaybackFlow.sources().cancelAutoSelection();
        detail.invalidate();
        clearSourceSwitchTimeout();
        mPlaybackFlow.recovery().reset();
        mPlaybackFlow.sources().select(item);
    }

    protected final boolean canHoldSource() {
        return isSourceLoading() && hasWorkingSource();
    }

    private boolean hasWorkingSource() {
        return mPlaybackFlow.hasWorkingSource();
    }

    private final VodPreloadPolicy nextPolicy = new VodPreloadPolicy();
    private long speculativeGeneration = -1;
    private Runnable expirePreload;

    private void cancelPreload() {
        if (expirePreload == null) return;
        speculativeGeneration = -1;
        mUiCallbacks.remove(expirePreload);
        expirePreload = null;
        mVodResolver.cancelStage();
        if (mPlayers.exoEngine() != null) mPlayers.exoEngine().clearStandby();
    }

    protected final void playbackTick() {
        mHistorySession.tick(System.currentTimeMillis());
        long generation = mPlaybackFlow.requestGeneration();
        VodPlaybackPhase phase = mPlaybackFlow.state().getPhase();
        if (expirePreload != null && generation != speculativeGeneration) {
            // The resolver consumes or discards its exact staged route during play().
            speculativeGeneration = -1;
            mUiCallbacks.remove(expirePreload);
            expirePreload = null;
        }
        EngineSnapshot sample = mPlayers.snapshot();
        boolean playing = phase == VodPlaybackPhase.READY && sample.isPlaying() && !isSourceSwitching()
                && stageTimeout == null && !mPlaybackFlow.recovery().isRecovering();
        long position = sample.getPosition();
        long buffered = sample.getBufferedPosition();
        long duration = sample.getDuration();
        if ((!playing && phase != VodPlaybackPhase.ENDED) || (playing && buffered - position < 3000
                && duration - position > 5000)) cancelPreload();
        if (!nextPolicy.shouldStart(generation, android.os.SystemClock.elapsedRealtime(), position, duration, buffered, playing)) return;
        ExoPlayerEngine engine = mPlayers.exoEngine();
        if (engine == null || !engine.supportsStandby() || mPlayers.hasDrm() || !mPlayers.isCurrent()) return;
        android.net.ConnectivityManager network = (android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        if (network == null || network.isActiveNetworkMetered()) return;
        VodEpisode next = mPlaybackCoordinator.adjacent(getPage().history() != null && getPage().history().isRevPlay());
        if (next == null) return;
        String url = next.getResolverUrl();
        if (url.contains("://") && !url.startsWith("http://") && !url.startsWith("https://")) return;
        speculativeGeneration = generation;
        expirePreload = this::cancelPreload;
        mUiCallbacks.post(expirePreload, 100000);
        mVodResolver.stage(new ResolveRequest(1, next.getSiteKey(), next.getFlag(), url), itemFactory::preflight, ready -> {
            if (speculativeGeneration != generation) return;
            PlaybackItem item = mVodResolver.stagedItem();
            if (!ready || !mPlaybackFlow.acceptsRequest(generation) || engine != mPlayers.exoEngine()
                    || !VodPreloadPolicy.supports(item)) {
                cancelPreload();
                return;
            }
            engine.stage(item, 0, success -> {
                if (!success && speculativeGeneration == generation) cancelPreload();
            });
        }, true);
    }

    private Runnable stageTimeout;
    private boolean manualLinePending;

    protected final void cancelManualLineSwitch() {
        if (manualLinePending) cancelStage();
    }

    protected final boolean cancelPendingSwitch() {
        boolean staging = stageTimeout != null;
        if (staging) cancelStage();
        return mPlaybackFlow.cancelPendingSwitch() || staging;
    }

    private void cancelStage() {
        cancelPreload();
        if (mPlayers != null && mPlayers.exoEngine() != null) mPlayers.exoEngine().clearStandby();
        manualLinePending = false;
        if (stageTimeout != null) mUiCallbacks.remove(stageTimeout);
        stageTimeout = null;
        if (mVodResolver != null) mVodResolver.cancelStage();
    }

    protected final void switchLine(Flag flag, Episode episode, Runnable commit) {
        if (!hasWorkingSource() || episode == null || TextUtils.isEmpty(episode.getUrl())) {
            commit.run();
            return;
        }
        prepareRoute(new ResolveRequest(1, getKey(), flag.getFlag(), episode.getUrl()), false, commit);
    }

    private void prepareRoute(ResolveRequest route, boolean crossSite, Runnable commit) {
        cancelStage();
        manualLinePending = !crossSite;
        long generation = mPlaybackFlow.requestGeneration();
        Runnable timeout = () -> {
            cancelStage();
            if (!mPlaybackFlow.acceptsRequest(generation) || isFinishing() || isDestroyed()) return;
            if (crossSite) {
                if (!isSourceLoading()) return;
                mPlaybackFlow.intent().clear();
                clearSourceSwitch();
            }
            Notify.show(R.string.source_stage_failed);
        };
        stageTimeout = timeout;
        mUiCallbacks.post(timeout, Constant.TIMEOUT_VOD);
        java.util.function.Consumer<Boolean> verified = ready -> {
            if (stageTimeout != timeout) return;
            mUiCallbacks.remove(timeout);
            if (!ready) {
                timeout.run();
                return;
            }
            stageTimeout = null;
            manualLinePending = false;
            if (!mPlaybackFlow.acceptsRequest(generation) || isFinishing() || isDestroyed()
                    || (crossSite && !isSourceLoading())) {
                cancelStage();
                return;
            }
            commit.run();
        };
        mVodResolver.stage(route, itemFactory::preflight, ready -> {
            if (stageTimeout != timeout) return;
            PlaybackItem item = mVodResolver.stagedItem();
            ExoPlayerEngine engine = mPlayers.exoEngine();
            if (!ready || engine == null || !engine.supportsStandby() || mPlayers.hasDrm()
                    || !VodPreloadPolicy.supports(item)) {
                verified.accept(ready);
                return;
            }
            engine.stage(item, getCurrentSwitchPosition(), verified);
        });
    }

    protected final void openSource(Vod item, java.util.function.Consumer<Vod> open) {
        cancelStage();
        mVodResolver.backups().cancelSelection();
        if (!canHoldSource() || getFlag() == null || item.getSite() == null) {
            open.accept(item);
            return;
        }
        long generation = mPlaybackFlow.requestGeneration();
        mVodResolver.backups().stage(getFlag(), getCurrentSwitchEpisode(), item, ready -> {
            if (isFinishing() || isDestroyed() || !isSourceLoading() || !mPlaybackFlow.acceptsRequest(generation)) return;
            ResolveRequest route = ready ? mVodResolver.backups().selectedRoute() : null;
            if (route == null) {
                mPlaybackFlow.intent().clear();
                clearSourceSwitch();
                Notify.show(R.string.source_stage_failed);
                return;
            }
            prepareRoute(route, true, () -> {
                capturePlaybackPosition();
                mCarryOver = SourceSwitchCarryOver.capture(getPage().history(), mPlayers);
                open.accept(item);
            });
        });
    }

    protected void clearSourceSwitch() {
        cancelStage();
        if (mVodResolver != null) mVodResolver.backups().cancelSelection();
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
        if (stageTimeout != null) cancelStage();
        if (canHoldSource()) mPlaybackFlow.cancelPendingSwitch();
        mPlaybackFlow.sources().cancelAutoSelection();
        mPlaybackFlow.recovery().takeControl();
    }

    protected void updateRecommendationReadiness() {
        mRecommendations.setReady(!mSeekGesture.isActive());
    }

    protected boolean canCommitCurrentHistory() {
        return mHistorySession != null && mHistorySession.canCommit();
    }

    public final String subtitlePlaybackKey() {
        com.fongmi.android.tv.player.vod.VodEpisode episode = mPlaybackFlow.state().getEpisode();
        return episode == null ? "" : getHistoryKey() + "\n" + episode.getIdentity();
    }

    protected final void resumeSourceSearch() {
        if (isSourceSwitching()) mPlaybackFlow.sourceSwitch().resumeSearch();
    }

    /** The detail token, scoped history and selected backup must always refer to the same route. */
    protected abstract class SharedDetailPort implements VodDetailPresenter.Port {
        public final VodDetailPresenter presenter = new VodDetailPresenter(this);

        @Override public String nextRequestToken() { return SearchRequestToken.next("detail"); }
        @Override public String siteKey() { return getKey(); }
        @Override public String videoId() { return getId(); }
        @Override public void setPendingRequest(String token) {
            getPage().begin(token, getHistoryKey(), getSiteCid(), getMark(), Setting.getPlaySpeed(), Setting.isIncognito());
        }
        @Override public void cancelPendingRequest() { getPage().cancelRequest(); }
        @Override public void scheduleSourceTimeout() { scheduleSourceSwitchTimeout(); }
        @Override public void requestDetail(String token) {
            Result cached = isSourceLoading() ? mVodResolver.backups().takeDetail(getKey(), getId(), token) : null;
            if (cached == null) mViewModel.detailContent(getKey(), getId(), token);
            else App.post(() -> presenter.accept(cached));
        }
        @Override public boolean accepts(Result result) { return !isFinishing() && !isDestroyed(); }
        @Override public void clearSourceTimeout() { clearSourceSwitchTimeout(); }
        @Override public boolean isSourceSwitching() { return BaseVideoActivity.this.isSourceSwitching(); }
        @Override public void resumeSourceSearch() { BaseVideoActivity.this.resumeSourceSearch(); }
        @Override public boolean shouldFinishWhenEmpty() { return isFromCollect(); }
        @Override public boolean hasFallbackName() { return !getName().isEmpty(); }
        @Override public void finishScreen() { finish(); }
        @Override public void scheduleEmptyFallback() { mUiCallbacks.post(mR4, 10000); }
        @Override public void notifyMessage(String message) { Notify.show(message); }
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
