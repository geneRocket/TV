package com.fongmi.android.tv.server;

import com.fongmi.android.tv.event.ErrorEvent;
import com.fongmi.android.tv.player.PlayerType;
import com.fongmi.android.tv.player.PlaybackDiagnostics;

import org.junit.Test;

import java.util.Collections;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

import static org.junit.Assert.*;

public class PlaybackErrorsTest {
    @Test public void recentErrorsAreReadableAndClearableFromRemotePage() throws Exception {
        Nano server = new Nano(0);
        server.start(2000, true);
        try {
            OkHttpClient client = new OkHttpClient();
            String host = "http://127.0.0.1:" + server.getListeningPort();
            Request.Builder api = new Request.Builder().url(host + "/playback-errors");
            try (Response res = client.newCall(api.build()).execute()) {
                assertEquals(403, res.code());
            }
            api.header("X-TV-Diagnostics", "1");
            try (Response res = client.newCall(api.header("Origin", "http://elsewhere").build()).execute()) {
                assertEquals(403, res.code());
            }
            api.header("Origin", host);
            for (int i = 1; i <= 21; i++) {
                PlaybackDiagnostics.record(i == 21 ? PlayerType.EXO : i == 20 ? PlayerType.IJK : PlayerType.MPV,
                        0, "https://example.org/" + i + "?token=test", Collections.singletonMap("Authorization", "Bearer sample"),
                        "hls", ErrorEvent.url(1, 1004),
                        new IllegalStateException("outer", new IllegalArgumentException("inner")));
            }
            try (Response res = client.newCall(api.build()).execute()) {
                assertEquals(200, res.code());
                assertEquals("no-store", res.header("Cache-Control"));
                String body = res.body().string();
                assertTrue(body.contains("1004"));
                assertTrue(body.contains("Exo") && body.contains("IJK") && body.contains("MPV"));
                assertEquals(20, body.split("Bearer sample", -1).length - 1);
                assertTrue(body.contains("Caused by: java.lang.IllegalArgumentException: inner"));
                assertTrue(body.contains("Bearer sample"));
                assertTrue(body.contains("/21?token=test"));
                assertTrue(body.indexOf("/21?") < body.indexOf("/2?"));
                assertFalse(body.contains("/1?"));
            }
            try (Response res = client.newCall(api.post(RequestBody.create(new byte[0])).build()).execute()) {
                assertEquals(200, res.code());
            }
            try (Response res = client.newCall(api.get().build()).execute()) {
                assertEquals("", res.body().string());
            }
        } finally {
            server.stop();
        }
    }
}
