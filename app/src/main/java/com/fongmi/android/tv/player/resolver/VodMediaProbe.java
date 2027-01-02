package com.fongmi.android.tv.player.resolver;

import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.player.PlaybackHeaders;
import com.fongmi.android.tv.player.vod.VodPreloadPolicy;
import com.fongmi.android.tv.repository.SpiderRepository;
import com.github.catvod.net.HttpCallScope;
import com.github.catvod.net.OkHttp;

import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import okhttp3.Call;
import okhttp3.Request;
import okhttp3.Response;

/** Only reject a speculative shortcut. A normal selection can still fetch a fresh URL. */
final class VodMediaProbe {
    static boolean usable(Site site, String url, SpiderRepository.PreparedPlayer player) {
        Result result;
        if (player != null) {
            result = player.preview();
            if (result == null || result.getParse(1) != 0 || result.getJx() != 0 || result.getDrm() != null
                    || result.getUrl().isMulti() || !result.getPlayUrl().isEmpty()) return true;
        } else {
            if (!site.getPlayUrl().isEmpty()) return true;
            result = new Result();
            result.setUrl(url);
        }
        String media = result.getRealUrl();
        if (!eligible(media)) return true;
        result.applyHeaderDefaults(site.getHeader());
        try {
            HttpCallScope.throwIfCancelled();
            Request request = new Request.Builder().url(media)
                    .headers(PlaybackHeaders.toHeaders(PlaybackHeaders.applyUserAgent(result.getHeaders())))
                    .header("Range", "bytes=0-511").build();
            Call call = HttpCallScope.track(OkHttp.client().newCall(request));
            call.timeout().timeout(2, TimeUnit.SECONDS);
            try (Response response = call.execute()) { return usable(response); }
        } catch (IOException | IllegalArgumentException ignored) {
            // Short probes and Range are optional. Do not blacklist a slow source.
            return true;
        }
    }

    static boolean eligible(String url) {
        if (url == null || url.contains("?") || url.contains("#") || !VodPreloadPolicy.remoteHttp(url)) return false;
        String lower = url.toLowerCase(Locale.ROOT);
        return lower.endsWith(".mp4") || lower.endsWith(".mkv") || lower.endsWith(".m3u8") || lower.endsWith(".ts");
    }

    static boolean usable(Response response) throws IOException {
        int code = response.code();
        if (code == 405 || code == 416 || code == 501) return true;
        if (!response.isSuccessful() || response.body() == null) return false;
        String type = response.header("Content-Type", "").toLowerCase(Locale.ROOT);
        if (type.startsWith("text/html") || type.startsWith("application/json")) return false;
        if (!response.body().source().request(1)) return false;
        String prefix = response.peekBody(64).string().trim().toLowerCase(Locale.ROOT);
        return !prefix.startsWith("<!doctype html") && !prefix.startsWith("<html") && !prefix.startsWith("{");
    }
}
