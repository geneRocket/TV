package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.player.resolver.PlaybackResolver;
import com.fongmi.android.tv.player.resolver.ResolveFailure;
import com.fongmi.android.tv.player.resolver.ResolveHandle;
import com.fongmi.android.tv.player.resolver.ResolveRequest;
import com.fongmi.android.tv.player.resolver.ResolveResult;
import com.fongmi.android.tv.player.engine.EngineSnapshot;
import com.fongmi.android.tv.player.session.PlaybackPhase;
import com.fongmi.android.tv.player.session.PlaybackItem;
import com.fongmi.android.tv.player.session.PlaybackState;
import com.fongmi.android.tv.player.session.PlayerSession;
import com.fongmi.android.tv.player.session.Subscription;
import com.fongmi.android.tv.utils.ThreadPools;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public final class VodPlaybackCoordinator implements AutoCloseable {

    private final Set<VodPlaybackObserver> observers = new LinkedHashSet<>();
    private final PlaybackMetrics metrics = new PlaybackMetrics();
    private final PlaybackItemFactory itemFactory;
    private final PlaybackResolver resolver;
    private final PlayerSession session;
    private final Subscription sessionSubscription;
    private List<VodEpisode> episodes = new ArrayList<>();
    private ResolveHandle resolveHandle;
    private VodPlaybackState state = VodPlaybackState.IDLE;
    private long requestId;
    // Only one terminal resolver callback may claim a request.
    private long pendingRequestId;
    // Old engine events must not leave RESOLVING, even when reloading the same episode.
    private boolean acceptingSession;
    private boolean attemptPrepared;
    private long opening;
    private boolean openingSuppressed;
    private long resumeOrSeekPosition;
    private boolean skipOpeningDisabled, skipEndingDisabled;
    private boolean closed;
    private com.fongmi.android.tv.utils.TaskScheduler timeoutScheduler;
    private long resolveTimeoutMillis;
    private java.util.function.LongSupplier prepareTimeoutMillis;
    private boolean resolveDeadline;
    private boolean parsing;
    private Runnable timeoutTask;
    private long timeoutGeneration;
    private boolean playWhenReady = true;
    private boolean playbackAllowed = true;
    private boolean preserveControls;
    private boolean holdingSource;
    private boolean seekDuringHandoff;
    private boolean overrideFormat;
    private String recoveryFormat;
    private float resumeSpeed = 1;
    private String resumeEpisodeId = "";
    private long resumePosition, resumeDuration;
    private final VodResumeGuard resumeGuard = new VodResumeGuard();
    private long lastDuration;
    private String preservedEpisodeId = "";
    private long preservedPosition;
    private boolean hasPreservedPosition;
    private VodPlaybackCheckpoint checkpoint;

    public VodPlaybackCoordinator(PlaybackResolver resolver, PlaybackItemFactory itemFactory, PlayerSession session) {
        if (resolver == null) throw new IllegalArgumentException("resolver must not be null");
        if (itemFactory == null) throw new IllegalArgumentException("itemFactory must not be null");
        if (session == null) throw new IllegalArgumentException("session must not be null");
        this.resolver = resolver;
        this.itemFactory = itemFactory;
        this.session = session;
        Subscription subscription = session.observe(this::onSessionState);
        if (subscription == null) throw new IllegalStateException("session returned no subscription");
        this.sessionSubscription = subscription;
    }

    public void configureTimeout(com.fongmi.android.tv.utils.TaskScheduler scheduler, long millis) {
        configureTimeout(scheduler, millis, () -> millis);
    }

    public synchronized void configureTimeout(com.fongmi.android.tv.utils.TaskScheduler scheduler,
                                              long resolveMillis, java.util.function.LongSupplier prepareMillis) {
        clearTimeout();
        timeoutScheduler = scheduler;
        resolveTimeoutMillis = resolveMillis;
        prepareTimeoutMillis = prepareMillis;
    }

    public synchronized void clearTimeout() {
        timeoutGeneration++;
        if (timeoutTask != null && timeoutScheduler != null) timeoutScheduler.remove(timeoutTask);
        timeoutTask = null;
    }

    public synchronized void preserveControls(boolean paused, float speed) {
        if (preserveControls) return;
        preserveControls = true;
        playWhenReady = !paused;
        resumeSpeed = Float.isFinite(speed) && speed > 0 ? speed : 1;
    }

    private void updateTimeout(VodPlaybackPhase phase) {
        boolean resolving = phase == VodPlaybackPhase.RESOLVING;
        if (!phase.isLoading() || !playbackAllowed || (resolving ? parsing : !playWhenReady)) {
            clearTimeout();
            return;
        }
        if (timeoutScheduler == null || (timeoutTask != null && resolveDeadline == resolving)) return;
        clearTimeout();
        long timeoutMillis = resolving ? resolveTimeoutMillis : prepareTimeoutMillis.getAsLong();
        if (timeoutMillis <= 0) return;
        // Rebuffering a line that already played gets longer when it is the only one.
        if (!resolving && played && patientBuffering.getAsBoolean()) {
            timeoutMillis = Math.max(timeoutMillis, PlaybackWatchdog.PATIENT_BUFFERING_MS);
        }
        resolveDeadline = resolving;
        long expected = requestId;
        long timer = timeoutGeneration;
        timeoutTask = () -> {
            synchronized (VodPlaybackCoordinator.this) {
                if (closed || expected != requestId || timer != timeoutGeneration || timeoutTask == null) return;
                timeoutNow();
            }
        };
        timeoutScheduler.post(timeoutTask, timeoutMillis);
    }

    private java.util.function.BooleanSupplier patientBuffering = () -> false;
    private boolean played;

    public synchronized boolean hasWorkingSource() {
        VodPlaybackPhase phase = state.getPhase();
        return phase == VodPlaybackPhase.READY || phase == VodPlaybackPhase.PAUSED
                || (phase == VodPlaybackPhase.BUFFERING && played);
    }

    synchronized void patientBuffering(java.util.function.BooleanSupplier patient) { patientBuffering = patient; }

    synchronized boolean monitoringAllowed() {
        return !closed && playbackAllowed && playWhenReady && acceptingSession
                && (state.getPhase() == VodPlaybackPhase.READY || state.getPhase() == VodPlaybackPhase.BUFFERING);
    }

    synchronized void stalled() {
        if (monitoringAllowed()) timeoutNow();
    }

    private void timeoutNow() {
        long position = state.getPosition();
        try { position = currentPosition(); }
        catch (RuntimeException ignored) { }
        clearTimeout();
        long timedOutRequest = ++requestId;
        pendingRequestId = 0;
        acceptingSession = false;
        cancelResolve();
        // A held source is sampled and stopped by publish(ERROR).
        if (!holdingSource) stopPrevious();
        if (closed || timedOutRequest != requestId) return;
        publish(new VodPlaybackState(VodPlaybackPhase.ERROR, state.getEpisode(), state.getEpisodeIndex(),
                position, state.getDuration(), new java.util.concurrent.TimeoutException("Playback timed out")));
    }

    /** Stall detection needs what the player really does, not the protected resume target. */
    synchronized VodPlaybackCheckpoint observed(VodPlaybackCheckpoint snapshot) {
        long position = resumeGuard.pending() ? sessionSnapshotPosition() : -1;
        if (position < 0) return snapshot;
        return new VodPlaybackCheckpoint(snapshot.getEpisode(), position, snapshot.getDuration(),
                snapshot.getSpeed(), snapshot.wantsPlayback(), snapshot.getRenderedFrames());
    }

    synchronized void sampleStartup(VodPlaybackCheckpoint sample) {
        if (monitoringAllowed() && state.getPhase() == VodPlaybackPhase.READY
                && !resumeGuard.pending() && sample.getEpisode() == state.getEpisode()) metrics.sample(sample);
    }

    synchronized boolean awaitingResume() { return resumeGuard.pending(); }

    synchronized boolean confirmResume(long duration) {
        if (!resumeGuard.pending() || state.getPhase() != VodPlaybackPhase.READY || !acceptingSession) return false;
        long adjusted = resumeGuard.adjust(duration);
        if (adjusted >= 0) {
            session.seekTo(adjusted);
            return false;
        }
        if (!resumeGuard.confirm(sessionSnapshotPosition())) return false;
        lastDuration = duration;
        return true;
    }

    public synchronized void setResumePosition(String episodeId, long position) {
        setResumePosition(episodeId, position, 0);
    }

    synchronized void setResumePosition(String episodeId, long position, long duration) {
        requireOpen();
        resumeDuration = duration;
        this.resumeEpisodeId = episodeId == null ? "" : episodeId;
        this.resumePosition = Math.max(position, 0);
    }

    public synchronized void preservePosition(String episodeId, long position) {
        requireOpen();
        this.preservedEpisodeId = episodeId == null ? "" : episodeId;
        this.preservedPosition = Math.max(position, 0);
        this.hasPreservedPosition = !this.preservedEpisodeId.isEmpty();
    }

    public synchronized void setEpisodes(List<VodEpisode> episodes) {
        requireOpen();
        List<VodEpisode> copy = new ArrayList<>(episodes == null ? new ArrayList<>() : episodes);
        if (copy.contains(null)) throw new IllegalArgumentException("episodes must not contain null");
        this.episodes = copy;
        // Updating list order is not a playback transition: do not replay READY
        // or ENDED side effects, or let list refreshes steal presentation focus.
        state = withCurrentEpisodeIndex(state);
    }

    public synchronized void setOpening(long opening) {
        requireOpen();
        this.opening = Math.max(opening, 0);
    }

    public synchronized StartPolicy normalizeStartPolicy(int index, StartPolicy policy) {
        requireOpen();
        if (policy == null) throw new IllegalArgumentException("policy must not be null");
        if (index < 0 || index >= episodes.size()) throw new IndexOutOfBoundsException("episode index=" + index);
        VodEpisode target = episodes.get(index);
        if (policy == StartPolicy.RESUME_SAVED && state.getEpisode() != null
                && target.getIdentity().equals(state.getEpisode().getIdentity())
                && target.getResolverUrl().equals(state.getEpisode().getResolverUrl())) {
            policy = StartPolicy.KEEP_CURRENT_POSITION;
        }
        return policy;
    }

    public synchronized void play(int index, StartPolicy policy) {
        requireOpen();
        if (policy == null) throw new IllegalArgumentException("policy must not be null");
        if (index < 0 || index >= episodes.size()) throw new IndexOutOfBoundsException("episode index=" + index);
        checkpoint = null;
        clearTimeout();
        VodEpisode target = episodes.get(index);
        if (policy == StartPolicy.FRESH || state.getEpisode() == null
                || !target.getIdentity().equals(state.getEpisode().getIdentity())
                || !target.getResolverUrl().equals(state.getEpisode().getResolverUrl())) overrideFormat = false;
        policy = normalizeStartPolicy(index, policy);
        // Switching sources changes the route identity but keeps the viewer's episode choices.
        if (policy != StartPolicy.KEEP_CURRENT_POSITION || state.getEpisode() == null) openingSuppressed = false;
        if (policy == StartPolicy.KEEP_CURRENT_POSITION && !preserveControls) {
            EngineSnapshot snapshot = session.snapshot();
            preserveControls(!playWhenReady, snapshot.getSpeed());
        }
        if (policy != StartPolicy.KEEP_CURRENT_POSITION) {
            skipOpeningDisabled = skipEndingDisabled = false;
            preserveControls = false;
            playWhenReady = true;
        }
        long currentPosition = state.getEpisode() == null ? -1 : currentPosition();
        long currentRequest = ++requestId;
        boolean changed = state.getEpisode() != null && (!target.getSiteKey().equals(state.getEpisode().getSiteKey())
                || !target.getFlag().equals(state.getEpisode().getFlag()));
        boolean keep = policy == StartPolicy.KEEP_CURRENT_POSITION;
        // A working route can keep rendering during resolution. New episodes and failed
        // sessions must still stop immediately. Reject all events from the old attempt.
        // During a second request the state already names the pending route, not the rendering one.
        boolean continuing = keep && playbackAllowed && holdingSource;
        boolean handoff = keep && (changed || continuing);
        holdingSource = handoff && playbackAllowed && (continuing || acceptingSession && hasWorkingSource());
        seekDuringHandoff = continuing && seekDuringHandoff;
        played = false;
        metrics.begin(handoff);
        pendingRequestId = currentRequest;
        parsing = false;
        acceptingSession = false;
        attemptPrepared = false;
        cancelResolve();
        if (!holdingSource) stopPrevious();
        if (closed || currentRequest != requestId) return;
        VodEpisode episode = episodes.get(index);
        long preserved = preservedPosition(episode, policy);
        long startPosition = startPosition(policy, resumePosition(episode), currentPosition, preserved);
        // On first selection KEEP_CURRENT_POSITION falls back to history when there is no engine yet.
        boolean fromHistory = policy == StartPolicy.RESUME_SAVED || (keep && preserved < 0 && currentPosition < 0);
        boolean saved = fromHistory && resumePosition(episode) > 0 && resumeDuration > 0;
        if (saved) resumeOrSeekPosition = startPosition;
        else if (!keep) resumeOrSeekPosition = 0;
        boolean protect = saved || handoff || keep && resumeGuard.pending();
        resumeGuard.start(protect ? startPosition : 0, saved ? resumeDuration : lastDuration, saved || changed || continuing);
        if (!keep) lastDuration = 0;
        clearPreservedPosition();
        publish(new VodPlaybackState(VodPlaybackPhase.RESOLVING, episode, index, startPosition, -1, null));
        if (closed || currentRequest != requestId) return;
        try {
            ResolveHandle handle = resolver.resolve(new ResolveRequest(currentRequest, episode.getSiteKey(), episode.getFlag(), episode.getResolverUrl()), new PlaybackResolver.Callback() {
                @Override public void onParsing() { beginParsing(currentRequest); }
                @Override public void onResolved(ResolveResult result) { applyResolved(currentRequest, episode, index, startPosition, result); }
                @Override public void onFailure(ResolveFailure failure) { applyFailure(currentRequest, episode, index, failure); }
            });
            if (handle == null) throw new IllegalStateException("resolver returned no handle");
            if (handle.getRequestId() != currentRequest) {
                handle.cancel();
                throw new IllegalStateException("resolver returned a handle for another request");
            }
            if (closed || requestId != currentRequest) handle.cancel();
            else if (state.getPhase() == VodPlaybackPhase.RESOLVING) resolveHandle = handle;
        } catch (Throwable error) {
            if (!closed && requestId == currentRequest && state.getPhase() == VodPlaybackPhase.RESOLVING) {
                pendingRequestId = 0;
                publish(new VodPlaybackState(VodPlaybackPhase.ERROR, episode, index, startPosition, -1, error));
            }
        }
    }

    private void stopPrevious() {
        holdingSource = false;
        try { session.stop(); }
        catch (RuntimeException error) { ThreadPools.log(error, "Previous playback stop failed."); }
    }

    private synchronized void beginParsing(long request) {
        if (pendingRequestId != request || requestId != request || closed) return;
        metrics.parsing();
        parsing = true;
        clearTimeout();
    }

    public synchronized VodEpisode adjacent(boolean reverse) {
        int index = state.getEpisodeIndex();
        if (index < 0 || index >= episodes.size() || state.getEpisode() == null || !sameEpisodeRoute(state.getEpisode(), episodes.get(index))) return null;
        int next = index + (reverse ? -1 : 1);
        return next >= 0 && next < episodes.size() ? episodes.get(next) : null;
    }

    public synchronized boolean next() {
        if (state.getEpisodeIndex() < 0) return false;
        int target = state.getEpisodeIndex() + 1;
        if (target < 0 || target >= episodes.size()) return false;
        play(target, StartPolicy.RESUME_SAVED);
        return true;
    }

    public synchronized boolean previous() {
        int target = state.getEpisodeIndex() - 1;
        if (target < 0 || target >= episodes.size()) return false;
        play(target, StartPolicy.RESUME_SAVED);
        return true;
    }

    public synchronized boolean replay() {
        if (state.getEpisodeIndex() < 0) return false;
        play(state.getEpisodeIndex(), StartPolicy.FRESH);
        return true;
    }

    public synchronized boolean reload() {
        if (state.getEpisodeIndex() < 0) return false;
        play(state.getEpisodeIndex(), StartPolicy.KEEP_CURRENT_POSITION);
        return true;
    }

    public synchronized boolean reload(String format) {
        if (state.getEpisodeIndex() < 0) return false;
        overrideFormat = true;
        recoveryFormat = format;
        return reload();
    }

    public synchronized void play() {
        requireOpen();
        boolean changed = !playWhenReady;
        VodPlaybackState previous = state;
        playWhenReady = true;
        if (state.getPhase() == VodPlaybackPhase.ENDED) { replay(); return; }
        updateTimeout(state.getPhase());
        if ((acceptingSession || holdingSource) && playbackAllowed) session.play();
        if (changed) publishLoadingIntent(previous);
    }

    public synchronized boolean wantsPlayback() { return playWhenReady; }

    public synchronized VodPlaybackCheckpoint checkpoint() {
        if (checkpoint != null) return checkpoint;
        if (closed) return new VodPlaybackCheckpoint(state.getEpisode(), state.getPosition(), state.getDuration(), resumeSpeed, playWhenReady);
        EngineSnapshot snapshot = EngineSnapshot.EMPTY;
        long position = state.getPosition();
        try {
            position = currentPosition();
            EngineSnapshot candidate = session.snapshot();
            PlaybackState playback = session.state();
            if (candidate != null && playback.getItem() != null && state.getEpisode() != null
                    && candidate.getSessionId() == playback.getSessionId()
                    && playback.getItem().getIdentity().equals(state.getEpisode().getIdentity())) snapshot = candidate;
        } catch (RuntimeException error) {
            ThreadPools.log(error, "Playback checkpoint used last known progress.");
        }
        long duration = snapshot.getDuration() > 0 ? snapshot.getDuration() : state.getDuration();
        return new VodPlaybackCheckpoint(state.getEpisode(), position, duration,
                preserveControls ? resumeSpeed : snapshot.getSpeed(), playWhenReady,
                snapshot.getVideoWidth() > 0 && snapshot.getVideoHeight() > 0 ? snapshot.getRenderedFrames() : -1);
    }

    /** Business suspension precedes native teardown, so lifecycle ordering cannot discard the handoff. */
    public synchronized void suspend() {
        requireOpen();
        if (state.getPhase() == VodPlaybackPhase.SUSPENDED) return;
        checkpoint = checkpoint();
        if (checkpoint.getEpisode() != null) {
            preservePosition(checkpoint.getEpisode().getIdentity(), checkpoint.getPosition());
            preserveControls(!checkpoint.wantsPlayback(), checkpoint.getSpeed());
        }
        playbackAllowed = false;
        acceptingSession = false;
        attemptPrepared = false;
        pendingRequestId = 0;
        cancelResolve();
        publish(new VodPlaybackState(VodPlaybackPhase.SUSPENDED, state.getEpisode(), state.getEpisodeIndex(),
                checkpoint.getPosition(), checkpoint.getDuration(), null));
    }

    public synchronized void setPlaybackAllowed(boolean allowed) {
        requireOpen();
        if (playbackAllowed == allowed) return;
        playbackAllowed = allowed;
        if (allowed) updateTimeout(state.getPhase());
        else clearTimeout();
        // Another playback owner can release the delegate before Activity teardown/recreation.
        if (session.state().getPhase() == PlaybackPhase.RELEASED) return;
        if (!allowed) session.pause();
        else if ((acceptingSession || holdingSource) && playWhenReady) session.play();
    }

    /** Starts a new film without retaining the previous film's resume state. */
    public synchronized void reset() {
        stop();
        episodes.clear();
        overrideFormat = false;
        recoveryFormat = null;
        resumeEpisodeId = "";
        resumeDuration = resumePosition = opening = lastDuration = resumeOrSeekPosition = 0;
        resumeGuard.start(0, 0, false);
        openingSuppressed = false;
        skipOpeningDisabled = skipEndingDisabled = false;
        preserveControls = false;
        checkpoint = null;
        playWhenReady = true;
        publish(VodPlaybackState.IDLE);
    }

    public synchronized void pause() {
        requireOpen();
        boolean changed = playWhenReady;
        VodPlaybackState previous = state;
        playWhenReady = false;
        updateTimeout(state.getPhase());
        if (acceptingSession || holdingSource) session.pause();
        if (changed) publishLoadingIntent(previous);
    }

    private void publishLoadingIntent(VodPlaybackState previous) {
        // Engines can stay in the same loading phase when the play intent changes.
        if (state != previous || !previous.getPhase().isLoading()) return;
        publish(new VodPlaybackState(previous.getPhase(), previous.getEpisode(), previous.getEpisodeIndex(),
                previous.getPosition(), previous.getDuration(), previous.getError()));
    }

    synchronized void respectResumedCredits(long duration, long ending) {
        if (resumeOrSeekPosition > 0 && ending > 0 && ending <= duration / 2) {
            if (resumeOrSeekPosition >= duration - ending && resumeOrSeekPosition <= duration) skipEndingDisabled = true;
            resumeOrSeekPosition = 0;
        }
    }

    synchronized boolean skipDisabled(boolean opening) {
        return opening ? skipOpeningDisabled : skipEndingDisabled;
    }

    synchronized void setSkipDisabled(boolean opening, boolean disabled) {
        if (opening) skipOpeningDisabled = disabled;
        else {
            resumeOrSeekPosition = 0;
            skipEndingDisabled = disabled;
        }
    }

    synchronized boolean isOpeningSuppressed() {
        return openingSuppressed;
    }

    // Manual seeks survive a subtitle or decoder reload, unlike an automatic chapter skip.
    synchronized void seekByUser(long position) {
        requireOpen();
        resumeOrSeekPosition = Math.max(0, position);
        if (acceptingSession || state.getPhase() == VodPlaybackPhase.RESOLVING) openingSuppressed = true;
        seekTo(position);
    }

    public synchronized void seekTo(long position) {
        requireOpen();
        resumeGuard.start(0, 0, false);
        metrics.resetSample();
        if (acceptingSession) session.seekTo(position);
        else if (state.getPhase() == VodPlaybackPhase.RESOLVING) {
            seekDuringHandoff = true;
            publish(new VodPlaybackState(VodPlaybackPhase.RESOLVING, state.getEpisode(), state.getEpisodeIndex(),
                    Math.max(position, 0), state.getDuration(), null));
        }
    }

    public synchronized void stop() {
        requireOpen();
        long stoppedPosition = state.getPosition();
        try { stoppedPosition = currentPosition(); }
        catch (RuntimeException ignored) { /* A failed engine must still be stopped. */ }
        holdingSource = false;
        long stoppingRequest = ++requestId;
        pendingRequestId = 0;
        acceptingSession = false;
        attemptPrepared = false;
        cancelResolve();
        clearPreservedPosition();
        try {
            session.stop();
        } catch (RuntimeException error) {
            ThreadPools.log(error, "Vod playback session stop failed.");
        }
        if (!closed && requestId == stoppingRequest && state.getPhase() != VodPlaybackPhase.STOPPED) {
            publish(new VodPlaybackState(VodPlaybackPhase.STOPPED, state.getEpisode(), state.getEpisodeIndex(), stoppedPosition, state.getDuration(), null));
        }
    }

    public synchronized VodPlaybackState state() {
        return state;
    }

    public synchronized long generation() { return requestId; }

    /** Returns the prepared item URL for the current attempt, or null if resolution/prepare never started. */
    public synchronized String currentMediaUrl() {
        if (closed || !attemptPrepared || state.getEpisode() == null) return null;
        PlaybackState playback = session.state();
        if (playback == null || playback.getItem() == null) return null;
        return state.getEpisode().getIdentity().equals(playback.getItem().getIdentity())
                ? playback.getItem().getUrl() : null;
    }

    public synchronized long currentPosition() {
        if (closed) return state.getPosition();
        if (holdingSource) return handoffPosition(state.getPosition());
        long snapshot = sessionSnapshotPosition();
        return resumeGuard.protect(snapshot >= 0 ? snapshot : state.getPosition());
    }

    private long handoffPosition(long fallback) {
        if (!holdingSource || seekDuringHandoff) return fallback;
        PlaybackState playback = session.state();
        long position = Math.max(fallback, playback.getPosition());
        try {
            EngineSnapshot live = session.snapshot();
            if (live != null && live.getSessionId() == playback.getSessionId()) {
                position = Math.max(position, live.getPosition());
            }
        } catch (RuntimeException ignored) {
            // The old engine can already be tearing down. Keep its last reported position.
        }
        return position;
    }

    public synchronized Subscription observe(VodPlaybackObserver observer) {
        requireOpen();
        if (observer == null) throw new IllegalArgumentException("observer must not be null");
        observers.add(observer);
        try {
            observer.onVodPlaybackState(state);
        } catch (RuntimeException ignored) {
        }
        return () -> removeObserver(observer);
    }

    private synchronized void removeObserver(VodPlaybackObserver observer) {
        observers.remove(observer);
    }

    private synchronized void applyResolved(long expectedRequest, VodEpisode episode, int index, long startPosition, ResolveResult resolved) {
        if (closed || expectedRequest != requestId || pendingRequestId != expectedRequest) return;
        pendingRequestId = 0;
        resolveHandle = null;
        // A seek can arrive while resolution is pending, before an engine exists.
        startPosition = state.getPosition();
        if (resolved == null || resolved.getRequestId() != requestId) {
            publish(new VodPlaybackState(VodPlaybackPhase.ERROR, episode, index, startPosition, -1, new IllegalStateException("resolver returned an invalid result")));
            return;
        }
        metrics.resolved();
        boolean restore = preserveControls;
        float speed = resumeSpeed;
        preserveControls = false;
        try {
            long latest = handoffPosition(startPosition);
            if (latest > startPosition) resumeGuard.start(latest, lastDuration, true);
            startPosition = latest;
            boolean play = playWhenReady && playbackAllowed;
            PlaybackItem item = resolved.getPrepared() == null
                    ? itemFactory.create(episode, resolved.getResult(), startPosition).withPlayWhenReady(play)
                    : resolved.getPrepared().forEpisode(episode.getIdentity(), startPosition, play);
            if (overrideFormat) item = item.withFormat(recoveryFormat);
            if (closed || expectedRequest != requestId) return;
            boolean replace = holdingSource;
            holdingSource = false;
            acceptingSession = true;
            attemptPrepared = true;
            if (replace) session.replaceMedia(item);
            else session.prepare(item);
            if (!closed && expectedRequest == requestId && restore) {
                session.setSpeed(speed);
                if (!playWhenReady || !playbackAllowed) session.pause();
            }
        } catch (Throwable error) {
            if (!closed && expectedRequest == requestId) publishPrepareErrorIfNeeded(episode, index, startPosition, error);
        }
    }

    private synchronized void applyFailure(long expectedRequest, VodEpisode episode, int index, ResolveFailure failure) {
        if (closed || expectedRequest != requestId || pendingRequestId != expectedRequest) return;
        pendingRequestId = 0;
        resolveHandle = null;
        if (failure == null || failure.getRequestId() != requestId) {
            publish(new VodPlaybackState(VodPlaybackPhase.ERROR, episode, index, state.getPosition(), state.getDuration(), new IllegalStateException("resolver returned an invalid failure")));
            return;
        }
        publish(new VodPlaybackState(VodPlaybackPhase.ERROR, episode, index, state.getPosition(), state.getDuration(), failure.getCause()));
    }

    private void publishPrepareErrorIfNeeded(VodEpisode episode, int index, long position, Throwable error) {
        if (state.getPhase() == VodPlaybackPhase.ERROR && state.getError() == error) return;
        publish(new VodPlaybackState(VodPlaybackPhase.ERROR, episode, index, position, state.getDuration(), error));
    }

    private synchronized void onSessionState(PlaybackState playback) {
        if (!closed && playback != null && playback.getPhase() == PlaybackPhase.RELEASED && state.getEpisode() != null) {
            if (state.getPhase() == VodPlaybackPhase.SUSPENDED) return;
            // Cast can take the engine while a resolver is still running, including
            // before the first prepare. Its late result must not revive that owner.
            long position = state.getPosition();
            long duration = state.getDuration();
            if (holdingSource && !seekDuringHandoff) position = Math.max(position, playback.getPosition());
            if (acceptingSession && playback.getItem() != null
                    && playback.getItem().getIdentity().equals(state.getEpisode().getIdentity())) {
                position = playback.getPosition();
                duration = playback.getDuration();
                preserveControls(!playWhenReady, session.snapshot().getSpeed());
            }
            acceptingSession = false;
            pendingRequestId = 0;
            cancelResolve();
            checkpoint = new VodPlaybackCheckpoint(state.getEpisode(), position, duration, resumeSpeed, playWhenReady);
            publish(new VodPlaybackState(VodPlaybackPhase.SUSPENDED, state.getEpisode(), state.getEpisodeIndex(), position, duration, null));
            return;
        }
        if (closed || !acceptingSession || playback == null || playback.getItem() == null || state.getEpisode() == null) return;
        if (!playback.getItem().getIdentity().equals(state.getEpisode().getIdentity())) return;
        if (state.getPhase() == VodPlaybackPhase.RESOLVING && playback.getPhase() != PlaybackPhase.PREPARING) return;
        publish(new VodPlaybackState(map(playback.getPhase()), state.getEpisode(), state.getEpisodeIndex(), playback.getPosition(), playback.getDuration(), playback.getError()));
    }

    private VodPlaybackPhase map(PlaybackPhase phase) {
        switch (phase) {
            case IDLE: return VodPlaybackPhase.IDLE;
            case PREPARING: return VodPlaybackPhase.PREPARING;
            case BUFFERING: return VodPlaybackPhase.BUFFERING;
            case READY: return VodPlaybackPhase.READY;
            case PAUSED: return VodPlaybackPhase.PAUSED;
            case ENDED: return VodPlaybackPhase.ENDED;
            case ERROR: return VodPlaybackPhase.ERROR;
            case STOPPED: return VodPlaybackPhase.STOPPED;
            case RELEASED: return VodPlaybackPhase.RELEASED;
            default: throw new IllegalStateException("Unsupported playback phase: " + phase);
        }
    }

    private long startPosition(StartPolicy policy, long saved, long current, long preserved) {
        switch (policy) {
            case KEEP_CURRENT_POSITION: return Math.max(openingSuppressed || skipOpeningDisabled ? 0 : opening, preserved >= 0 ? preserved : current >= 0 ? current : saved);
            case RESUME_SAVED: return Math.max(opening, Math.max(saved, 0));
            default: return opening;
        }
    }

    private long sessionSnapshotPosition() {
        if (!acceptingSession) return -1;
        PlaybackState playback = session.state();
        if (playback == null || playback.getItem() == null || state.getEpisode() == null) return -1;
        if (!playback.getItem().getIdentity().equals(state.getEpisode().getIdentity())) return -1;
        EngineSnapshot snapshot = session.snapshot();
        if (snapshot == null || snapshot.getSessionId() != playback.getSessionId()) return -1;
        return snapshot.getPosition();
    }

    private long resumePosition(VodEpisode episode) {
        return episode.getIdentity().equals(resumeEpisodeId) ? resumePosition : 0;
    }

    private long preservedPosition(VodEpisode episode, StartPolicy policy) {
        if (!hasPreservedPosition) return -1;
        if (policy == StartPolicy.KEEP_CURRENT_POSITION) return preservedPosition;
        return episode.getIdentity().equals(preservedEpisodeId) ? preservedPosition : -1;
    }

    private void clearPreservedPosition() {
        hasPreservedPosition = false;
        preservedEpisodeId = "";
        preservedPosition = 0;
    }

    private void cancelResolve() {
        ResolveHandle previous = resolveHandle;
        resolveHandle = null;
        try {
            if (previous != null) previous.cancel();
        } catch (RuntimeException error) {
            ThreadPools.log(error, "Vod playback resolve cancel failed.");
        }
    }

    private int indexOfEpisode(VodEpisode episode, int previousIndex) {
        if (episode == null) return -1;
        if (previousIndex >= 0 && previousIndex < episodes.size()
                && sameEpisodeRoute(episodes.get(previousIndex), episode)) return previousIndex;
        int identityMatch = -1;
        boolean ambiguous = false;
        for (int i = 0; i < episodes.size(); i++) {
            VodEpisode candidate = episodes.get(i);
            if (!candidate.getIdentity().equals(episode.getIdentity())) continue;
            if (sameEpisodeRoute(candidate, episode)) return i;
            if (identityMatch >= 0) ambiguous = true;
            identityMatch = i;
        }
        // A refreshed address can retain its episode identity. Duplicate labels
        // require a matching route so that reload cannot silently pick another cut.
        return ambiguous ? -1 : identityMatch;
    }

    private boolean sameEpisodeRoute(VodEpisode first, VodEpisode second) {
        return first.getIdentity().equals(second.getIdentity())
                && first.getResolverUrl().equals(second.getResolverUrl());
    }

    private VodPlaybackState withCurrentEpisodeIndex(VodPlaybackState value) {
        int index = indexOfEpisode(value.getEpisode(), value.getEpisodeIndex());
        if (index == value.getEpisodeIndex()) return value;
        return new VodPlaybackState(value.getPhase(), value.getEpisode(), index,
                value.getPosition(), value.getDuration(), value.getError());
    }

    private void publish(VodPlaybackState next) {
        if (holdingSource && (next.getPhase() == VodPlaybackPhase.ERROR || next.getPhase() == VodPlaybackPhase.SUSPENDED)) {
            long owner = requestId;
            if (next.getPhase() == VodPlaybackPhase.ERROR) {
                long position = handoffPosition(next.getPosition());
                resumeGuard.start(position, lastDuration, true);
                next = new VodPlaybackState(next.getPhase(), next.getEpisode(), next.getEpisodeIndex(),
                        position, next.getDuration(), next.getError());
            }
            stopPrevious();
            if (closed || owner != requestId) return;
        }
        next = withCurrentEpisodeIndex(next);
        state = next;
        metrics.phase(next.getPhase());
        if (next.getPhase() == VodPlaybackPhase.READY) played = true;
        if (next.getPhase() == VodPlaybackPhase.READY && next.getDuration() > 0 && !resumeGuard.pending()) lastDuration = next.getDuration();
        updateTimeout(next.getPhase());
        for (VodPlaybackObserver observer : new LinkedHashSet<>(observers)) {
            if (state != next) break;
            try {
                observer.onVodPlaybackState(next);
            } catch (RuntimeException ignored) {
                // State remains authoritative; one presentation observer cannot
                // interrupt resolver/session callbacks or other observers.
            }
        }
    }

    private void requireOpen() {
        if (closed) throw new IllegalStateException("coordinator is closed");
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        clearTimeout();
        cancelResolve();
        try {
            sessionSubscription.cancel();
        } catch (RuntimeException error) {
            ThreadPools.log(error, "Vod playback session subscription cancel failed.");
        }
        try {
            session.release();
        } catch (RuntimeException error) {
            ThreadPools.log(error, "Vod playback session release failed.");
        }
        publish(new VodPlaybackState(VodPlaybackPhase.RELEASED, state.getEpisode(), state.getEpisodeIndex(), state.getPosition(), state.getDuration(), null));
        observers.clear();
    }
}
