package com.fongmi.android.tv.ui.activity;

import androidx.lifecycle.ViewModelProvider;
import androidx.media3.ui.PlayerView;
import androidx.media3.ui.SubtitleView;

import com.fongmi.android.tv.Constant;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.Setting;
import com.fongmi.android.tv.api.config.LiveConfig;
import com.fongmi.android.tv.bean.Channel;
import com.fongmi.android.tv.bean.EpgData;
import com.fongmi.android.tv.bean.Group;
import com.fongmi.android.tv.bean.Keep;
import com.fongmi.android.tv.bean.Live;
import com.fongmi.android.tv.event.ErrorEvent;
import com.fongmi.android.tv.event.RefreshEvent;
import com.fongmi.android.tv.impl.Callback;
import com.fongmi.android.tv.model.LiveViewModel;
import com.fongmi.android.tv.player.DirectPlaybackFlow;
import com.fongmi.android.tv.player.DirectPlaybackLifecycle;
import com.fongmi.android.tv.player.PlaybackCommand;
import com.fongmi.android.tv.player.PlaybackController;
import com.fongmi.android.tv.player.live.LiveChannelNavigator;
import com.fongmi.android.tv.player.live.LiveDataConnection;
import com.fongmi.android.tv.player.live.LiveRecovery;
import com.fongmi.android.tv.player.session.PlaybackState;
import com.fongmi.android.tv.repository.KeepRepository;
import com.fongmi.android.tv.ui.base.BaseActivity;
import com.fongmi.android.tv.ui.custom.LiveListLayout;
import com.fongmi.android.tv.ui.custom.PlaybackSubtitleLauncher;
import com.fongmi.android.tv.ui.dialog.LiveHistoryDialog;
import com.fongmi.android.tv.utils.AppTaskScheduler;
import com.fongmi.android.tv.utils.CallbackScope;
import com.fongmi.android.tv.utils.Clock;
import com.fongmi.android.tv.utils.MainThreadExecutor;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.ProbeScheduler;
import com.fongmi.android.tv.utils.ThreadPools;

import java.util.List;

import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import tv.danmaku.ijk.media.player.ui.IjkVideoView;

/** Live playback, recovery and channel switching shared by the TV and mobile screens. */
public abstract class BaseLiveActivity extends BaseActivity implements Clock.Callback {

    protected Clock mClock;

    protected LiveViewModel mViewModel;
    protected LiveDataConnection mLiveData;
    protected LiveChannelNavigator mNavigation;
    protected LiveListLayout mListLayout;
    protected DirectPlaybackFlow mPlaybackFlow;
    protected DirectPlaybackLifecycle mPlaybackLifecycle;
    protected final CallbackScope mUiCallbacks = new CallbackScope(AppTaskScheduler.get());
    protected List<Group> mHides;
    protected PlaybackController mPlayers;
    protected Channel mChannel;
    protected final LiveRecovery mLiveRecovery = new LiveRecovery();
    protected final ProbeScheduler.Group mProbes = ThreadPools.probes().newGroup();
    protected final ProbeScheduler.Group mNeighborProbes = ThreadPools.probes().newGroup();
    protected boolean mHistoricalReplay;
    protected Group mGroup;

    protected abstract PlayerView getExo();

    protected abstract IjkVideoView getIjk();

    /** Whether channel data keeps arriving while the screen is not visible. */
    protected abstract boolean observeInBackground();

    protected abstract void setHomeName(String name);

    protected abstract void setGroup(Live live);

    protected abstract void clearChannelViews();

    private void resetAdapter() {
        mUiCallbacks.remove(activateChannel);
        mViewModel.cancelFallback();
        mProbes.clear();
        mNeighborProbes.clear();
        mListLayout.reset();
        clearChannelViews();
        mHides.clear();
        mLiveRecovery.reset(false);
        mChannel = null;
        mGroup = null;
    }

    protected abstract void setEpg();

    protected abstract void showProgress();

    protected abstract void hideProgress();

