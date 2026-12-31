package com.fongmi.android.tv.player.engine;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Rect;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

import androidx.core.content.ContextCompat;
import androidx.media3.common.C;

import com.fongmi.android.tv.Setting;
import com.fongmi.android.tv.bean.Sub;
import com.fongmi.android.tv.bean.Track;
import com.fongmi.android.tv.player.ChapterDetector;
import com.fongmi.android.tv.player.DecodeMode;
import com.fongmi.android.tv.player.MediaChapter;
import com.fongmi.android.tv.player.MpvAudio;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import dev.jdtech.mpv.MPVLib;

/** Bridges libmpv events and the application playback session. */
public final class MpvPlayerEngine implements PlayerEngine, SurfaceHolder.Callback, MPVLib.EventObserver {
    private final SurfaceView view;
    private final MPVLib mpv;
    private final AudioManager audio;
    private final int decode;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final MpvProperties properties = new MpvProperties();
    private MpvHttpBridge bridge;
    private float speed = 1f;
    private Listener listener;
    private volatile EngineRequest request;
    private EnginePhase phase = EnginePhase.IDLE;
    private boolean released, attached, loadSubmitted, fileStarted, loaded, playWhenReady, loadedPlayWhenReady;
    private double lastVolume = -1, lastThreshold = -1;
    private long subtitleDelayMs;
    private long pendingSeek = C.TIME_UNSET;
    private volatile List<Track> tracks = Collections.emptyList();
    private volatile String chapterListJson = "";
    private String cachedChapterJson = "";
    private long cachedChapterDuration = -1L;
    private List<MediaChapter> cachedChapters = Collections.emptyList();
    private static final String ACTION_VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION";
    private final Context appContext;
    private boolean audioReceiverRegistered;
    private final Runnable refreshAudio = this::applyAudio;
    private final Runnable onAudioSettingChanged = () -> main.post(this::applyAudio);
    private final BroadcastReceiver volumeReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (ACTION_VOLUME_CHANGED.equals(intent.getAction())) applyAudio();
        }
    };

    private void applyAudio() {
        if (released || audio == null) return;
        int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        double systemVolume = max == 0 ? 0 : audio.getStreamVolume(AudioManager.STREAM_MUSIC) / (double) max;
        double playerVolume = Setting.getVolumeScale();
        int loudness = Setting.getLoudness();
        double volume = MpvAudio.volume(loudness, systemVolume, playerVolume);
        double threshold = MpvAudio.threshold(loudness, systemVolume, playerVolume);
        if (volume != lastVolume) {
            // mpv's software volume is cubic; the existing setting is linear.
            mpv.setPropertyDouble("volume", 100 * Math.cbrt(volume));
            lastVolume = volume;
        }
        if (Math.abs(threshold - lastThreshold) > 0.0005) {
            String filter = threshold >= 0.9999 ? "" : String.format(Locale.US,
                    "lavfi=[acompressor=threshold=%.8f:ratio=20:knee=1:detection=rms:attack=0.01:release=250]", threshold);
            int result = mpv.commandWithResult(new String[]{"set", "af", filter});
            if (result < 0) {
                android.util.Log.e("MpvPlayerEngine", "Unable to set loudness filter: " + result);
            } else {
                lastThreshold = threshold;
            }
        }
    }

    public MpvPlayerEngine(SurfaceView view, int decode) {
        this.view = view;
        this.decode = decode;
        this.appContext = view.getContext().getApplicationContext();
        audio = (AudioManager) view.getContext().getSystemService(Context.AUDIO_SERVICE);
        mpv = MPVLib.create(view.getContext());
        if (mpv == null) throw new IllegalStateException("Could not create mpv");
        try {
            mpv.setOptionString("vo", "null");
            mpv.setOptionString("gpu-context", "android");
            mpv.setOptionString("opengl-es", "yes");
            mpv.setOptionString("gpu-dumb-mode", "yes");
            mpv.setOptionString("scale", "bilinear");
            mpv.setOptionString("cscale", "bilinear");
            mpv.setOptionString("dscale", "bilinear");
            mpv.setOptionString("framedrop", frameDropForSpeed(speed));
            mpv.setOptionString("audio-pitch-correction", "yes");
            mpv.setOptionString("vd-lavc-threads", "0");
            mpv.setOptionString("hwdec", decode == DecodeMode.HARDWARE ? "mediacodec-copy,mediacodec" : "no");
            mpv.setOptionString("ao", "audiotrack,opensles");
            mpv.setOptionString("idle", "yes");
            mpv.setOptionString("keep-open", "yes");
            mpv.setOptionString("force-window", "no");
            MpvCacheSettings.apply(Setting.getBufferBytes(), mpv::setOptionString);
            mpv.init();
            mpv.requestLogMessages("warn");
            mpv.addObserver(this);
            mpv.observeProperty("paused-for-cache", MPVLib.MpvFormat.MPV_FORMAT_FLAG);
            mpv.observeProperty("eof-reached", MPVLib.MpvFormat.MPV_FORMAT_FLAG);
            for (String property : new String[]{"time-pos", "duration", "demuxer-cache-time"})
                mpv.observeProperty(property, MPVLib.MpvFormat.MPV_FORMAT_DOUBLE);
            for (String property : new String[]{"width", "height"})
                mpv.observeProperty(property, MPVLib.MpvFormat.MPV_FORMAT_INT64);
            mpv.observeProperty("track-list", MPVLib.MpvFormat.MPV_FORMAT_STRING);
            mpv.observeProperty("chapter-list", MPVLib.MpvFormat.MPV_FORMAT_STRING);
            view.getHolder().addCallback(this);
            if (view.getHolder().getSurface() != null && view.getHolder().getSurface().isValid()) surfaceCreated(view.getHolder());
            Setting.addAudioListener(onAudioSettingChanged);
            try {
                ContextCompat.registerReceiver(appContext, volumeReceiver, new IntentFilter(ACTION_VOLUME_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED);
                audioReceiverRegistered = true;
            } catch (RuntimeException ignored) {
            }
            main.post(refreshAudio);
        } catch (RuntimeException | LinkageError error) {
            try {
                release();
            } catch (RuntimeException | LinkageError cleanup) {
                error.addSuppressed(cleanup);
            }
            throw error;
        }
    }

    private void unregisterVolumeReceiver() {
        if (!audioReceiverRegistered) return;
        audioReceiverRegistered = false;
        try {
            appContext.unregisterReceiver(volumeReceiver);
        } catch (IllegalArgumentException ignored) {
        }
    }

    @Override public void replaceMedia(EngineRequest request, Listener listener) {
        // loadfile replace reuses the attached video output. An explicit stop clears it.
        prepare(request, listener);
    }

    @Override public void prepare(EngineRequest request, Listener listener) {
        requireActive();
        // Settings can change while this engine remains alive between items.
        int bufferBytes = Setting.getBufferBytes();
        mpv.setPropertyString("options/demuxer-max-bytes", Integer.toString(bufferBytes));
        mpv.setPropertyString("options/demuxer-max-back-bytes", Integer.toString(MpvCacheSettings.backBytes(bufferBytes)));
        closeBridge();
        this.request = request;
        this.listener = listener;
        this.phase = EnginePhase.PREPARING;
        this.loadSubmitted = false;
        this.fileStarted = false;
        this.loaded = false;
        this.tracks = Collections.emptyList();
        this.chapterListJson = "";
        this.cachedChapterJson = "";
        this.cachedChapterDuration = -1L;
        this.cachedChapters = Collections.emptyList();
        this.subtitleDelayMs = 0L;
        mpv.setPropertyDouble("sub-delay", 0.0);
        pendingSeek = C.TIME_UNSET;
        this.properties.reset(request.getStartPosition());
        this.playWhenReady = request.isPlayWhenReady();
        if (attached) load();
    }

    private void load() {
        if (request == null || released || loadSubmitted || phase != EnginePhase.PREPARING) return;
        // A replacement surface can arrive before FILE_LOADED for this same request.
        loadSubmitted = true;
        String mediaUrl = request.getUrl();
        if (mediaUrl.startsWith("http://") || mediaUrl.startsWith("https://")) {
            try {
                bridge = new MpvHttpBridge(mediaUrl, request.getHeaders());
                mediaUrl = bridge.wrap(mediaUrl);
            } catch (java.io.IOException error) {
                phase = EnginePhase.ERROR;
                emit(error);
                return;
            }
        }
        StringBuilder headers = new StringBuilder();
        for (Map.Entry<String, String> entry : (bridge == null ? request.getHeaders() : java.util.Collections.<String, String>emptyMap()).entrySet()) {
            if (headers.length() > 0) headers.append(',');
            headers.append(entry.getKey()).append(": ").append(entry.getValue().replace("\\", "\\\\").replace(",", "\\,"));
        }
        mpv.setPropertyString("http-header-fields", headers.toString());
        loadedPlayWhenReady = playWhenReady;
        mpv.setPropertyBoolean("pause", !loadedPlayWhenReady);
        long start = pendingSeek == C.TIME_UNSET ? request.getStartPosition() : pendingSeek;
        pendingSeek = C.TIME_UNSET;
        mpv.setPropertyString("options/start", start > 0
                ? String.format(Locale.US, "%.3f", start / 1000.0) : "none");
        int result = mpv.commandWithResult(new String[]{"loadfile", mediaUrl, "replace"});
        if (result < 0) { closeBridge(); phase = EnginePhase.ERROR; emit(new IllegalStateException("mpv loadfile failed: " + result)); }
    }

    @Override public void play() {
        requireActive();
        if (phase == EnginePhase.STOPPED || phase == EnginePhase.ENDED || phase == EnginePhase.ERROR) return;
        playWhenReady = true;
        if (loaded) {
            mpv.setPropertyBoolean("pause", false);
            phase = properties.phase(true);
            emit(null);
        }
    }
    @Override public void pause() {
        requireActive();
        if (phase == EnginePhase.STOPPED || phase == EnginePhase.ERROR) return;
        playWhenReady = false;
        if (!loaded || phase == EnginePhase.ENDED) return;
        mpv.setPropertyBoolean("pause", true);
        phase = EnginePhase.PAUSED;
        emit(null);
    }
    @Override public void seekTo(long position) {
        requireActive();
        if (phase != EnginePhase.PREPARING && !accepts(request)) return;
        properties.seek(position);
        if (!loaded) {
            pendingSeek = properties.position;
            return;
        }
        mpv.command(new String[]{"seek", Double.toString(properties.position / 1000.0), "absolute+exact"});
    }
    @Override public void stop() {
        if (released) return;
        phase = EnginePhase.STOPPED;
        pendingSeek = C.TIME_UNSET;
        fileStarted = false;
        loaded = false;
        playWhenReady = false;
        loadSubmitted = false;
        tracks = Collections.emptyList();
        chapterListJson = "";
        properties.reset(0);
        closeBridge();
        mpv.command(new String[]{"stop"});
        emit(null);
    }
    static String frameDropForSpeed(float speed) {
        // Allow the decoder to skip late frames while fast-forwarding.
        return speed >= 2.5f ? "decoder+vo" : "vo";
    }

    @Override public void setSpeed(float speed) {
        requireActive();
        String mode = frameDropForSpeed(speed);
        if (!mode.equals(frameDropForSpeed(this.speed))) {
            mpv.setPropertyString("framedrop", mode);
        }
        this.speed = speed;
        mpv.setPropertyDouble("speed", speed);
    }

    public void setScale(int scale) {
        if (released) return;
        String keepAspect = scale == 3 ? "no" : "yes";
        String panscan = scale == 4 ? "1.0" : "0";
        String aspect = scale == 1 ? "16:9" : scale == 2 ? "4:3" : "-1";
        mpv.setPropertyString("keepaspect", keepAspect);
        mpv.setPropertyString("panscan", panscan);
        mpv.setPropertyString("video-aspect-override", aspect);
    }
    @Override public void setTrack(Track track) {
        requireActive();
        if (track == null) return;
        String property = trackProperty(track.getType());
        if (property == null) return;
        mpv.setPropertyString(property, track.isSelected() ? Integer.toString(track.getTrack()) : "no");
        refreshTracks();
    }

    public boolean haveTrack(int type) {
        for (Track track : tracks) if (track.getType() == type) return true;
        return false;
    }

    public List<Track> getTracks(int type) {
        List<Track> result = new ArrayList<>();
        for (Track track : tracks) if (track.getType() == type) result.add(track);
        return result;
    }

    public List<MediaChapter> getChapters() {
        String json = chapterListJson;
        long duration = properties.duration;
        if (json.equals(cachedChapterJson) && duration == cachedChapterDuration) {
            return cachedChapters;
        }
        List<MediaChapter> parsed = ChapterDetector.parseMpvChapters(json, duration);
        cachedChapterJson = json;
        cachedChapterDuration = duration;
        cachedChapters = parsed;
        return parsed;
    }

    public void setSubtitleDelay(long delayMs) {
        requireActive();
        this.subtitleDelayMs = delayMs;
        mpv.setPropertyDouble("sub-delay", delayMs / 1000.0);
    }

    public long getSubtitleDelay() {
        return subtitleDelayMs;
    }

    private static String trackProperty(int type) {
        if (type == C.TRACK_TYPE_VIDEO) return "vid";
        if (type == C.TRACK_TYPE_AUDIO) return "aid";
        if (type == C.TRACK_TYPE_TEXT) return "sid";
        return null;
    }

    private void refreshTracks() {
        if (released) return;
        String json = mpv.getPropertyString("track-list");
        if (json != null) tracks = MpvTrackList.parse(json);
    }
    @Override public EngineSnapshot snapshot() {
        if (request == null || released) return EngineSnapshot.EMPTY;
        return new EngineSnapshot(request.getSessionId(), phase, properties.position, properties.duration,
                properties.buffered, phase == EnginePhase.READY && playWhenReady, speed, properties.width, properties.height);
    }
    @Override public void release() {
        if (released) return;
        released = true;
        listener = null;
        phase = EnginePhase.RELEASED;
        pendingSeek = C.TIME_UNSET;
        boolean detach = attached;
        attached = false;
        EngineCleanup.release(
                () -> Setting.removeAudioListener(onAudioSettingChanged),
                this::unregisterVolumeReceiver,
                () -> main.removeCallbacksAndMessages(null),
                () -> view.getHolder().removeCallback(this),
                () -> mpv.removeObserver(this),
                () -> { if (detach) mpv.setPropertyString("vo", "null"); },
                () -> { if (detach) mpv.detachSurface(); },
                this::closeBridge,
                mpv::destroy);
    }
    @Override public void surfaceCreated(SurfaceHolder holder) {
        if (released || attached) return;
        mpv.attachSurface(holder.getSurface());
        attached = true;
        Rect frame = holder.getSurfaceFrame();
        if (frame != null && frame.width() > 0 && frame.height() > 0) {
            mpv.setPropertyString("android-surface-size", frame.width() + "x" + frame.height());
        }
        mpv.setPropertyString("force-window", "yes");
        mpv.setPropertyString("vo", "gpu");
        if (phase == EnginePhase.PREPARING) load();
    }
    @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) { if (!released && width > 0 && height > 0) mpv.setPropertyString("android-surface-size", width + "x" + height); }
    @Override public void surfaceDestroyed(SurfaceHolder holder) {
        if (released || !attached) return;
        mpv.setPropertyString("vo", "null");
        mpv.setPropertyString("force-window", "no");
        mpv.detachSurface();
        attached = false;
    }
    @Override public void event(int eventId) {
        if (eventId != MPVLib.MpvEvent.MPV_EVENT_START_FILE
                && eventId != MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED
                && eventId != MPVLib.MpvEvent.MPV_EVENT_PLAYBACK_RESTART) return;
        final EngineRequest eventRequest = request;
        main.post(() -> {
            if (!accepts(eventRequest)) return;
            if (eventId == MPVLib.MpvEvent.MPV_EVENT_START_FILE) {
                fileStarted = true;
                return;
            }
            if (eventId == MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED) {
                // A previous load may complete while its replacement awaits START_FILE.
                if (!fileStarted || phase != EnginePhase.PREPARING) return;
                addSubtitles(request);
                loaded = true;
                readInitialProperties();
                if (pendingSeek != C.TIME_UNSET) {
                    long target = pendingSeek;
                    pendingSeek = C.TIME_UNSET;
                    seekTo(target);
                }
                if (playWhenReady != loadedPlayWhenReady) mpv.setPropertyBoolean("pause", !playWhenReady);
            } else {
                if (!loaded) return;
                properties.started = true;
            }
            phase = properties.phase(playWhenReady);
            emit(null);
        });
    }
    @Override public void eventEndFile(int reason, int error) {
        final EngineRequest eventRequest = request;
        main.post(() -> {
            if (!accepts(eventRequest)) return;
            if (reason == MPVLib.MpvEndFileReason.MPV_END_FILE_REASON_EOF && loaded) endPlayback();
            else if (reason == MPVLib.MpvEndFileReason.MPV_END_FILE_REASON_ERROR && (fileStarted || loaded)) {
                closeBridge();
                phase = EnginePhase.ERROR;
                emit(new IllegalStateException("mpv playback failed: " + error));
            }
        });
    }
    private boolean accepts(EngineRequest owner) {
        return !released && owner != null && owner == request && loadSubmitted
                && phase != EnginePhase.STOPPED && phase != EnginePhase.ENDED && phase != EnginePhase.ERROR;
    }

    // Observations can arrive before FILE_LOADED. Read current metadata once at
    // that boundary instead of carrying over queued values from the last file.
    private void readInitialProperties() {
        for (String key : new String[]{"duration", "demuxer-cache-time"}) {
            Double value = mpv.getPropertyDouble(key);
            if (value != null) properties.setDouble(key, value);
        }
        for (String key : new String[]{"width", "height"}) {
            Long value = mpv.getPropertyLong(key);
            if (value != null) properties.setLong(key, value);
        }
        properties.buffering = Boolean.TRUE.equals(mpv.getPropertyBoolean("paused-for-cache"));
        refreshTracks();
        String chapters = mpv.getPropertyString("chapter-list");
        chapterListJson = chapters == null ? "" : chapters;
    }

    private void postProperty(Runnable update) {
        EngineRequest owner = request;
        if (owner == null) return;
        main.post(() -> {
            if (accepts(owner) && loaded) update.run();
        });
    }

    @Override public void eventProperty(String property) { }
    @Override public void eventProperty(String property, long value) {
        postProperty(() -> properties.setLong(property, value));
    }
    @Override public void eventProperty(String property, double value) {
        postProperty(() -> properties.setDouble(property, value));
    }
    @Override public void eventProperty(String property, boolean value) {
        if ("eof-reached".equals(property)) {
            if (value) postProperty(this::endPlayback);
            return;
        }
        if (!"paused-for-cache".equals(property)) return;
        postProperty(() -> {
            properties.buffering = value;
            EnginePhase next = properties.phase(playWhenReady);
            if (next != phase) { phase = next; emit(null); }
        });
    }
    @Override public void eventProperty(String property, String value) {
        if ("track-list".equals(property)) postProperty(() -> tracks = MpvTrackList.parse(value));
        else if ("chapter-list".equals(property)) postProperty(() -> chapterListJson = value == null ? "" : value);
    }

    private void addSubtitles(EngineRequest request) {
        boolean selected = false;
        for (Sub sub : request.getSubtitles()) {
            if (sub == null || sub.getUrl().isEmpty()) continue;
            boolean select = !selected && (sub.getFlag() & C.SELECTION_FLAG_FORCED) != 0;
            String url = sub.getUrl();
            if (url.startsWith("http://") || url.startsWith("https://")) {
                if (bridge == null) {
                    try { bridge = new MpvHttpBridge(url, Collections.emptyMap()); }
                    catch (java.io.IOException ignored) { }
                }
                if (bridge != null) url = bridge.wrapSubtitle(url);
            }
            int result = mpv.commandWithResult(new String[]{"sub-add", url, select ? "select" : "auto", sub.getName(), sub.getLang()});
            if (select && result >= 0) selected = true;
        }
    }

    private void closeBridge() {
        if (bridge == null) return;
        bridge.stop();
        bridge = null;
    }

    private void endPlayback() {
        if (phase == EnginePhase.ENDED || phase == EnginePhase.ERROR || phase == EnginePhase.STOPPED) return;
        playWhenReady = false;
        closeBridge();
        phase = EnginePhase.ENDED;
        emit(null);
    }

    private void emit(Throwable error) {
        if (listener == null || request == null || released) return;
        EngineSnapshot value = snapshot();
        listener.onEngineEvent(error == null ? EngineEvent.state(request.getSessionId(), phase, value.getPosition(), value.getDuration()) : EngineEvent.error(request.getSessionId(), error, value.getPosition(), value.getDuration()));
    }
    private void requireActive() { if (released) throw new IllegalStateException("engine is released"); }
}
