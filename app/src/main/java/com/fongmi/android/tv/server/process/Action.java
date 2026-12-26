package com.fongmi.android.tv.server.process;

import android.app.Activity;
import android.os.Environment;
import android.text.TextUtils;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.Constant;
import com.fongmi.android.tv.Setting;
import com.fongmi.android.tv.api.config.LiveConfig;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.api.config.WallConfig;
import com.fongmi.android.tv.bean.Config;
import com.fongmi.android.tv.repository.ConfigRepository;
import com.fongmi.android.tv.bean.Device;
import com.fongmi.android.tv.repository.DeviceRepository;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.repository.HistoryRepository;
import com.fongmi.android.tv.repository.KeepRepository;
import com.fongmi.android.tv.bean.Keep;
import com.fongmi.android.tv.db.AppDatabase;
import com.fongmi.android.tv.event.CastEvent;
import com.fongmi.android.tv.event.RefreshEvent;
import com.fongmi.android.tv.event.ServerEvent;
import com.fongmi.android.tv.impl.Callback;
import com.fongmi.android.tv.player.PlaybackCommand;
import com.fongmi.android.tv.player.PlaybackController;
import com.fongmi.android.tv.server.Server;
import com.fongmi.android.tv.server.Nano;
import com.fongmi.android.tv.server.SyncPulls;
import com.fongmi.android.tv.utils.FileUtil;
import com.fongmi.android.tv.utils.ConfigUrlParser;
import com.fongmi.android.tv.utils.Notify;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Path;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import fi.iki.elonen.NanoHTTPD;
import okhttp3.Response;
import okhttp3.FormBody;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.RequestBody;

public class Action implements Process {

    @Override
    public boolean isRequest(NanoHTTPD.IHTTPSession session, String path) {
        return "/action".equals(path);
    }

    @Override
    public NanoHTTPD.Response doResponse(NanoHTTPD.IHTTPSession session, String path, Map<String, String> files) {
        Map<String, String> params = session.getParms();
        String param = params.get("do");
        if ("file".equals(param)) onFile(params);
        else if ("push".equals(param)) onPush(params);
        else if ("cast".equals(param)) onCast(params);
        else if ("sync".equals(param)) onSync(params, session.getRemoteIpAddress());
        else if ("search".equals(param)) onSearch(params);
        else if ("setting".equals(param)) onSetting(params);
        else if ("refresh".equals(param)) onRefresh(params);
        else if ("control".equals(param)) onControl(params);
        else if ("status".equals(param)) return onStatus();
        else if ("transmit".equals(param)) onTransmit(params, files);
        return Nano.success();
    }

    private void onControl(Map<String, String> params) {
        String cmd = params.get("cmd");
        if (TextUtils.isEmpty(cmd) || Server.get().getPlayer() == null) return;
        App.post(() -> {
            PlaybackController player = Server.get().getPlayer();
            if (player == null || player.isRelease()) return;
            switch (cmd) {
                case "play": player.play(); break;
                case "pause": player.pause(); break;
                case "toggle": if (player.isPlaying()) player.pause(); else player.play(); break;
                case "seek_back": player.seekTo(-15000); break;
                case "seek_fwd": player.seekTo(15000); break;
                case "seek_to":
                    try {
                        long target = Long.parseLong(params.getOrDefault("position", "0"));
                        if (target >= 0) player.seekTo(target);
                    } catch (NumberFormatException ignored) {
                    }
                    break;
                case "prev": player.dispatchInput(com.fongmi.android.tv.player.PlaybackInput.action(com.fongmi.android.tv.player.PlaybackInput.Type.PREVIOUS)); break;
                case "next": player.dispatchInput(com.fongmi.android.tv.player.PlaybackInput.action(com.fongmi.android.tv.player.PlaybackInput.Type.NEXT)); break;
                case "speed_up": player.addSpeed(0.25f); break;
                case "speed_down": player.subSpeed(0.25f); break;
                case "speed_reset": player.setSpeed(1.0f); break;
                case "sub_delay_minus":
                    if (player.supportsSubtitleDelay()) {
                        long delay = player.addSubtitleDelay(-500);
                        Notify.show(String.format(Locale.US, "字幕时间轴: %+.1fs", delay / 1000.0));
                    }
                    break;
                case "sub_delay_plus":
                    if (player.supportsSubtitleDelay()) {
                        long delay = player.addSubtitleDelay(500);
                        Notify.show(String.format(Locale.US, "字幕时间轴: %+.1fs", delay / 1000.0));
                    }
                    break;
                case "sub_delay_reset":
                    if (player.supportsSubtitleDelay()) {
                        player.resetSubtitleDelay();
                        Notify.show("字幕时间轴: 0.0s");
                    }
                    break;
                case "vol_down": adjustVolume(android.media.AudioManager.ADJUST_LOWER); break;
                case "vol_up": adjustVolume(android.media.AudioManager.ADJUST_RAISE); break;
                case "mute": adjustVolume(android.media.AudioManager.ADJUST_TOGGLE_MUTE); break;
            }
        });
    }