    protected abstract void showError(String text);

    protected abstract void showInfo();

    protected abstract void setInfo();

    protected abstract void hideControl();

    protected abstract void setPlayerView();

    protected abstract void setDecodeView();

    /** Called after the player or decoder was changed, before the channel is loaded again. */
    protected void onPlayerChanged() {
    }

    protected abstract void setTrackVisible(boolean visible);

    protected abstract void setMetadata();

    protected abstract void renderReady(String size);

    protected void renderPaused() {}

    private void onPlaybackState(PlaybackState state) {
        if (!isCurrentPlayer()) return;
        switch (state.getPhase()) {
            case PREPARING:
                mLiveRecovery.preparing();
                setTrackVisible(false);
                mClock.setCallback(this);
                break;
            case BUFFERING:
                showProgress();
                break;
            case PAUSED:
                hideProgress();
                renderPaused();
                break;
            case READY:
                mLiveRecovery.ready();
                setMetadata();
                hideProgress();
                mPlayers.reset();
                setTrackVisible(true);
                renderReady(mPlayers.getSizeText());
                break;
            default:
                break;
        }
    }

    protected abstract int getProgramCount();

    protected abstract void selectProgram(EpgData item);

    protected abstract void removeFavoriteFromList(Channel item);

    protected abstract void setArtwork(String url);

    protected abstract void hideEpg();

    protected abstract void activateSelection();

    private final Runnable activateChannel = () -> {
        if (mChannel == null) return;
        activateSelection();
        fetch();
    };

    protected final boolean shouldShowEpg(Channel item) {
        // Tapping the current channel while it is recovering retries it.
        return !mPlaybackFlow.isRecovering() && item.isSelected() && mChannel != null && mChannel.equals(item) && mChannel.getGroup().equals(mGroup)
                && (!mChannel.getData().getList().isEmpty() || hasHistory(mChannel));
    }

    protected abstract int getGroupCount();

    protected abstract Group getGroup(int position);

    protected abstract void restoreGroupSelection(Group group, int index, int channel);

    protected Live getHome() {
        return LiveConfig.get().getHome();
    }

    protected int getTimeout() {
        return getHome().isEmpty() ? Constant.TIMEOUT_PLAY : getHome().getTimeout();
    }

    protected boolean isCurrentPlayer() {
        return mPlayers.isCurrent();
    }

    protected void setViewModel() {
        mViewModel = new ViewModelProvider(this).get(LiveViewModel.class);
        mLiveData = new LiveDataConnection(this, LiveDataConnection.source(mViewModel), observeInBackground(), new LiveDataConnection.Port() {
            @Override public Channel channel() { return mChannel; }
            @Override public Channel playback() { return mLiveRecovery.playback(mChannel); }
            @Override public void play(Channel channel) {
                if (channel.isReplay() != (mLiveRecovery.program() != null)) return;
                if (channel.isReplay() && mLiveRecovery.replayPosition() > 0) {
                    mPlayers.setPosition(mLiveRecovery.replayPosition());
                }
                mPlayers.start(channel, getTimeout());
            }
            @Override public void renderEpg() { setEpg(); }
            @Override public void renderLive(Live live) {
                hideProgress();
                if (live.getGroups().isEmpty()) {
                    String message = live.getLoadError() == null ? getString(R.string.error_config_get) : live.getLoadError();
                    if (mChannel == null) showError(message);
                    else Notify.show(message);
                    return;
                }
                if (live != getHome()) LiveConfig.get().setHome(live);
                mPlaybackFlow.beginSource();
                mPlayers.reset();
                mPlayers.stop();
                resetAdapter();
                setHomeName(live.getName());
                mPlayers.setPlayer(Setting.getLivePlayer());
                setPlayerView();
                setDecodeView();
                setGroup(live);
                mListLayout.render(live);
                if (live.getLoadError() != null) showError(live.getLoadError());
            }
        });
        mLiveData.connect();
    }

