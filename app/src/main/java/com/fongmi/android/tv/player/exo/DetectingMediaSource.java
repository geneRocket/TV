package com.fongmi.android.tv.player.exo;

import android.net.Uri;

import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Timeline;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.datasource.TransferListener;
import androidx.media3.exoplayer.source.CompositeMediaSource;
import androidx.media3.exoplayer.source.LoadEventInfo;
import androidx.media3.exoplayer.source.MediaLoadData;
import androidx.media3.exoplayer.source.MediaPeriod;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.upstream.Allocator;
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy;
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy;
import androidx.media3.exoplayer.upstream.Loader;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/** Delay source selection until the first HTTP response is available on the loader thread. */
final class DetectingMediaSource extends CompositeMediaSource<Void> implements Loader.Callback<DetectingMediaSource.Probe> {
    private final MediaItem item;
    private final HttpDataSource.Factory http;
    private final Function<DataSource.Factory, MediaSource.Factory> factory;
    private final LoadErrorHandlingPolicy errors = new DefaultLoadErrorHandlingPolicy();
    private Loader loader;
    private Probe probe;
    private MediaSource child;

    DetectingMediaSource(MediaItem item, HttpDataSource.Factory http,
                         Function<DataSource.Factory, MediaSource.Factory> factory) {
        this.item = item;
        this.http = http;
        this.factory = factory;
    }

    @Override public MediaItem getMediaItem() { return item; }

    @Override protected void prepareSourceInternal(TransferListener listener) {
        super.prepareSourceInternal(listener);
        loader = new Loader("MediaProbe");
        probe = new Probe(item.localConfiguration.uri, http.createDataSource());
        if (listener != null) probe.source.addTransferListener(listener);
        loader.startLoading(probe, this, errors.getMinimumLoadableRetryCount(C.DATA_TYPE_MANIFEST));
    }

    @Override public void onLoadCompleted(Probe loaded, long elapsed, long duration) {
        // Once the child owns the stream it manages its own loading threads.
        loader.release();
        loader = null;
        MediaItem detected = item.buildUpon().setMimeType(loaded.mime).build();
        child = factory.apply(() -> new FirstRead(loaded, http.createDataSource())).createMediaSource(detected);
        prepareChildSource(null, child);
    }

    @Override public void onLoadCanceled(Probe pending, long elapsed, long duration, boolean released) {}

    @Override public Loader.LoadErrorAction onLoadError(Probe failed, long elapsed, long duration, IOException error, int count) {
        if (error instanceof HttpDataSource.InvalidContentTypeException) return Loader.DONT_RETRY_FATAL;
        // Retry like any other load; one dropped request must not end Exo playback.
        LoadErrorHandlingPolicy.LoadErrorInfo info = new LoadErrorHandlingPolicy.LoadErrorInfo(
                new LoadEventInfo(LoadEventInfo.getNewId(), new DataSpec(failed.uri), elapsed),
                new MediaLoadData(C.DATA_TYPE_MANIFEST), error, count);
        long delay = errors.getRetryDelayMsFor(info);
        if (delay == C.TIME_UNSET || count > errors.getMinimumLoadableRetryCount(C.DATA_TYPE_MANIFEST)) {
            return Loader.DONT_RETRY_FATAL;
        }
        return Loader.createRetryAction(false, delay);
    }

    @Override public void maybeThrowSourceInfoRefreshError() throws IOException {
        if (loader != null) loader.maybeThrowError();
        super.maybeThrowSourceInfoRefreshError();
    }

    @Override protected void onChildSourceInfoRefreshed(Void id, MediaSource source, Timeline timeline) {
        refreshSourceInfo(timeline);
    }

    @Override public MediaPeriod createPeriod(MediaPeriodId id, Allocator allocator, long startUs) {
        return child.createPeriod(id, allocator, startUs);
    }

    @Override public void releasePeriod(MediaPeriod period) {
        child.releasePeriod(period);
    }

    @Override protected void releaseSourceInternal() {
        if (loader != null) loader.release(probe::discard);
        else probe.discard();
        super.releaseSourceInternal();
        child = null;
        loader = null;
        probe = null;
    }

    static final class Probe implements Loader.Loadable {
        final Uri uri;
        final HttpDataSource source;
        MediaPrefix prefix;
        private final AtomicBoolean available = new AtomicBoolean(true);
        long length;
        String mime;

        Probe(Uri uri, HttpDataSource source) {
            this.uri = uri;
            this.source = source;
        }

        @Override public void load() throws IOException {
            // A retry starts over on the same loadable.
            prefix = new MediaPrefix(source);
            available.set(true);
            try {
                DataSpec spec = new DataSpec.Builder().setUri(uri).setFlags(DataSpec.FLAG_ALLOW_GZIP)
                        .setCustomData(this).build();
                length = source.open(spec);
                String type = "";
                for (Map.Entry<String, List<String>> entry : source.getResponseHeaders().entrySet()) {
                    if ("Content-Type".equalsIgnoreCase(entry.getKey()) && !entry.getValue().isEmpty()) {
                        type = entry.getValue().get(0);
                    }
                }
                try {
                    mime = prefix.sniff(type);
                } catch (MediaPrefix.HtmlResponseException html) {
                    // Use the same non-retryable error even when the server mislabeled the page.
                    throw new HttpDataSource.InvalidContentTypeException("text/html", spec);
                }
            } catch (IOException | RuntimeException error) {
                discard();
                throw error;
            }
        }

        @Override public void cancelLoad() {
            if (source instanceof MyOkhttpDataSource) ((MyOkhttpDataSource) source).cancelRequest();
        }

        boolean take(DataSpec spec) {
            if (!spec.uri.equals(uri) || spec.httpMethod != DataSpec.HTTP_METHOD_GET) return false;
            // The probe used only the factory defaults. A per-request override (e.g. Cookie)
            // must reach the server before this resource can be consumed.
            if (!spec.httpRequestHeaders.isEmpty()) {
                discard();
                return false;
            }
            return spec.position == 0 && spec.length == C.LENGTH_UNSET && available.compareAndSet(true, false);
        }

        void discard() {
            if (available.compareAndSet(true, false)) {
                try { source.close(); } catch (IOException ignored) {}
            }
        }
    }

    /** Only the first full GET of this exact resource can take ownership of the open response. */
    static final class FirstRead implements DataSource {
        private final Probe probe;
        private final HttpDataSource normal;
        private boolean usingProbe;

        FirstRead(Probe probe, HttpDataSource normal) {
            this.probe = probe;
            this.normal = normal;
        }

        @Override public long open(DataSpec spec) throws IOException {
            usingProbe = probe.take(spec);
            return usingProbe ? probe.length : normal.open(spec);
        }

        private HttpDataSource active() { return usingProbe ? probe.source : normal; }

        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            return usingProbe ? probe.prefix.read(buffer, offset, length) : normal.read(buffer, offset, length);
        }

        @Override public void close() throws IOException {
            try { active().close(); } finally { usingProbe = false; }
        }

        @Override public Uri getUri() { return active().getUri(); }
        @Override public Map<String, List<String>> getResponseHeaders() { return active().getResponseHeaders(); }
        @Override public void addTransferListener(TransferListener listener) { normal.addTransferListener(listener); }
    }
}
