package com.github.catvod.net;

import com.fongmi.android.tv.utils.BoundedCache;
import com.fongmi.android.tv.utils.RemoteContentValidator;
import com.github.catvod.utils.InterfaceCache;
import com.google.gson.JsonParser;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.HttpUrl;
import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.ByteString;

/** Keep the plugin's URL contract. Only declared EXT resources opt in. */
public final class ExtensionCache implements Interceptor {
    private static final int LIMIT = 4 * 1024 * 1024;
    private static final BoundedCache<String, Boolean> urls = new BoundedCache<>(2048);
    private static final Set<String> pending = ConcurrentHashMap.newKeySet();
    private static final BoundedCache<String, Long> attempts = new BoundedCache<>(256);

    public static void register(String url) {
        if (url == null || !url.startsWith("http")) return;
        HttpUrl parsed = HttpUrl.parse(url);
        if (parsed != null) urls.put(parsed.toString(), true);
    }

    public static boolean registered(String url) {
        return urls.get(url) != null;
    }

    public static void clear() {
        urls.clear();
        attempts.clear();
    }

    @Override
    public Response intercept(Chain chain) throws IOException {
        Request request = chain.request();
        String url = request.url().toString();
        if (!registered(url) || !request.method().equals("GET") || request.header("Range") != null)
            return chain.proceed(request);
        long ttl = InterfaceCache.ttl();
        if (ttl == 0) return chain.proceed(request);
        StringBuilder identity = new StringBuilder(url);
        for (int i = 0; i < request.headers().size(); i++) {
            identity.append('\n').append(request.headers().name(i)).append(':').append(request.headers().value(i));
        }
        String key = ByteString.encodeUtf8(identity.toString()).sha256().hex();
        File file = new File(InterfaceCache.directory("ext"), key);
        if (request.tag(ExtensionCache.class) == null) {
            Response cached = read(file, request);
            if (cached != null) {
                if (InterfaceCache.expired(file, ttl)) refresh(key, request);
                return cached;
            }
        }
        Response response = chain.proceed(request);
        if (response.code() == 200 && response.body() != null && response.body().contentLength() <= LIMIT) {
            try {
                byte[] data = response.peekBody(LIMIT + 1L).bytes();
                if (valid(data) && !chain.call().isCanceled() && registered(url) && InterfaceCache.ttl() > 0) {
                    write(file, response.header("Content-Type", ""), data);
                }
            } catch (IOException ignored) {
                // A cache failure must not replace the network response.
            }
        }
        return response;
    }

    private static boolean valid(byte[] data) {
        if (data.length == 0 || data.length > LIMIT) return false;
        String text = new String(data, StandardCharsets.UTF_8).trim();
        if (text.isEmpty() || RemoteContentValidator.isHtml(text)) return false;
        if (text.startsWith("{") || text.startsWith("[")) {
            try {
                JsonParser.parseString(text);
            } catch (RuntimeException invalid) {
                return false;
            }
        }
        return true;
    }

    private void refresh(String key, Request request) {
        long now = System.nanoTime();
        Long last = attempts.get(key);
        if (last != null && now - last < 60_000_000_000L) return;
        if (!pending.add(key)) return;
        attempts.put(key, now);
        Request update = request.newBuilder().tag(ExtensionCache.class, this).build();
        OkHttp.client().newCall(update).enqueue(new Callback() {
            public void onFailure(Call call, IOException error) {
                pending.remove(key);
            }

            public void onResponse(Call call, Response response) {
                response.close();
                pending.remove(key);
            }
        });
    }

    private static Response read(File file, Request request) {
        try (DataInputStream input = new DataInputStream(new FileInputStream(file))) {
            String type = input.readUTF();
            int length = input.readInt();
            if (length <= 0 || length > LIMIT) return null;
            byte[] data = new byte[length];
            input.readFully(data);
            Response.Builder result = new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").header("Content-Length", String.valueOf(length));
            if (!type.isEmpty()) result.header("Content-Type", type);
            return result.body(ResponseBody.create(MediaType.parse(type), data)).build();
        } catch (IOException | IllegalArgumentException invalid) {
            return null;
        }
    }

    private static void write(File file, String type, byte[] data) throws IOException {
        File temp = File.createTempFile("ext", ".tmp", file.getParentFile());
        try {
            try (DataOutputStream out = new DataOutputStream(new FileOutputStream(temp))) {
                out.writeUTF(type);
                out.writeInt(data.length);
                out.write(data);
            }
            temp.renameTo(file);
        } finally {
            temp.delete();
        }
    }
}
