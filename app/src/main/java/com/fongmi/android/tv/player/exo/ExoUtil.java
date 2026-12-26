package com.fongmi.android.tv.player.exo;

import android.content.Context;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.accessibility.CaptioningManager;

import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.Tracks;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.LoadControl;
import androidx.media3.exoplayer.RenderersFactory;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;
import androidx.media3.exoplayer.trackselection.TrackSelector;
import androidx.media3.ui.CaptionStyleCompat;
import androidx.media3.ui.PlayerView;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.Setting;
import com.fongmi.android.tv.bean.Drm;
import com.fongmi.android.tv.bean.Sub;
import com.fongmi.android.tv.player.DecodeMode;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class ExoUtil {

    private static final String EXTRA_FORCE_LIVE = "__force_live";

    public static LoadControl buildLoadControl() {
        return new DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                        15_000,
                        DefaultLoadControl.DEFAULT_MAX_BUFFER_MS,
                        DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_MS,
                        DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS)
                .setTargetBufferBytes(Setting.getBufferBytes())
                // Stop loading when the configured byte cap is reached; high-bitrate streams
                // can otherwise keep allocating until the time target is met.
                .setPrioritizeTimeOverSizeThresholds(false)
                .setBackBuffer(15_000, true)
                .build();
    }

    public static TrackSelector buildTrackSelector() {
        return buildTrackSelector(DecodeMode.HARDWARE);
    }

    public static TrackSelector buildTrackSelector(int decode) {
        return buildTrackSelector(Setting.isTunnel() && decode != DecodeMode.SOFTWARE);
    }

    public static TrackSelector buildTrackSelector(boolean tunnel) {
        DefaultTrackSelector trackSelector = new DefaultTrackSelector(App.get());
        trackSelector.setParameters(trackSelector.buildUponParameters()
                .setPreferredTextLanguage(Locale.getDefault().getISO3Language())
                .setForceHighestSupportedBitrate(true)
                .setTunnelingEnabled(tunnel)
                .setAllowVideoMixedMimeTypeAdaptiveness(true)
                .setAllowVideoNonSeamlessAdaptiveness(true));
        return trackSelector;
    }

    public static RenderersFactory buildRenderersFactory(int decode) {
        return new NextRenderersFactory(App.get(), decode);
    }

    public static MediaSource.Factory buildMediaSourceFactory() {
        return new MediaSourceFactory();
    }

    public static CaptionStyleCompat getCaptionStyle() {
        CaptioningManager manager = Setting.isCaption() ? (CaptioningManager) App.get().getSystemService(Context.CAPTIONING_SERVICE) : null;
        return manager != null ? CaptionStyleCompat.createFromCaptionStyle(manager.getUserStyle()) : new CaptionStyleCompat(Color.WHITE, Color.TRANSPARENT, Color.TRANSPARENT, CaptionStyleCompat.EDGE_TYPE_OUTLINE, Color.BLACK, null);
    }

    public static boolean haveTrack(Tracks tracks, int type) {
        return trackCount(tracks, type) > 0;
    }

    public static int trackCount(Tracks tracks, int type) {
        int count = 0;
        for (Tracks.Group trackGroup : tracks.getGroups()) if (trackGroup.getType() == type) count += trackGroup.length;
        return count;
    }

    public static void selectTrack(ExoPlayer player, int group, int track) {
        List<Integer> trackIndices = new ArrayList<>();
        selectTrack(player, group, track, trackIndices);
        setTrackParameters(player, group, trackIndices);
    }

    public static void deselectTrack(ExoPlayer player, int group, int track) {
        List<Integer> trackIndices = new ArrayList<>();
        deselectTrack(player, group, track, trackIndices);
        setTrackParameters(player, group, trackIndices);
    }

    public static void setSubtitleView(PlayerView exo) {
        if (exo.getSubtitleView() == null) return;
        exo.getSubtitleView().setStyle(getCaptionStyle());
        exo.getSubtitleView().setApplyEmbeddedFontSizes(false);
        exo.getSubtitleView().setApplyEmbeddedStyles(!Setting.isCaption());
        if (Setting.getSubtitleTextSize() != 0) exo.getSubtitleView().setFractionalTextSize(Setting.getSubtitleTextSize());
        if (Setting.hasSubtitleBottomPadding()) exo.getSubtitleView().setBottomPaddingFraction(Setting.getSubtitleBottomPadding());
    }

    public static String getMimeType(String path) {
        if (TextUtils.isEmpty(path)) return "";
        path = path.split("\\?", 2)[0].toLowerCase(Locale.US);
        if (path.endsWith(".vtt")) return MimeTypes.TEXT_VTT;
        if (path.endsWith(".ssa") || path.endsWith(".ass")) return MimeTypes.TEXT_SSA;
        if (path.endsWith(".ttml") || path.endsWith(".xml") || path.endsWith(".dfxp")) return MimeTypes.APPLICATION_TTML;
        return MimeTypes.APPLICATION_SUBRIP;
    }

    public static String getMimeType(int errorCode) {
        if (errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED || errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED) return MimeTypes.APPLICATION_M3U8;
        return null;
    }

    public static int getRetry(int errorCode) {
        if (errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED
                || errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED
                || errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS) return 0;
        if (errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED) return 2;
        if (errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED) return 2;
        if (errorCode >= PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED && errorCode <= PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED) return 2;
        if (errorCode >= PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED && errorCode < PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED) return 1;
        return 1;
    }

    public static MediaItem getMediaItem(Map<String, String> headers, Uri uri, String mimeType, Drm drm, List<Sub> subs, int decode, boolean forceLive) {
        MediaItem.Builder builder = new MediaItem.Builder().setUri(uri);
        builder.setRequestMetadata(getRequestMetadata(headers, uri, forceLive));
        builder.setSubtitleConfigurations(getSubtitleConfigs(subs));
        if (drm != null) builder.setDrmConfiguration(drm.get());
        mimeType = resolveMimeType(mimeType, uri.toString());
        if (TextUtils.isEmpty(mimeType) && forceLive) mimeType = guessLiveMimeType(uri);
        if (mimeType != null) builder.setMimeType(mimeType);
        if (forceLive) builder.setLiveConfiguration(new MediaItem.LiveConfiguration.Builder().build());
        builder.setMediaId(uri.toString());
        return builder.build();
    }

    static String resolveMimeType(String configured, String url) {
        if ((configured != null && !configured.isEmpty()) || url == null) return configured;
        try {
            java.net.URI uri = new java.net.URI(url);
            String host = uri.getHost();
            boolean local = "127.0.0.1".equals(host) || "localhost".equalsIgnoreCase(host)
                    || "[::1]".equals(host) || "::1".equals(host);
            if (!local || !"/proxy".equals(uri.getRawPath())
                    || !("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    || uri.getRawQuery() == null) return configured;
            // CatVod declares HLS through this local endpoint, which has no media
            // suffix. Select HLS before Exo attempts progressive extraction/recovery.
            for (String parameter : uri.getRawQuery().split("&")) {
                int equals = parameter.indexOf('=');
                if (equals < 0) continue;
                String key = java.net.URLDecoder.decode(parameter.substring(0, equals), "UTF-8");
                String value = java.net.URLDecoder.decode(parameter.substring(equals + 1), "UTF-8");
                if ("do".equals(key) && "m3u8".equals(value)) return MimeTypes.APPLICATION_M3U8;
            }
        } catch (Exception ignored) {
            // Unknown/malformed URLs keep the existing factory selection behavior.
        }
        return configured;
    }

    private static String guessLiveMimeType(Uri uri) {
        String value = uri.toString().toLowerCase(Locale.US);
        if (value.contains(".m3u8")) return MimeTypes.APPLICATION_M3U8;
        if (value.contains(".mpd")) return MimeTypes.APPLICATION_MPD;
        return null;
    }

    private static MediaItem.RequestMetadata getRequestMetadata(Map<String, String> headers, Uri uri, boolean forceLive) {
        Bundle extras = new Bundle();
        for (Map.Entry<String, String> header : headers.entrySet()) extras.putString(header.getKey(), header.getValue());
        extras.putBoolean(EXTRA_FORCE_LIVE, forceLive);
        return new MediaItem.RequestMetadata.Builder().setMediaUri(uri).setExtras(extras).build();
    }

    public static boolean isForceLive(MediaItem mediaItem) {
        return mediaItem.requestMetadata != null && mediaItem.requestMetadata.extras != null && mediaItem.requestMetadata.extras.getBoolean(EXTRA_FORCE_LIVE, false);
    }

    private static List<MediaItem.SubtitleConfiguration> getSubtitleConfigs(List<Sub> subs) {
        List<MediaItem.SubtitleConfiguration> configs = new ArrayList<>();
        for (Sub sub : subs) configs.add(sub.getConfig());
        return configs;
    }

    private static void selectTrack(ExoPlayer player, int group, int track, List<Integer> trackIndices) {
        if (group < 0 || group >= player.getCurrentTracks().getGroups().size()) return;
        Tracks.Group trackGroup = player.getCurrentTracks().getGroups().get(group);
        for (int i = 0; i < trackGroup.length; i++) {
            if (i == track || trackGroup.isTrackSelected(i)) trackIndices.add(i);
        }
    }

    private static void deselectTrack(ExoPlayer player, int group, int track, List<Integer> trackIndices) {
        if (group < 0 || group >= player.getCurrentTracks().getGroups().size()) return;
        Tracks.Group trackGroup = player.getCurrentTracks().getGroups().get(group);
        for (int i = 0; i < trackGroup.length; i++) {
            if (i != track && trackGroup.isTrackSelected(i)) trackIndices.add(i);
        }
    }

    private static void setTrackParameters(ExoPlayer player, int group, List<Integer> trackIndices) {
        if (group < 0 || group >= player.getCurrentTracks().getGroups().size()) return;
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon().setOverrideForType(new TrackSelectionOverride(player.getCurrentTracks().getGroups().get(group).getMediaTrackGroup(), trackIndices)).build());
    }
}
