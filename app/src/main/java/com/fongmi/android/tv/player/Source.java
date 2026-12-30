package com.fongmi.android.tv.player;

import android.net.Uri;
import android.text.TextUtils;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.bean.Channel;
import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.player.extractor.Force;
import com.fongmi.android.tv.player.extractor.JianPian;
import com.fongmi.android.tv.player.extractor.Proxy;
import com.fongmi.android.tv.player.extractor.Push;
import com.fongmi.android.tv.player.extractor.Strm;
import com.fongmi.android.tv.player.extractor.TVBus;
import com.fongmi.android.tv.player.extractor.Thunder;
import com.fongmi.android.tv.player.extractor.Video;
import com.fongmi.android.tv.player.extractor.Youtube;
import com.fongmi.android.tv.player.extractor.ZLive;
import com.fongmi.android.tv.utils.ThreadPools;
import com.fongmi.android.tv.utils.UrlUtil;
import com.github.catvod.net.HttpCallScope;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public class Source {

    private static final int MAX_PARSE_CACHE_SIZE = 64;

    private final List<Extractor> extractors;
    private final Map<String, CachedEpisodes> parseCache;
    private final Set<Future<?>> preloadTasks = Collections.synchronizedSet(new HashSet<>());
    private final java.util.concurrent.atomic.AtomicLong preloadGeneration = new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong playbackGeneration = new java.util.concurrent.atomic.AtomicLong();
    private final Object playbackLock = new Object();
    private volatile Extractor activeExtractor;

    private static class Loader {
        static volatile Source INSTANCE = new Source();
    }

    public static Source get() {
        return Loader.INSTANCE;
    }

    public Source() {
        this(java.util.Arrays.asList(new Force(), new Thunder(), new JianPian(), new Proxy(),
                new Push(), new Strm(), new TVBus(), new Video(), new Youtube(), new ZLive()));
    }

    Source(List<Extractor> extractors) {
        this.extractors = new ArrayList<>(extractors);
        parseCache = Collections.synchronizedMap(new LinkedHashMap<String, CachedEpisodes>(MAX_PARSE_CACHE_SIZE, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, CachedEpisodes> eldest) {
                return size() > MAX_PARSE_CACHE_SIZE;
            }
        });
    }

    private Extractor getExtractor(String url) {
        Uri uri = UrlUtil.uri(UrlUtil.stripTag(url));
        for (Extractor extractor : extractors) if (extractor.match(uri)) return extractor;
        return null;
    }

    private ParseTask getTask(Episode episode, int index) {
        if (episode == null || TextUtils.isEmpty(episode.getUrl())) return null;
        String url = episode.getUrl();
        if (Thunder.Parser.match(url)) return new ParseTask(index, url, Thunder.Parser.get(url));
        if (Youtube.Parser.match(url)) return new ParseTask(index, url, Youtube.Parser.get(url));
        return null;
    }

    public void parse(List<Flag> flags) throws Exception {
        if (flags == null || flags.isEmpty()) return;
        long generation = preloadGeneration.get();
        ExecutorService executor = ThreadPools.preloadParse();
        for (Flag flag : flags) {
            if (Thread.currentThread().isInterrupted() || generation != preloadGeneration.get()) throw new InterruptedException();
            if (flag == null || flag.getEpisodes() == null || flag.getEpisodes().isEmpty()) continue;
            List<Episode> originals = new ArrayList<>(flag.getEpisodes());
            Map<String, ParseTask> tasks = new LinkedHashMap<>();
            Map<Integer, List<Episode>> replacements = new HashMap<>();
            for (int i = 0; i < originals.size(); i++) {
                Episode episode = originals.get(i);
                String url = episode == null ? "" : episode.getUrl();
                // Share work only within this flag. Each occurrence needs its own mutable episodes.
                ParseTask pending = tasks.get(url);
                if (pending != null) {
                    pending.indices.add(i);
                    continue;
                }
                List<Episode> cached = getCachedEpisodes(url);
                if (cached != null) {
                    replacements.put(i, cached);
                    continue;
                }
                ParseTask task = getTask(episode, i);
                if (task == null) continue;
                tasks.put(url, task);
            }
            if (!tasks.isEmpty()) {
                CompletionService<ParsedEpisodes> completed = new ExecutorCompletionService<>(executor);
                List<Future<ParsedEpisodes>> futures = new ArrayList<>(tasks.size());
                for (ParseTask task : tasks.values()) {
                    try {
                        Future<ParsedEpisodes> submitted = completed.submit(HttpCallScope.bind(() -> new ParsedEpisodes(task, task.callable.call())));
                        futures.add(submitted);
                        boolean stale;
                        synchronized (preloadTasks) {
                            stale = generation != preloadGeneration.get();
                            if (!stale) preloadTasks.add(submitted);
                        }
                        if (stale) {
                            cancel(futures);
                            throw new InterruptedException();
                        }
                    } catch (RejectedExecutionException error) {
                        ThreadPools.log(error, "Episode preload queue is full; keeping original episode.");
                    }
                }
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
                for (int i = 0; i < futures.size(); i++) {
                    try {
                        if (Thread.currentThread().isInterrupted() || generation != preloadGeneration.get()) throw new InterruptedException();
                        long remaining = deadline - System.nanoTime();
                        if (remaining <= 0) throw new TimeoutException();
                        Future<ParsedEpisodes> future = completed.poll(remaining, TimeUnit.NANOSECONDS);
                        if (future == null) throw new TimeoutException();
                        preloadTasks.remove(future);
                        ParsedEpisodes parsed = future.get();
                        if (generation != preloadGeneration.get()) throw new InterruptedException();
                        List<Episode> episodes = parsed.episodes;
                        if (episodes != null && !episodes.isEmpty()) {
                            String key = parsed.task.url;
                            putCachedEpisodes(key, episodes);
                            for (int index : parsed.task.indices) {
                                replacements.put(index, copyEpisodes(episodes));
                            }
                        }
                    } catch (Exception e) {
                        if (e instanceof InterruptedException) {
                            cancel(futures);
                            throw e;
                        }
                        if (e instanceof TimeoutException) {
                            cancel(futures);
                            ThreadPools.log(e, "Episode preload parse timed out.");
                            break;
                        }
                        Throwable error = e instanceof ExecutionException && e.getCause() != null ? e.getCause() : e;
                        ThreadPools.log(error, "Episode preload parse failed.");
                    }
                }
            }
            if (generation != preloadGeneration.get()) throw new InterruptedException();
            if (replacements.isEmpty()) continue;
            flag.getEpisodes().clear();
            for (int i = 0; i < originals.size(); i++) {
                List<Episode> episodes = replacements.get(i);
                if (episodes != null) flag.getEpisodes().addAll(episodes);
                else flag.getEpisodes().add(originals.get(i));
            }
        }
    }

    private void cancel(List<? extends Future<?>> futures) {
        for (Future<?> future : futures) {
            preloadTasks.remove(future);
            ThreadPools.cancel(ThreadPools.preloadParse(), future);
        }
    }

    public String fetch(Result result) throws Exception {
        String url = result.getUrl().v();
        String resolved = fetch(url, result::setParse);
        if (JianPian.supports(UrlUtil.scheme(url))) result.useLocalPlayback();
        return resolved;
    }

    public String fetchForDownload(Result result) throws Exception {
        String url = result.getUrl().v();
        // These wrappers are stateless and do not own playback services.
        for (int depth = 0; depth < 4; depth++) {
            Extractor extractor = getExtractor(url);
            if (extractor == null) return url;
            if (!(extractor instanceof Video || extractor instanceof Push
                    || extractor instanceof Proxy || extractor instanceof Strm)) {
                throw new com.fongmi.android.tv.exception.ExtractException(com.fongmi.android.tv.utils.ResUtil.getString(com.fongmi.android.tv.R.string.download_unsupported));
            }
            result.setParse(0);
            String next = extractor.fetch(url);
            if (next.equals(url)) return next;
            url = next;
        }
        throw new com.fongmi.android.tv.exception.ExtractException(com.fongmi.android.tv.utils.ResUtil.getString(com.fongmi.android.tv.R.string.download_unsupported));
    }

    public String fetch(Channel channel) throws Exception {
        return fetch(channel.getCurrent(), channel::setParse);
    }

    private String fetch(String url, java.util.function.Consumer<Integer> parseSetter) throws Exception {
        if (TextUtils.isEmpty(url)) return "";
        HttpCallScope.throwIfCancelled();
        Extractor extractor = getExtractor(url);
        long generation = prepare(extractor);
        if (extractor instanceof JianPian) {
            parseSetter.accept(0);
            return ((JianPian) extractor).fetch(url, () -> generation == playbackGeneration.get());
        }
        return extract(extractor, url, parseSetter);
    }

    static String extract(Extractor extractor, String url, java.util.function.Consumer<Integer> parseSetter) throws Exception {
        if (extractor != null) parseSetter.accept(extractor instanceof Video ? 1 : 0);
        return extractor == null ? url : extractor.fetch(url);
    }

    /** A candidate URL may still fail second-stage parsing. Stateless extraction must
     * not tear down a running local stream until the resolved route is consumed. */
    public static final class Handoff {
        private static final ThreadLocal<Handoff> CURRENT = new ThreadLocal<>();
        private Source owner;
        private Extractor target;
        private long expected;

        public <T> T resolve(Callable<T> work) throws Exception {
            Handoff previous = CURRENT.get();
            CURRENT.set(this);
            try {
                return work.call();
            } finally {
                if (previous == null) CURRENT.remove();
                else CURRENT.set(previous);
            }
        }

        public void commit() throws java.io.InterruptedIOException {
            Source source = owner;
            if (source == null) return;
            owner = null;
            synchronized (source.playbackLock) {
                if (expected != source.playbackGeneration.get()) {
                    throw new java.io.InterruptedIOException("Playback owner changed");
                }
                source.prepare(target);
            }
        }
    }

    long prepare(Extractor extractor) throws java.io.InterruptedIOException {
        synchronized (playbackLock) {
            HttpCallScope.throwIfCancelled();
            Handoff handoff = Handoff.CURRENT.get();
            if (handoff != null && (extractor == null || extractor instanceof Video
                    || extractor instanceof Push || extractor instanceof Proxy || extractor instanceof Strm)) {
                handoff.owner = this;
                handoff.target = extractor;
                handoff.expected = playbackGeneration.get();
                return handoff.expected;
            }
            long generation = playbackGeneration.incrementAndGet();
            Extractor previous = activeExtractor;
            // Only JianPian knows whether two differently wrapped URLs share the same task.
            if (previous != null && !(previous == extractor && extractor instanceof JianPian)) previous.stop();
            activeExtractor = extractor;
            return generation;
        }
    }

    public void cancelPreloads() {
        // Detach the old page's tasks before cancellation can race with new registrations.
        List<Future<?>> pending;
        synchronized (preloadTasks) {
            preloadGeneration.incrementAndGet();
            pending = new ArrayList<>(preloadTasks);
            preloadTasks.clear();
        }
        for (Future<?> future : pending) ThreadPools.cancel(ThreadPools.preloadParse(), future);
    }

    public void stop() {
        cancelPreloads();
        synchronized (playbackLock) {
            stopExtractors();
        }
    }

    private void stopExtractors() {
        playbackGeneration.incrementAndGet();
        extractors.forEach(Extractor::stop);
        activeExtractor = null;
    }

    public Runnable deferStop() {
        long generation = playbackGeneration.get();
        // Cancel at release time, so queued cleanup cannot cancel a new page's preload.
        cancelPreloads();
        return () -> {
            synchronized (playbackLock) {
                if (generation == playbackGeneration.get()) stopExtractors();
            }
        };
    }

    public void exit() {
        cancelPreloads();
        if (extractors == null) return;
        parseCache.clear();
        activeExtractor = null;
        App.execute(() -> extractors.forEach(Extractor::exit));
    }

    public interface Extractor {

        boolean match(Uri uri);

        String fetch(String url) throws Exception;

        void stop();

        void exit();
    }

    private static class ParseTask {

        private final List<Integer> indices = new ArrayList<>(1);
        private final String url;
        private final Callable<List<Episode>> callable;

        public ParseTask(int index, String url, Callable<List<Episode>> callable) {
            indices.add(index);
            this.url = url;
            this.callable = callable;
        }
    }

    private static class ParsedEpisodes {

        private final ParseTask task;
        private final List<Episode> episodes;

        private ParsedEpisodes(ParseTask task, List<Episode> episodes) {
            this.task = task;
            this.episodes = episodes;
        }
    }

    private static final class CachedEpisodes {
        final List<Episode> items;
        final long storedAt;

        CachedEpisodes(List<Episode> items) {
            this.items = items;
            this.storedAt = System.nanoTime();
        }
    }

    private List<Episode> getCachedEpisodes(String url) {
        if (url == null || url.isEmpty()) return null;
        CachedEpisodes cached;
        synchronized (parseCache) {
            cached = parseCache.get(url);
            if (cached == null) return null;
            if (System.nanoTime() - cached.storedAt > TimeUnit.MINUTES.toNanos(2)) {
                parseCache.remove(url);
                return null;
            }
        }
        return copyEpisodes(cached.items);
    }

    private void putCachedEpisodes(String url, List<Episode> episodes) {
        if (url == null || url.isEmpty() || episodes == null || episodes.isEmpty()) return;
        parseCache.put(url, new CachedEpisodes(copyEpisodes(episodes)));
    }

    private List<Episode> copyEpisodes(List<Episode> episodes) {
        List<Episode> copies = new ArrayList<>();
        for (Episode item : episodes) copies.add(Episode.create(item.getName(), item.getDesc(), item.getUrl()));
        return copies;
    }
}
