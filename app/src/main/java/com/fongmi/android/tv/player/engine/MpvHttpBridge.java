package com.fongmi.android.tv.player.engine;

import com.fongmi.android.tv.Setting;
import com.fongmi.android.tv.utils.M3u8AdFilter;
import com.github.catvod.net.OkHttp;
import com.github.catvod.net.interceptor.AuthInterceptor;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import fi.iki.elonen.NanoHTTPD;
import okhttp3.Call;
import okhttp3.Request;
import okhttp3.ResponseBody;

/** Loopback-only adapter between native players and the application's OkHttp network policy. */
final class MpvHttpBridge extends NanoHTTPD {
    private final String token = UUID.randomUUID().toString();
    private final Map<String, String> headers;
    private final okhttp3.HttpUrl origin;
    private final Call.Factory mediaCalls;
    private final Call.Factory subtitleCalls;
    private final java.util.Set<Call> active = ConcurrentHashMap.newKeySet();
    private volatile boolean stopped;

    MpvHttpBridge(String mediaUrl, Map<String, String> headers) throws IOException {
        super("127.0.0.1", 0);
        this.origin = okhttp3.HttpUrl.parse(mediaUrl);
        this.headers = new ConcurrentHashMap<>(headers);
        mediaCalls = OkHttp.callFactory(base -> clientForRedirect(base, false));
        subtitleCalls = OkHttp.callFactory(base -> clientForRedirect(base, true));
        start(NanoHTTPD.SOCKET_READ_TIMEOUT, true);
    }

    @Override public void stop() {
        stopped = true;
        for (Call call : active) call.cancel();
        super.stop();
    }

    private okhttp3.Response execute(Call call) throws IOException {
        active.add(call);
        if (stopped) call.cancel();
        return call.execute();
    }

    // Relative DASH and Smooth Streaming URLs require their original base path.
    static boolean supports(String url, String format) {
        okhttp3.HttpUrl parsed = okhttp3.HttpUrl.parse(url);
        if (parsed == null) return false;
        String path = parsed.encodedPath().toLowerCase(java.util.Locale.ROOT);
        String type = format == null ? "" : format.toLowerCase(java.util.Locale.ROOT);
        return !path.endsWith(".mpd") && !path.endsWith(".ism/manifest")
                && !path.endsWith(".isml/manifest") && !type.contains("dash")
                && !type.contains("smoothstreaming") && !type.equals("mpd");
    }

    // Keep format hints used by native demuxers. Base64url itself never contains a dot.
    private static String encode(String url) {
        String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(url.getBytes(StandardCharsets.UTF_8));
        okhttp3.HttpUrl parsed = okhttp3.HttpUrl.parse(url);
        if (parsed == null) return encoded;
        String path = parsed.encodedPath();
        int dot = path.lastIndexOf('.');
        if (dot < 0 || path.length() - dot > 9) return encoded;
        String extension = path.substring(dot + 1);
        return extension.matches("[a-zA-Z0-9]+") ? encoded + "." + extension : encoded;
    }

    String wrap(String url) {
        return "http://127.0.0.1:" + getListeningPort() + "/" + token + "/" + encode(url);
    }

    String wrapSubtitle(String url) {
        return "http://127.0.0.1:" + getListeningPort() + "/" + token + "/sub/" + encode(url);
    }

