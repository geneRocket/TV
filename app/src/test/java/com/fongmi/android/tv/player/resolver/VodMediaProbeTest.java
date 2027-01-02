package com.fongmi.android.tv.player.resolver;

import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.Test;
import static org.junit.Assert.*;

public class VodMediaProbeTest {
    private boolean usable(int code, String type, String body) throws Exception {
        try (Response response = new Response.Builder().request(new Request.Builder().url("https://test/video").build())
                .protocol(Protocol.HTTP_1_1).code(code).message("probe").header("Content-Type", type)
                .body(ResponseBody.create(body, null)).build()) {
            return VodMediaProbe.usable(response);
        }
    }

    @Test public void neverReplaysSignedProxyOrUnknownRoutes() {
        assertTrue(VodMediaProbe.eligible("https://cdn.test/movie.m3u8"));
        assertFalse(VodMediaProbe.eligible("https://cdn.test/movie.mp4?sign=abc"));
        assertFalse(VodMediaProbe.eligible("http://127.0.0.1:9978/movie.ts"));
        assertFalse(VodMediaProbe.eligible("https://cdn.test/player"));
        assertFalse(VodMediaProbe.eligible("rtsp://cdn.test/movie.mp4"));
    }

    @Test public void rejectsLoginPageMissingAndEmptyMedia() throws Exception {
        assertFalse(usable(403, "text/plain", "denied"));
        assertFalse(usable(404, "video/mp4", "gone"));
        assertFalse(usable(200, "video/mp4", ""));
        assertFalse(usable(200, "video/mp4", "  <!DOCTYPE html>"));
        assertFalse(usable(200, "text/html", "login"));
        assertFalse(usable(200, "application/json", "{}"));
    }

    @Test public void supportsRangeAndServersThatDeclineRange() throws Exception {
        assertTrue(usable(206, "video/mp4", "ftyp"));
        assertTrue(usable(200, "text/plain", "#EXTM3U"));
        assertTrue(usable(416, "text/plain", ""));
    }
}
