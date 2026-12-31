package com.fongmi.android.tv.player.exo;

import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider;
import androidx.media3.exoplayer.rtsp.RtspMediaSource;
import androidx.media3.exoplayer.source.ConcatenatingMediaSource2;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.MaskingMediaSource;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.WrappingMediaSource;
import androidx.media3.exoplayer.source.MergingMediaSource;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy;
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorsFactory;
import androidx.media3.extractor.text.SubtitleExtractor;
import androidx.media3.extractor.text.SubtitleParser;
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory;
import androidx.media3.extractor.ts.TsExtractor;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.Setting;
import com.fongmi.android.tv.utils.UrlUtil;
import com.google.common.net.HttpHeaders;
import com.github.catvod.net.OkHttp;
import com.github.catvod.net.interceptor.AuthInterceptor;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;

public class MediaSourceFactory implements MediaSource.Factory {

    private static final int PROXY_FALLBACK_TIMEOUT_MS = 8_000;
    private static final Call.Factory PLAYER_CALLS = OkHttp.callFactory(MediaSourceFactory::playerClient);

    private final DefaultMediaSourceFactory defaultMediaSourceFactory;
    private final int initialHttpSetting;
    private final boolean initialRequiresOkHttp;
    private final SubtitleParser.Factory subtitleParserFactory = new CharsetSubtitleParserFactory();
    private ExtractorsFactory extractorsFactory;
    private DrmSessionManagerProvider drmSessionManagerProvider;
    private LoadErrorHandlingPolicy loadErrorHandlingPolicy;

    public MediaSourceFactory() {
        initialHttpSetting = Setting.getHttp();
        initialRequiresOkHttp = requiresOkHttp();
        defaultMediaSourceFactory = new DefaultMediaSourceFactory(new DefaultDataSource.Factory(App.get(),
                buildHttpDataSourceFactory(initialHttpSetting, null, initialRequiresOkHttp)), getExtractorsFactory(), subtitleParserFactory);
    }

    @NonNull
    @Override
    public MediaSource.Factory setDrmSessionManagerProvider(@NonNull DrmSessionManagerProvider drmSessionManagerProvider) {
        this.drmSessionManagerProvider = drmSessionManagerProvider;
        defaultMediaSourceFactory.setDrmSessionManagerProvider(drmSessionManagerProvider);
        return this;
    }