    @Override public Response serve(IHTTPSession session) {
        String subPrefix = "/" + token + "/sub/";
        String mediaPrefix = "/" + token + "/";
        String uri = session.getUri();
        boolean isSubtitle = uri.startsWith(subPrefix);
        String prefix = isSubtitle ? subPrefix : mediaPrefix;
        boolean isHead = session.getMethod() == Method.HEAD;
        if (!uri.startsWith(prefix) || (!isHead && session.getMethod() != Method.GET)) return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "");
        okhttp3.Response upstream = null;
        Call call = null;
        boolean streaming = false;
        boolean buffered = false;
        try {
            int dot = uri.indexOf('.', prefix.length());
            String encoded = uri.substring(prefix.length(), dot < 0 ? uri.length() : dot);
            String target = new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8);
            okhttp3.HttpUrl url = okhttp3.HttpUrl.parse(target);
            if (url == null) return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "Invalid URL");
            boolean isSameOrigin = sameOrigin(url, origin);
            if (!isSameOrigin && isLocalOrLinkLocal(url) && origin != null && !isLocalOrLinkLocal(origin)) {
                return newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "Blocked local target");
            }
            Request.Builder builder = new Request.Builder().url(url);
            if (isHead) builder.head().header("Accept-Encoding", "identity");
            for (Map.Entry<String, String> h : headers.entrySet()) {
                if (!shouldForwardHeader(h.getKey(), isSameOrigin, isSubtitle)) continue;
                builder.header(h.getKey(), h.getValue());
            }
            String range = isHead ? null : session.getHeaders().get("range");
            // libmpv sends an open-ended range even for the initial HLS playlist.
            if (!isHead && !isSubtitle && "bytes=0-".equalsIgnoreCase(range) && M3u8AdFilter.isLikelyM3u8("", target)) range = null;
            if (range != null) builder.header("Range", range);
            Request request = builder.build();
            if (!isSubtitle || isSameOrigin) request = AuthInterceptor.apply(request, origin);
            call = (isSubtitle ? subtitleCalls : mediaCalls).newCall(request);
            upstream = execute(call);
            if (isHead) {
                final int headCode = upstream.code();
                Response.IStatus headStatus = Response.Status.lookup(headCode);
                if (headStatus == null) headStatus = new Response.IStatus() { public int getRequestStatus() { return headCode; } public String getDescription() { return headCode + " Upstream"; } };
                String headType = upstream.header("Content-Type", "application/octet-stream");
                Response headResult = newFixedLengthResponse(headStatus, headType, "");
                for (String name : new String[]{"Content-Length", "Content-Range", "Accept-Ranges", "ETag", "Last-Modified"}) {
                    String value = upstream.header(name);
                    if (value != null) headResult.addHeader(name, value);
                }
                return headResult;
            }
            // Some HLS endpoints have no playlist extension; identify them by response MIME.
            if (!isSubtitle && "bytes=0-".equalsIgnoreCase(range) && upstream.isSuccessful()
                    && M3u8AdFilter.isLikelyM3u8(upstream.header("Content-Type"), upstream.request().url().toString())) {
                if (upstream.code() == 206) {
                    upstream.close();
                    Request retry = builder.removeHeader("Range").build();
                    active.remove(call);
                    call = mediaCalls.newCall(AuthInterceptor.apply(retry, origin));
                    upstream = execute(call);
                }
                range = null;
            }
            ResponseBody body = upstream.body();
            if (body == null) return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, "Empty response");
            String type = upstream.header("Content-Type", "application/octet-stream");
            InputStream stream = body.byteStream();
            long length = body.contentLength();
            if (!isSubtitle && upstream.code() == 200 && range == null && M3u8AdFilter.isLikelyM3u8(type, upstream.request().url().toString())) {
                com.fongmi.android.tv.utils.M3u8StreamReader.Result readResult = com.fongmi.android.tv.utils.M3u8StreamReader.read(stream);
                if (readResult.exceeded()) {
                    stream = MpvPlaylist.rewriteStream(readResult.replayStream, upstream.request().url().toString(), this::wrap);
                    length = -1;
                } else {
                    byte[] bytes = readResult.bytes;
                    String base = upstream.request().url().toString();
                    if (Setting.isRemoveAd()) {
                        try {
                            bytes = M3u8AdFilter.filterMinorHost(bytes, base);
                        } catch (RuntimeException ignored) {
                        }
                    }
                    String playlist = new String(bytes, StandardCharsets.UTF_8);
                    if (!playlist.isEmpty() && playlist.charAt(0) == '\uFEFF') playlist = playlist.substring(1);
                    if (playlist.trim().startsWith("#EXTM3U")) bytes = MpvPlaylist.rewrite(playlist, base, this::wrap).getBytes(StandardCharsets.UTF_8);
                    buffered = true;
                    stream = new ByteArrayInputStream(bytes);
                    length = bytes.length;
                }
            }
            final int code = upstream.code();
            Response.IStatus status = Response.Status.lookup(code);
            if (status == null) status = new Response.IStatus() { public int getRequestStatus() { return code; } public String getDescription() { return code + " Upstream"; } };
            // NanoHTTPD owns the stream after serve returns. Track the upstream
            // until its body is closed, including while waiting for the next byte.
            if (!buffered) {
                Call owner = call;
                stream = new FilterInputStream(stream) {
                    @Override public void close() throws IOException {
                        try { super.close(); }
                        finally { active.remove(owner); }
                    }
                };
            }
            Response result = length >= 0 ? newFixedLengthResponse(status, type, stream, length) : newChunkedResponse(status, type, stream);
            for (String name : new String[]{"Content-Range", "Accept-Ranges", "ETag", "Last-Modified"}) {
                String value = upstream.header(name);
                if (value != null) result.addHeader(name, value);
            }
            streaming = !buffered;
            return result;
        } catch (Exception e) {
            return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, "Upstream request failed");
        } finally {
            if (!streaming) {
                if (call != null) active.remove(call);
                if (upstream != null) upstream.close();
            }
        }
    }

    static boolean shouldForwardHeader(String name, boolean sameOrigin, boolean isSubtitle) {
        if (name == null || name.isEmpty()) return false;
        if (name.equalsIgnoreCase("host") || name.equalsIgnoreCase("range")
                || name.equalsIgnoreCase("accept-encoding") || name.equalsIgnoreCase("content-length")
                || name.equalsIgnoreCase("transfer-encoding") || name.equalsIgnoreCase("connection")) return false;
        if (sameOrigin) return true;
        // Playlists routinely point at another CDN that checks the source's own headers, which
        // Exo sends everywhere. Only the credentials stay with their origin.
        if (!isSubtitle) return !name.equalsIgnoreCase("authorization") && !name.equalsIgnoreCase("cookie");
        return name.equalsIgnoreCase("user-agent")
                || name.equalsIgnoreCase("accept")
                || name.equalsIgnoreCase("accept-language")
                || name.equalsIgnoreCase("if-none-match")
                || name.equalsIgnoreCase("if-modified-since");
    }

    private okhttp3.OkHttpClient clientForRedirect(okhttp3.OkHttpClient base, boolean isSubtitle) {
        return base.newBuilder().addNetworkInterceptor(chain -> {
            Request req = chain.request();
            okhttp3.HttpUrl url = req.url();
            boolean isSameOrigin = sameOrigin(url, origin);
            if (!isSameOrigin && isLocalOrLinkLocal(url) && origin != null && !isLocalOrLinkLocal(origin)) {
                throw new IOException("Blocked redirect to local address");
            }
            if (isSameOrigin) return chain.proceed(req);
            Request.Builder sanitized = req.newBuilder();
            for (String name : req.headers().names()) {
                if (name.equalsIgnoreCase("host") || name.equalsIgnoreCase("range")
                        || name.equalsIgnoreCase("accept-encoding") || name.equalsIgnoreCase("connection") || name.equalsIgnoreCase("content-length")
                        || name.equalsIgnoreCase("transfer-encoding") || name.equalsIgnoreCase("proxy-authorization")) continue;
                if (!shouldForwardHeader(name, false, isSubtitle)) sanitized.removeHeader(name);
            }
            return chain.proceed(sanitized.build());
        }).build();
    }

    static boolean isLocalOrLinkLocal(okhttp3.HttpUrl url) {
        if (url == null) return false;
        String host = url.host();
        if (host == null || host.isEmpty()) return false;
        String lower = host.toLowerCase(java.util.Locale.ROOT);
        if ("localhost".equals(lower) || lower.endsWith(".localhost")) return true;
        try {
            for (java.net.InetAddress addr : java.net.InetAddress.getAllByName(host)) {
                if (addr.isLoopbackAddress() || addr.isLinkLocalAddress() || addr.isAnyLocalAddress()) return true;
            }
        } catch (java.net.UnknownHostException ignored) {
        }
        return false;
    }

    private static boolean sameOrigin(okhttp3.HttpUrl a, okhttp3.HttpUrl b) {
        return b != null && a.scheme().equals(b.scheme()) && a.host().equals(b.host()) && a.port() == b.port();
    }
}
