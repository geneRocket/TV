package com.fongmi.android.tv.player.resolver;

import com.github.catvod.net.HttpCallScope;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.utils.ThreadPools;
import com.github.catvod.utils.Json;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Resolves spider output and optional parser output before a player session is prepared. */
public final class VodPlaybackResolver implements PlaybackResolver, AutoCloseable {

    private final Consumer<Runnable> dispatcher;
    private final Consumer<Result> resultPrepared;
    private final Predicate<Result> useParse;
    private final PlaybackGateway gateway;
    private final ExecutorService executor;
    private final QualitySelection quality = new QualitySelection();
    public QualitySelection quality() { return quality; }

    private final VodBackupResolver backups = new VodBackupResolver();
    public VodBackupResolver backups() { return backups; }

    private final PlaybackSourceResolver sourceResolver = new PlaybackSourceResolver();
    private final Set<Task> tasks = new LinkedHashSet<>();
    private volatile Task activeMediaTask;
    private volatile boolean closed;
    public VodPlaybackResolver(ExecutorService executor, Consumer<Runnable> dispatcher, PlaybackGateway gateway,
                               Consumer<Result> resultPrepared, Predicate<Result> useParse) {
        if (executor == null) throw new IllegalArgumentException("executor must not be null");
        if (dispatcher == null) throw new IllegalArgumentException("dispatcher must not be null");
        if (gateway == null) throw new IllegalArgumentException("gateway must not be null");
        if (resultPrepared == null) throw new IllegalArgumentException("resultPrepared must not be null");
        if (useParse == null) throw new IllegalArgumentException("useParse must not be null");
        this.executor = executor;
        this.dispatcher = dispatcher;
        this.gateway = gateway;
        this.resultPrepared = resultPrepared;
        this.useParse = useParse;
    }

    @Override public ResolveHandle resolve(ResolveRequest request, Callback callback) {
        if (request == null) throw new IllegalArgumentException("request must not be null");
        if (callback == null) throw new IllegalArgumentException("callback must not be null");
        Task task = new Task(request.getRequestId());
        register(task);
        quality.begin(request);
        try {
            Future<?> future = executor.submit(() -> {
                try {
                    Result result = task.calls.call(() -> {
                        Consumer<Result> select = value -> quality.apply(request, value.getUrl());
                        com.fongmi.android.tv.repository.SpiderRepository.PreparedPlayer standby = backups.take(request);
                        return standby != null ? standby.resolve(select) : gateway.resolve(request.getSiteKey(), request.getFlag(), request.getEpisodeUrl(), select);
                    });
                    dispatcher.accept(() -> resolveMedia(task, result, callback));
                } catch (Throwable error) {
                    dispatchFailure(task, callback, error);
                }
            });
            task.setFuture(future);
        } catch (Throwable error) {
            finish(task);
            fail(task, callback, error);
        }
        return task;
    }

    private void resolveMedia(Task task, Result result, Callback callback) {
        if (closed || task.cancelled) {
            finish(task);
            return;
        }
        try {
            if (result == null) throw new IllegalStateException("playback gateway returned null");
            if (!activate(task)) return;
            resultPrepared.accept(result);
            if (closed || task.cancelled) {
                finish(task);
                return;
            }
            boolean needsParse = result.getParse(1) == 1 || result.getJx() == 1;
            if (needsParse) callback.onParsing();
            sourceResolver.resolve(result, useParse.test(result), false, new PlaybackSourceResolver.Callback() {
                @Override public void onResolved(ResolvedMedia media) {
                    if (closed || task.cancelled) {
                        finish(task);
                        return;
                    }
                    finish(task);
                    Result direct = Result.empty();
                    direct.setUrl(media.getUrl());
                    direct.setHeader(Json.toObject(media.getHeaders()));
                    direct.setFormat(media.getFormat());
                    direct.setDrm(media.getDrm());
                    direct.setSubs(media.getSubtitles());
                    direct.setFlag(result.getFlag());
                    direct.setDanmaku(result.getDanmaku());
                    direct.setParse(0);
                    notifyResolved(task, callback, new ResolveResult(task.requestId, direct));
                }

                @Override public void onFailure() {
                    finish(task);
                    fail(task, callback, new ParseFailureException("playback parse failed"));
                }
            });
        } catch (Throwable error) {
            finish(task);
            fail(task, callback, error);
        }
    }

    private void dispatchFailure(Task task, Callback callback, Throwable error) {
        try {
            dispatcher.accept(() -> {
                finish(task);
                fail(task, callback, error);
            });
        } catch (Throwable dispatchError) {
            finish(task);
            fail(task, callback, dispatchError);
        }
    }

    private void fail(Task task, Callback callback, Throwable error) {
        if (!closed && !task.cancelled) {
            try {
                callback.onFailure(new ResolveFailure(task.requestId, error));
            } catch (RuntimeException callbackError) {
                ThreadPools.log(callbackError, "Vod playback failure callback failed.");
            }
        }
    }

    private void notifyResolved(Task task, Callback callback, ResolveResult result) {
        if (closed || task.cancelled) return;
        try {
            callback.onResolved(result);
        } catch (RuntimeException callbackError) {
            ThreadPools.log(callbackError, "Vod playback resolved callback failed.");
        }
    }

    private synchronized void finish(Task task) {
        tasks.remove(task);
        if (activeMediaTask == task) activeMediaTask = null;
    }

    private synchronized boolean activate(Task task) {
        if (closed || task.cancelled || !tasks.contains(task)) return false;
        if (activeMediaTask != null && activeMediaTask != task) cancelLocked(activeMediaTask);
        activeMediaTask = task;
        return true;
    }

    private synchronized void cancel(Task task) {
        cancelLocked(task);
    }

    private void cancelLocked(Task task) {
        if (task == null) return;
        task.cancelled = true;
        task.calls.close();
        tasks.remove(task);
        if (task.future != null) task.future.cancel(true);
        if (activeMediaTask == task) {
            activeMediaTask = null;
            sourceResolver.cancel();
        }
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        for (Task task : new LinkedHashSet<>(tasks)) cancel(task);
        backups.close();
        sourceResolver.close();
        executor.shutdownNow();
    }

    private synchronized void register(Task task) {
        if (closed) throw new IllegalStateException("resolver is closed");
        tasks.add(task);
    }

    private final class Task implements ResolveHandle {
        private final HttpCallScope calls = new HttpCallScope();
        private final long requestId;
        private volatile boolean cancelled;
        private volatile Future<?> future;
        private Task(long requestId) { this.requestId = requestId; }
        private void setFuture(Future<?> future) {
            this.future = future;
            if (cancelled) future.cancel(true);
        }
        @Override public long getRequestId() { return requestId; }
        @Override public void cancel() { VodPlaybackResolver.this.cancel(this); }
    }

    /** Signals that second-stage URL parsing failed (as opposed to spider/network errors). */
    public static final class ParseFailureException extends IllegalStateException {
        public ParseFailureException(String message) { super(message); }
    }
}