    @NonNull
    @Override
    public MediaSource.Factory setLoadErrorHandlingPolicy(@NonNull LoadErrorHandlingPolicy loadErrorHandlingPolicy) {
        this.loadErrorHandlingPolicy = loadErrorHandlingPolicy;
        defaultMediaSourceFactory.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy);
        return this;
    }

    @NonNull
    @Override
    public @C.ContentType int[] getSupportedTypes() {
        return defaultMediaSourceFactory.getSupportedTypes();
    }

    @NonNull
    @Override
    public MediaSource createMediaSource(@NonNull MediaItem mediaItem) {
        Map<String, String> headers = getHeaders(mediaItem);
        if (mediaItem.mediaId.contains("***") && mediaItem.mediaId.contains("|||")) {
            return createConcatenatingMediaSource(mediaItem, headers);
        }
        if (isRtsp(mediaItem)) return createRtspMediaSource(mediaItem, headers);
        return createSingleSource(mediaItem, headers);
    }

    private MediaSource createSingleSource(MediaItem item, Map<String, String> headers) {
        HttpUrl origin = authenticationOrigin(item);
        String scheme = item.localConfiguration == null ? null : item.localConfiguration.uri.getScheme();
        if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) {
            HttpDataSource.Factory http = buildHttpDataSourceFactory(Setting.getHttp(), origin, requiresOkHttp());
            if (!headers.isEmpty()) http.setDefaultRequestProperties(headers);
            return new DetectingMediaSource(item, http, firstRead ->
                    newMediaSourceFactory(new DefaultDataSource.Factory(App.get(), firstRead)));
        }
        return buildMediaSourceFactory(headers, origin).createMediaSource(item);
    }

    private Map<String, String> getHeaders(MediaItem mediaItem) {
        Map<String, String> headers = new HashMap<>();
        if (mediaItem.requestMetadata == null || mediaItem.requestMetadata.extras == null || mediaItem.requestMetadata.extras.isEmpty()) return headers;
        for (String key : mediaItem.requestMetadata.extras.keySet()) {
            if ("__force_live".equals(key)) continue;
            Object value = mediaItem.requestMetadata.extras.get(key);
            if (value != null) headers.put(key, value.toString());
        }
        return headers;
    }

    private MediaSource createConcatenatingMediaSource(MediaItem mediaItem, Map<String, String> headers) {
        ConcatenatingMediaSource2.Builder builder = new ConcatenatingMediaSource2.Builder();
        for (String split : mediaItem.mediaId.split("\\*\\*\\*")) {
            String[] info = split.split("\\|\\|\\|");
            if (info.length >= 2) {
                try {
                    MediaItem child = mediaItem.buildUpon().setUri(Uri.parse(info[0])).build();
                    long durationMs = Long.parseLong(info[1]);
                    if (isRtsp(child)) {
                        builder.add(createRtspMediaSource(child, headers), durationMs);
                    } else {
                        MediaSource source = createSingleSource(child, headers);
                        builder.add(source instanceof DetectingMediaSource ? lazyPart(source) : source, durationMs);
                    }
                } catch (Exception ignored) {
                }
            }
        }
        return builder.build();
    }

    // ConcatenatingMediaSource2 prepares every child up front. Publish the placeholder
    // immediately but open each signed URL only when its period is actually requested.
    private static MediaSource lazyPart(MediaSource source) {
        MaskingMediaSource lazy = new MaskingMediaSource(source, true);
        return new WrappingMediaSource(lazy) {
            @Override protected void prepareSourceInternal() {
                super.prepareSourceInternal();
                refreshSourceInfo(lazy.getTimeline());
            }
        };
    }

    private ExtractorsFactory getExtractorsFactory() {
        if (extractorsFactory == null) extractorsFactory = new DefaultExtractorsFactory().setSubtitleParserFactory(subtitleParserFactory).setConstantBitrateSeekingEnabled(true).setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ENABLE_HDMV_DTS_AUDIO_STREAMS).setTsExtractorTimestampSearchBytes(TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES * 3);
        return extractorsFactory;
    }

    private HttpUrl authenticationOrigin(MediaItem item) {
        HttpUrl url = item.localConfiguration == null ? null : HttpUrl.parse(item.localConfiguration.uri.toString());
        return url != null && AuthInterceptor.hasCredentials(url) ? url : null;
    }

    private MediaSource createRtspMediaSource(MediaItem item, Map<String, String> headers) {
        RtspMediaSource.Factory rtsp = new RtspMediaSource.Factory().setForceUseRtpTcp(Setting.getRtsp() == 1);
        String userAgent = findHeader(headers, "User-Agent");
        if (userAgent != null) rtsp.setUserAgent(userAgent);
        MediaSource video = rtsp.createMediaSource(item);
        if (item.localConfiguration == null) return video;
        List<MediaItem.SubtitleConfiguration> subtitles = item.localConfiguration.subtitleConfigurations;
        if (subtitles.isEmpty()) return video;

        List<MediaSource> sources = new ArrayList<>(subtitles.size() + 1);
        sources.add(video);
        for (MediaItem.SubtitleConfiguration subtitle : subtitles) {
            Format format = new Format.Builder()
                    .setSampleMimeType(subtitle.mimeType)
                    .setLanguage(subtitle.language)
                    .setSelectionFlags(subtitle.selectionFlags)
                    .setRoleFlags(subtitle.roleFlags)
                    .setLabel(subtitle.label)
                    .setId(subtitle.id)
                    .build();
            if (!subtitleParserFactory.supportsFormat(format)) continue;
            MediaItem subtitleItem = MediaItem.fromUri(subtitle.uri);
            ProgressiveMediaSource.Factory subtitleFactory = new ProgressiveMediaSource.Factory(
                    buildDataSourceFactory(headers, authenticationOrigin(subtitleItem)),
                    () -> new Extractor[]{new SubtitleExtractor(subtitleParserFactory.create(format), format)});
            if (loadErrorHandlingPolicy != null) subtitleFactory.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy);
            sources.add(subtitleFactory.createMediaSource(subtitleItem));
        }
        return sources.size() == 1 ? video : new MergingMediaSource(sources.toArray(new MediaSource[0]));
    }

    private MediaSource.Factory buildMediaSourceFactory(Map<String, String> headers, HttpUrl mediaUrl) {
        if (headers.isEmpty() && mediaUrl == null
                && Setting.getHttp() == initialHttpSetting
                && requiresOkHttp() == initialRequiresOkHttp) {
            return defaultMediaSourceFactory;
        }
        return newMediaSourceFactory(buildDataSourceFactory(headers, mediaUrl));
    }

    private MediaSource.Factory newMediaSourceFactory(DataSource.Factory dataSources) {
        MediaSource.Factory factory = new DefaultMediaSourceFactory(dataSources,
                getExtractorsFactory(), subtitleParserFactory);
        if (drmSessionManagerProvider != null) factory.setDrmSessionManagerProvider(drmSessionManagerProvider);
        if (loadErrorHandlingPolicy != null) factory.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy);
        return factory;
    }

    private static boolean requiresOkHttp() {
        // The platform data source cannot retry failed direct connections via SOCKS.
        return Setting.isRemoveAd() || OkHttp.selector().hasProxyRoutes();
    }

    private DataSource.Factory buildDataSourceFactory(Map<String, String> headers, HttpUrl mediaUrl) {
        HttpDataSource.Factory httpFactory = buildHttpDataSourceFactory(Setting.getHttp(), mediaUrl, requiresOkHttp());
        if (!headers.isEmpty()) httpFactory.setDefaultRequestProperties(headers);
        return new DefaultDataSource.Factory(App.get(), httpFactory);
    }

    /**
     * A blocked host usually hangs instead of refusing. With a proxy configured, give up on the
     * direct route while there is still time to retry through the proxy before playback times out.
     */
    static OkHttpClient playerClient(OkHttpClient base) {
        OkHttpClient.Builder builder = base.newBuilder();
        // Strip inherited credentials before applying the destination's own header rules.
        builder.networkInterceptors().add(0, chain -> {
            okhttp3.Request request = chain.request();
            if (UrlUtil.sameOrigin(chain.call().request().url(), request.url())) return chain.proceed(request);
            return chain.proceed(request.newBuilder()
                    .removeHeader(HttpHeaders.COOKIE)
                    .removeHeader(HttpHeaders.AUTHORIZATION)
                    .removeHeader(HttpHeaders.PROXY_AUTHORIZATION)
                    .build());
        });
        if (OkHttp.selector().hasProxy()) {
            builder.connectTimeout(PROXY_FALLBACK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    .readTimeout(PROXY_FALLBACK_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        }
        return builder.build();
    }

    static HttpDataSource.Factory buildHttpDataSourceFactory(int httpSetting, HttpUrl mediaUrl) {
        return buildHttpDataSourceFactory(httpSetting, mediaUrl, false);
    }

    static HttpDataSource.Factory buildHttpDataSourceFactory(int httpSetting, HttpUrl mediaUrl, boolean requireOkHttp) {
        // Keep playlist credentials scoped to same-origin requests and ensure M3U8 ad filtering
        // runs whenever removeAd is enabled (M3u8AdFilter is wired through MyOkhttpDataSource).
        if (httpSetting == 0 && mediaUrl == null && !requireOkHttp) {
            // Lines often redirect between http and https, which the platform source refuses by default.
            return new DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true);
        }
        return new MyOkhttpDataSource.Factory(request ->
                PLAYER_CALLS.newCall(mediaUrl == null ? request : AuthInterceptor.apply(request, mediaUrl)));
    }

    private static boolean isRtsp(MediaItem item) {
        if (item.localConfiguration == null) return false;
        String scheme = item.localConfiguration.uri.getScheme();
        return "rtsp".equalsIgnoreCase(scheme) || "rtspt".equalsIgnoreCase(scheme);
    }

    private static String findHeader(Map<String, String> headers, String target) {
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (target.equalsIgnoreCase(entry.getKey())) return entry.getValue();
        }
        return null;
    }
}