    protected Callback getCallback() {
        return new Callback() {
            @Override
            public void success() {
                getLive();
            }

            @Override
            public void error(String msg) {
                if (mLiveData != null && !mLiveData.isClosed()) Notify.show(msg);
            }
        };
    }

    protected void getLive() {
        if (mLiveData == null || mLiveData.isClosed()) return;
        setHomeName(getHome().getName());
        mPlayers.setPlayer(Setting.getLivePlayer());
        mViewModel.getLive(getHome());
        setPlayerView();
        setDecodeView();
        showProgress();
    }

    protected void setPlaybackFlow() {
        mPlaybackFlow = new DirectPlaybackFlow(mPlayers, new DirectPlaybackFlow.Port() {
            @Override public void render(PlaybackState state) { onPlaybackState(state); }
            @Override public void navigate(boolean next) { if (next) nextChannel(); else prevChannel(); }
            @Override public void finish() { BaseLiveActivity.this.finish(); }
            @Override public void selectPlayer(int player) { selectPlaybackPlayer(player); }
            @Override public void decode(boolean persist) { applyDecode(persist); }
            @Override public boolean hasPlayableItem() { return mChannel != null; }
            @Override public boolean monitorLive() { return mChannel != null && mLiveRecovery.program() == null; }
            @Override public void stablePlayback() {
                mLiveRecovery.stable();
                if (mGroup == null || mChannel == null || mLiveRecovery.program() != null || mHistoricalReplay) return;
                android.net.ConnectivityManager network = (android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
                if (network == null || network.isActiveNetworkMetered()) return;
                mLiveRecovery.probeNeighbors(mGroup.getChannel(), mChannel, mNeighborProbes.replace());
            }
            @Override public void retry() { fetch(); }
            @Override public void reloadExo(ErrorEvent error) {
                if (mLiveRecovery.replayPosition() > 0) mPlayers.setPosition(mLiveRecovery.replayPosition());
                mPlayers.recoverExo(error);
            }
            @Override public void switchPlayer() { nextPlayer(); }
            @Override public boolean allowPlayerSwitch() { return !mPlayers.hasDrm(); }
            @Override public void advance(ErrorEvent error) { onError(error); }
            @Override public void error(ErrorEvent error) { onErrorPlayer(error); }
            @Override public void ended() { nextEpg(); }
        }, MainThreadExecutor.get(), AppTaskScheduler.get());
        mPlaybackLifecycle = new DirectPlaybackLifecycle(mPlaybackFlow, new DirectPlaybackLifecycle.Port() {
            @Override public void acquireOwnership() { mPlayers.activateAsCurrentPlayer(); }
            @Override public boolean needsEngine() { return mPlayers.isRelease(); }
            @Override public void rebuildEngine() {
                mPlayers.init(getExo(), getIjk());
                setPlayerView();
                setDecodeView();
            }
            @Override public void restoreSource() {
                if (mPlayers.isEmpty()) { fetch(); }
                else mPlayers.restoreCheckpoint(mPlaybackFlow.checkpoint());
            }
        });
        mPlayers.setInputHandler(mPlaybackFlow);
    }

    protected void onPlaybackCommand(PlaybackCommand command) {
        if (isCurrentPlayer() && command.getType() == PlaybackCommand.Type.RELOAD) fetch();
    }

    protected void onPlaybackError(ErrorEvent event) {
        if (mLiveRecovery.program() != null) mLiveRecovery.rememberPosition(mPlayers.getPosition());
        mPlaybackFlow.onError(event);
    }

    protected void fetch() {
        if (mChannel == null) return;
        EpgData program = mLiveRecovery.program();
        if (program != null) {
            mLiveData.replay(program, () -> {
                mPlayers.clear();
                mPlayers.stop();
                showProgress();
            });
            return;
        }
        mHistoricalReplay = false;
        mNeighborProbes.clear();
        mLiveRecovery.load(mLiveRecovery.playback(mChannel), mProbes.replace());
        LiveConfig.get().setKeep(mChannel);
        mLiveData.loadChannel();
        mPlayers.clear();
        mPlayers.stop();
        showProgress();
    }

    protected void applyDecode(boolean save) {
        long position = mLiveRecovery.program() == null ? 0 : mPlayers.getPosition();
        mPlayers.toggleDecode(save);
        mPlayers.init(getExo(), getIjk());
        if (position > 0) mPlayers.setPosition(position);
        // Reattach the resolved live/replay source without requesting the channel again.
        mPlayers.setMediaSource();
        setDecodeView();
        onPlayerChanged();
    }

    protected void selectPlaybackPlayer(int item) {
        if (mLiveRecovery.program() != null) mLiveRecovery.rememberPosition(mPlayers.getPosition());
        mPlayers.setPlayer(item);
        Setting.putLivePlayer(mPlayers.getPlayer());
        setPlayerView();
        onPlayerChanged();
        fetch();
    }

    protected void nextPlayer() {
        mPlayers.nextPlayer();
        setPlayerView();
        fetch();
    }

    protected void onErrorPlayer(ErrorEvent event) {
        showError(event.getMsg());
        mPlayers.reset();
        mPlayers.stop();
    }

    private void onError(ErrorEvent event) {
        mLiveRecovery.failed(event);
        if (Setting.isChange() && mChannel != null && mLiveRecovery.program() == null) {
            if (mLiveRecovery.advance(mLiveRecovery.playback(mChannel))) {
                mPlayers.reset();
                mPlayers.stop();
                showInfo();
                fetch();
                return;
            }
            Channel selected = mChannel;
            long generation = mPlaybackFlow.generation();
            mPlayers.reset();
            mPlayers.stop();
            showProgress();
            mViewModel.findFallback(selected, mLiveRecovery.visitedSources(), alternate ->
                    mPlaybackFlow.continueRecovery(generation, () -> {
                        if (selected != mChannel) return;
                        if (alternate != null && Setting.isChange()) {
                            mLiveRecovery.useFallback(alternate);
                            fetch();
                            return;
                        }
                        if (Setting.isChange() && mLiveRecovery.exhaust(selected) && nextRecoverableChannel()) return;
                        onErrorPlayer(event);
                    }));
            return;
        }
        onErrorPlayer(event);
    }

    private int recoverableChannelLimit() {
        if (!Setting.isAcross()) return mGroup == null ? 0 : mGroup.getChannel().size();
        int total = mGroup != null && mGroup.skip() ? mGroup.getChannel().size() : 0;
        for (int i = 0; i < getGroupCount(); i++) {
            Group group = getGroup(i);
            if (group == null || group.skip() || group.isEmpty()) continue;
            total += group.getChannel().size();
        }
        return total;
    }

    private boolean nextRecoverableChannel() {
        Group previousGroup = mGroup;
        int previousGroupPosition = previousGroup == null ? 0 : previousGroup.getPosition();
        int previousGroupIndex = previousGroup == null ? -1 : indexOfGroup(previousGroup);
        int limit = recoverableChannelLimit();
        Channel previous = mChannel;
        for (int i = 0; i < Math.max(1, limit); i++) {
            nextChannel();
            if (mChannel != previous) return true;
        }
        if (previousGroup != null) {
            mGroup = previousGroup;
            previousGroup.setPosition(previousGroupPosition);
            if (previousGroupIndex >= 0) restoreGroupSelection(previousGroup, previousGroupIndex, previousGroupPosition);
        }
        return false;
    }

    protected abstract int indexOfGroup(Group group);

    protected void prevChannel() {
        mNavigation.channel(false, Setting.isAcross());
    }

    protected void nextChannel() {
        mNavigation.channel(true, Setting.isAcross());
    }

    public final void nextEpg() {
        if (mChannel == null || mHistoricalReplay) return;
        int position = mChannel.getData().getSelected() + 1;
        List<EpgData> programs = mChannel.getData().getList();
        // A live stream that ends has only future programmes left; those cannot be replayed.
        if (position < getProgramCount() && position < programs.size() && !programs.get(position).isFuture()) replayProgram(programs.get(position), false);
        else nextChannel();
    }

    protected void prevLine() {
        if (mChannel == null || mChannel.isOnly()) return;
        mPlaybackFlow.beginSource();
        mChannel.prevLine();
        mLiveRecovery.reset(false);
        showInfo();
        fetch();
    }

    protected void nextLine(boolean show) {
        if (mChannel == null || mChannel.isOnly()) return;
        mPlaybackFlow.beginSource();
        mChannel.nextLine();
        mLiveRecovery.reset(false);
        if (show) showInfo();
        else setInfo();
        fetch();
    }

    public void onSubtitleClick() {
        long request = mPlaybackFlow.generation();
        mUiCallbacks.post(this::hideControl, 200);
        SubtitleView view = mPlayers.isIjk() ? getIjk().getSubtitleView() : getExo().getSubtitleView();
        PlaybackSubtitleLauncher.show(this, mUiCallbacks, view, "", true,
                () -> mPlaybackFlow.accepts(request), mPlayers, mPlayers::setSub);
    }

    protected final void checkLive() {
        if (getIntent().getBooleanExtra("empty", true)) {
            LiveConfig.reload(getCallback());
        } else {
            getLive();
        }
    }

    public void setLive(Live item) {
        hideControl();
        mViewModel.getLive(item, item.isActivated());
        if (mChannel == null) showProgress();
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onRefreshEvent(RefreshEvent event) {
        if (!isCurrentPlayer()) return;
        switch (event.getType()) {
            case LIVE:
                setLive(getHome());
                break;
        }
    }

    protected final boolean hasHistory(Channel channel) {
        return mViewModel.hasHistory(LiveConfig.get().getHome(), channel);
    }

    protected final void showHistory() {
        Channel channel = mChannel;
        if (channel == null || !hasHistory(channel)) return;
        int line = channel.getLine();
        Live source = LiveConfig.get().getHome();
        LiveHistoryDialog.show(this, mViewModel, source, channel, program -> {
            if (mChannel == channel && channel.getLine() == line && LiveConfig.get().getHome() == source) replayProgram(program, true);
        });
    }

    public boolean onLongClick(Channel item) {
        if (mGroup.isHidden()) return false;
        boolean exist = Keep.exist(item.getName());
        Notify.show(exist ? R.string.keep_del : R.string.keep_add);
        if (exist) delKeep(item);
        else addKeep(item);
        return true;
    }

    private void addKeep(Channel item) {
        getGroup(0).add(item);
        Keep keep = new Keep();
        keep.setKey(item.getName());
        keep.setType(1);
        KeepRepository.get().save(keep);
    }

    private void delKeep(Channel item) {
        removeFavoriteFromList(item);
        getGroup(0).getChannel().removeIf(channel -> channel.getName().equals(item.getName()));
        KeepRepository.get().delete(item.getName());
    }

    protected void replayProgram(EpgData item, boolean historical) {
        mLiveData.replay(item, () -> {
            mPlaybackFlow.beginSource();
            mLiveRecovery.replay(item);
            mProbes.clear();
            mNeighborProbes.clear();
            mUiCallbacks.remove(activateChannel);
            Notify.show(getString(R.string.play_ready, item.getTitle()));
            mHistoricalReplay = historical;
            if (!historical) selectProgram(item);
            mPlayers.clear();
            mPlayers.stop();
            showProgress();
            hideEpg();
        });
    }

    protected final void setChannel(Channel item) {
        if (!mLiveRecovery.beginChannel(item, mPlaybackFlow.isRecovering())) return;
        mNeighborProbes.clear();
        mUiCallbacks.remove(activateChannel);
        mPlaybackFlow.beginSource();
        mPlayers.setPlayer(Setting.getLivePlayer());
        setArtwork(item.getLogo());
        mUiCallbacks.post(activateChannel, 100);
        mChannel = item;
        setPlayerView();
        showInfo();
    }
}