    private void adjustVolume(int direction) {
        android.media.AudioManager audio = (android.media.AudioManager) App.get().getSystemService(android.content.Context.AUDIO_SERVICE);
        if (audio != null) {
            audio.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, direction, android.media.AudioManager.FLAG_SHOW_UI);
        }
    }

    private NanoHTTPD.Response onStatus() {
        PlaybackController player = Server.get().getPlayer();
        if (player == null) {
            return Nano.success(buildStatusJson(null));
        }
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            return Nano.success(buildStatusJson(player));
        }
        java.util.concurrent.atomic.AtomicReference<String> json = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        App.post(() -> {
            try {
                PlaybackController current = Server.get().getPlayer();
                json.set(buildStatusJson(current != null && !current.isRelease() ? current : null));
            } finally {
                latch.countDown();
            }
        });
        try {
            if (!latch.await(500, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                return Nano.success(buildStatusJson(null));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Nano.success(buildStatusJson(null));
        }
        String result = json.get();
        return Nano.success(result != null ? result : buildStatusJson(null));
    }

    private String buildStatusJson(PlaybackController player) {
        com.google.gson.JsonObject status = new com.google.gson.JsonObject();
        boolean active = player != null && !player.isEmpty();
        status.addProperty("active", active);
        status.addProperty("title", active ? player.getTitle() : "");
        status.addProperty("playing", player != null && player.isPlaying());
        status.addProperty("position", player != null ? player.getPosition() : 0L);
        status.addProperty("duration", player != null ? player.getDuration() : 0L);
        status.addProperty("speed", player != null ? player.getSpeed() : 1.0f);
        status.addProperty("subtitleDelay", player != null ? player.getSubtitleDelay() : 0L);
        return status.toString();
    }

    private void onSearch(Map<String, String> params) {
        String word = params.get("word");
        if (TextUtils.isEmpty(word)) return;
        ServerEvent.search(word);
    }

    private void onPush(Map<String, String> params) {
        String url = params.get("url");
        if (TextUtils.isEmpty(url)) return;
        ServerEvent.push(url);
    }

    private void onSetting(Map<String, String> params) {
        String text = params.get("text");
        String name = params.get("name");
        if (TextUtils.isEmpty(text)) return;
        ServerEvent.setting(text, name);
    }

    private void onFile(Map<String, String> params) {
        String path = params.get("path");
        if (TextUtils.isEmpty(path)) return;
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".xml")) onPlaybackCommand(PlaybackCommand.fromRefresh("danmaku", path));
        else if (lower.endsWith(".apk")) FileUtil.openFile(Path.local(path));
        else if (lower.endsWith(".srt") || lower.endsWith(".ssa") || lower.endsWith(".ass") || lower.endsWith(".vtt") || lower.endsWith(".ttml")) onPlaybackCommand(PlaybackCommand.fromRefresh("subtitle", path));
        else ServerEvent.setting(path);
    }

    private void onRefresh(Map<String, String> params) {
        String type = params.get("type");
        String path = params.get("path");
        if (TextUtils.isEmpty(type)) return;
        if ("live".equals(type)) RefreshEvent.live();
        else onPlaybackCommand(PlaybackCommand.fromRefresh(type, path));
    }

    private void onPlaybackCommand(PlaybackCommand command) {
        PlaybackController player = Server.get().getPlayer();
        if (player != null) player.command(command);
    }

    private void onCast(Map<String, String> params) {
        Config config = Config.objectFrom(params.get("config"));
        Device device = DeviceRepository.get().fromJson(params.get("device"));
        History history = HistoryRepository.get().fromJson(params.get("history"));
        CastEvent.post(ConfigRepository.get().find(config), device, history);
    }

    private void onSync(Map<String, String> params, String peer) {
        boolean keep = Objects.equals(params.get("type"), "keep");
        boolean force = Objects.equals(params.get("force"), "true");
        boolean history = Objects.equals(params.get("type"), "history");
        String mode = Objects.requireNonNullElse(params.get("mode"), "0");
        if (params.get("device") != null && (mode.equals("0") || mode.equals("2"))) {
            Device device = DeviceRepository.get().fromJson(params.get("device"));
            if (history) sendHistory(device, params);
            else if (keep) sendKeep(device);
        }
        if (mode.equals("0") || mode.equals("1")) {
            String callbackPeer = params.get("device") == null ? peer : "";
            if (history) syncHistory(params, force, callbackPeer);
            else if (keep) syncKeep(params, force, callbackPeer);
        }
    }

    private void onTransmit(Map<String, String> params, Map<String, String> files) {
        String type = params.get("type");
        if ("apk".equals(type)) apk(params, files);
        else if ("vod_config".equals(type)) vodConfig(params);
        else if ("wall_config".equals(type)) wallConfig(params, files);
        else if ("push_restore".equals(type)) pushRestore(params, files);
        else if ("pull_restore".equals(type)) pullRestore(params, files);
    }

    private void sendHistory(Device device, Map<String, String> params) {
        try {
            Config config = ConfigRepository.get().find(Config.objectFrom(params.get("config")));
            FormBody.Builder body = new FormBody.Builder();
            body.add("config", config.toString());
            body.add("targets", App.gson().toJson(HistoryRepository.get().all(config.getId())));
            try (Response response = OkHttp.newCall(OkHttp.client(Constant.TIMEOUT_SYNC), device.getIp().concat("/action?do=sync&mode=0&type=history"), body.build()).execute()) {
                if (response.body() != null) response.body().close();
            }
        } catch (Exception e) {
            App.post(() -> Notify.show(e.getMessage()));
        }
    }

    private void sendKeep(Device device) {
        try {
            FormBody.Builder body = new FormBody.Builder();
            body.add("targets", App.gson().toJson(KeepRepository.get().vod()));
            body.add("configs", App.gson().toJson(ConfigRepository.get().urls()));
            try (Response response = OkHttp.newCall(OkHttp.client(Constant.TIMEOUT_SYNC), device.getIp().concat("/action?do=sync&mode=0&type=keep"), body.build()).execute()) {
                if (response.body() != null) response.body().close();
            }
        } catch (Exception e) {
            App.post(() -> Notify.show(e.getMessage()));
        }
    }

    public void syncHistory(Map<String, String> params, boolean force) {
        syncHistory(params, force, "");
    }

    private void syncHistory(Map<String, String> params, boolean force, String peer) {
        Config incoming = Config.objectFrom(params.get("config"));
        Config config = ConfigRepository.get().find(incoming);
        String payload = params.get("targets");
        if (payload == null || !payload.trim().startsWith("[")) return;
        List<History> targets = HistoryRepository.get().listFromJson(payload);
        for (History item : targets) if (item == null || TextUtils.isEmpty(item.getKey())) return;
        boolean replace = SyncPulls.get().consume(peer, "history", incoming.getUrl()) || force;
        if (VodConfig.get().getConfig().equals(config)) {
            HistoryRepository.get().sync(config.getId(), targets, replace);
        } else {
            VodConfig.load(config, getCallback(config.getId(), targets, replace));
        }
    }

    private Callback getCallback(int cid, List<History> targets, boolean force) {
        return new Callback() {
            @Override
            public void success() {
                RefreshEvent.config();
                RefreshEvent.video();
                HistoryRepository.get().sync(cid, targets, force);
            }

            @Override
            public void error(String msg) {
                Notify.show(msg);
            }
        };
    }

    private void syncKeep(Map<String, String> params, boolean force, String peer) {
        String payload = params.get("targets");
        if (payload == null || !payload.trim().startsWith("[")) return;
        List<Keep> targets = KeepRepository.get().listFromJson(payload);
        List<Config> configs = Config.arrayFrom(params.get("configs"));
        boolean replace = SyncPulls.get().consume(peer, "keep", "") || force;
        if (TextUtils.isEmpty(VodConfig.getUrl()) && configs.size() > 0) {
            VodConfig.load(ConfigRepository.get().find(configs.get(0)), getCallback(configs, targets, replace));
        } else {
            KeepRepository.get().sync(configs, targets, replace);
        }
    }

    private Callback getCallback(List<Config> configs, List<Keep> targets, boolean force) {
        return new Callback() {
            @Override
            public void success() {
                RefreshEvent.config();
                RefreshEvent.video();
                KeepRepository.get().sync(configs, targets, force);
            }

            @Override
            public void error(String msg) {
                Notify.show(msg);
            }
        };
    }

    private void apk(Map<String, String> params, Map<String, String> files) {
        for (String k : files.keySet()) {
            String fn = getFileName(params.get(k));
            File temp = new File(files.get(k));
            if (!temp.exists()) continue;
            if (fn.toLowerCase(Locale.ROOT).endsWith(".apk")) {
                File apk = Path.cache(System.currentTimeMillis() + "-" + fn);
                if (Path.tryCopy(temp, apk)) FileUtil.openFile(apk);
            }
            temp.delete();
            break;
        }
    }

    private void vodConfig(Map<String, String> params) {
        String url = params.get("url");
        if (TextUtils.isEmpty(url)) return;
        showProgress();
        VodConfig.load(ConfigRepository.get().find(url, 0), getCallback());
    }

    private void wallConfig(Map<String, String> params, Map<String, String> files) {
        for (String k : files.keySet()) {
            String fn = getFileName(params.get(k));
            File temp = new File(files.get(k));
            if (!temp.exists() || TextUtils.isEmpty(fn)) continue;
            File wall = new File(Path.download(), fn);
            if (!Path.tryCopy(temp, wall)) {
                temp.delete();
                break;
            }
            showProgress();
            WallConfig.load(ConfigRepository.get().find("file://" + Environment.DIRECTORY_DOWNLOADS + "/" + fn, 2), new Callback() {
                @Override
                public void success() {
                    Notify.dismiss();
                }
                @Override
                public void error(String msg) {
                    Notify.dismiss();
                    Notify.show(msg);
                }
            });
            temp.delete();
            break;
        }
    }

    private void pushRestore(Map<String, String> params, Map<String, String> files) {
        for (String k : files.keySet()) {
            String fn = getFileName(params.get(k));
            File temp = new File(files.get(k));
            if (!temp.exists() || TextUtils.isEmpty(fn)) continue;
            File restore = Path.cache(System.currentTimeMillis() + "-" + fn);
            if (!Path.tryCopy(temp, restore)) {
                temp.delete();
                break;
            }
            AppDatabase.restore(restore, new Callback() {
                @Override
                public void error(String msg) { Notify.show(msg); }

                @Override
                public void success() {
                    showProgress();
                    App.post(() -> {
                        AppDatabase.reset();
                        initConfig();
                    }, 3000);
                }
            });
            temp.delete();
            break;
        }
    }

    private String getFileName(String name) {
        return TextUtils.isEmpty(name) ? "" : new File(name).getName();
    }

    private void showProgress() {
        App.post(() -> {
            Activity activity = App.activity();
            if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
            Notify.progress(activity);
        });
    }

    private void pullRestore(Map<String, String> params, Map<String, String> files) {
        String ip = params.get("ip");
        if (TextUtils.isEmpty(ip)) return;
        AppDatabase.backup(new Callback() {
            @Override
            public void error(String msg) {
                Notify.show(msg);
            }

            @Override
            public void success(String path) {
                String type = "push_restore";
                File file = new File(path);
                MediaType mediaType = MediaType.parse("multipart/form-data");
                MultipartBody.Builder body = new MultipartBody.Builder();
                body.setType(MultipartBody.FORM);
                body.addFormDataPart("name", file.getName());
                body.addFormDataPart("files-0", file.getName(), RequestBody.create(mediaType, file));
                OkHttp.newCall(OkHttp.client(Constant.TIMEOUT_TRANSMIT), ip.concat("/action?do=transmit&type=").concat(type), body.build()).enqueue(getCallback());
            }
        });
    }

    private Callback getCallback() {
        return new Callback() {
            @Override
            public void success(String result) {
                Notify.show(result);
                success();
            }

            @Override
            public void success() {
                Notify.dismiss();
                RefreshEvent.history();
                RefreshEvent.config();
                RefreshEvent.video();
            }

            @Override
            public void error(String msg) {
                Notify.dismiss();
                Notify.show(msg);
            }
        };
    }

    private void initConfig() {
        WallConfig.reload();
        List<Config> vodConfigs = getStartupConfigs(0);
        if (vodConfigs.size() == 1) VodConfig.loadCached(vodConfigs.get(0), getCallback());
        else VodConfig.loadCachedWithLive(vodConfigs, getCallback());
        List<Config> liveConfigs = getStartupConfigs(1);
        if (liveConfigs.size() == 1) LiveConfig.loadCached(liveConfigs.get(0), new Callback());
        else LiveConfig.loadCached(liveConfigs, new Callback());
    }

    private List<Config> getStartupConfigs(int type) {
        String value = type == 0 ? Setting.getVodConfigUrls() : Setting.getLiveConfigUrls();
        List<Config> configs = new ArrayList<>();
        for (String url : ConfigUrlParser.parse(value)) configs.add(ConfigRepository.get().find(url, type));
        if (!configs.isEmpty()) return configs;
        configs.add(type == 0 ? Config.vod() : Config.live());
        return configs;
    }
}
