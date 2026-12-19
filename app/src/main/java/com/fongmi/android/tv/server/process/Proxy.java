package com.fongmi.android.tv.server.process;

import com.fongmi.android.tv.api.loader.BaseLoader;
import com.fongmi.android.tv.server.Nano;

import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;

import fi.iki.elonen.NanoHTTPD;
import fi.iki.elonen.NanoHTTPD.Response;
import fi.iki.elonen.NanoHTTPD.Response.IStatus;
import fi.iki.elonen.NanoHTTPD.Response.Status;

public class Proxy implements Process {

    private static final String INVALID_RESPONSE = "Invalid proxy response";
    private static final String INVALID_M3U8 = "Invalid M3U8 manifest from upstream proxy";
    private static final byte[] EXTM3U = "#EXTM3U".getBytes(StandardCharsets.US_ASCII);
    private static final int M3U8_PEEK_BYTES = 256;

    @Override
    public boolean isRequest(NanoHTTPD.IHTTPSession session, String path) {
        return "/proxy".equals(path);
    }

    @Override
    public NanoHTTPD.Response doResponse(NanoHTTPD.IHTTPSession session, String path, Map<String, String> files) {
        try {
            Map<String, String> params = session.getParms();
            for (Map.Entry<String, String> entry : session.getHeaders().entrySet()) {
                params.putIfAbsent(entry.getKey(), entry.getValue());
            }
            return toResponse(BaseLoader.get().proxyLocal(params), params);
        } catch (Exception e) {
            return Nano.error(e.getMessage() == null ? INVALID_RESPONSE : e.getMessage());
        }
    }

    static Response toResponse(Object[] result) throws IOException {
        return toResponse(result, null);
    }

    static Response toResponse(Object[] result, Map<String, String> params) throws IOException {
        if (result == null || result.length == 0) return Nano.error(INVALID_RESPONSE);
        if (result[0] instanceof Response) return (Response) result[0];
        if (result.length < 3 || (result[2] != null && !(result[2] instanceof InputStream))) return Nano.error(INVALID_RESPONSE);

        int code = result[0] instanceof Integer ? (Integer) result[0] : 0;
        InputStream body = (InputStream) result[2];
        if (code < 100 || code > 599 || (result[1] != null && !(result[1] instanceof String))) {
            if (body != null) body.close();
            return Nano.error(INVALID_RESPONSE);
        }
        String mimeType = (String) result[1];
        if (code == 200 && body != null && isM3u8Proxy(params) && !isBinaryMediaMime(mimeType)) {
            PushbackInputStream peekStream = new PushbackInputStream(body, M3U8_PEEK_BYTES);
            if (!looksLikeM3u8OrTs(peekStream)) {
                peekStream.close();
                return Nano.error(toStatus(502), INVALID_M3U8);
            }
            body = peekStream;
        }
        Response response = NanoHTTPD.newChunkedResponse(toStatus(code), mimeType, body);
        if (result.length > 3 && result[3] instanceof Map<?, ?>) {
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) result[3]).entrySet()) {
                if (!(entry.getKey() instanceof String) || !(entry.getValue() instanceof String)) continue;
                String name = (String) entry.getKey();
                if (name.equalsIgnoreCase("Content-Length") || name.equalsIgnoreCase("Transfer-Encoding")) continue;
                response.addHeader(name, (String) entry.getValue());
            }
        }
        return response;
    }

    private static boolean isM3u8Proxy(Map<String, String> params) {
        return params != null && "m3u8".equalsIgnoreCase(params.get("do"));
    }

    private static boolean isBinaryMediaMime(String mimeType) {
        if (mimeType == null) return false;
        String lower = mimeType.toLowerCase(Locale.ROOT);
        return lower.contains("video/") || lower.contains("audio/") || lower.contains("mp2t") || lower.contains("octet-stream");
    }

    private static boolean looksLikeM3u8OrTs(PushbackInputStream stream) throws IOException {
        byte[] buf = new byte[M3U8_PEEK_BYTES];
        int total = 0;
        while (total < buf.length) {
            int n = stream.read(buf, total, buf.length - total);
            if (n == -1) break;
            total += n;
        }
        if (total == 0) return false;
        stream.unread(buf, 0, total);
        int i = 0;
        if (total >= 3 && (buf[0] & 0xFF) == 0xEF && (buf[1] & 0xFF) == 0xBB && (buf[2] & 0xFF) == 0xBF) {
            i = 3;
        }
        while (i < total) {
            byte b = buf[i];
            if (b == ' ' || b == '\t' || b == '\r' || b == '\n') i++;
            else break;
        }
        if (i >= total) return false;
        if (i == 0 && looksLikeMpegTs(buf, total)) return true;
        if (total - i < EXTM3U.length) return false;
        for (int j = 0; j < EXTM3U.length; j++) {
            if (buf[i + j] != EXTM3U[j]) return false;
        }
        return true;
    }

    private static boolean looksLikeMpegTs(byte[] buf, int total) {
        if (total <= 0 || buf[0] != 0x47) return false;
        if (total >= 189) return buf[188] == 0x47;
        for (int i = 1; i < total; i++) {
            int b = buf[i] & 0xFF;
            if (b < 0x20 || b > 0x7E) return true;
        }
        return false;
    }

    private static IStatus toStatus(int code) {
        Status known = Status.lookup(code);
        if (known != null) return known;
        return new IStatus() {
            @Override
            public String getDescription() {
                return code + " Proxy Status";
            }

            @Override
            public int getRequestStatus() {
                return code;
            }
        };
    }

}
