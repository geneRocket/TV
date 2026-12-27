package com.fongmi.android.tv.player.engine;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import okio.Buffer;
import okio.BufferedSource;
import okio.ForwardingSource;
import okio.Okio;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class MpvPlaylist {
    private static final Pattern ATTRIBUTE = Pattern.compile("URI=\"([^\"]+)\"");

    static String rewrite(String content, String base, Function<String, String> proxy) {
        StringBuilder result = new StringBuilder(content.length() + 1024);
        for (String line : content.split("\n", -1)) {
            String text = line.trim();
            if (text.startsWith("#")) {
                if (line.indexOf("URI=\"") >= 0) {
                    Matcher matcher = ATTRIBUTE.matcher(line);
                    StringBuffer out = new StringBuffer(line.length() + 64);
                    while (matcher.find()) matcher.appendReplacement(out, Matcher.quoteReplacement("URI=\"" + resolve(base, matcher.group(1), proxy) + "\""));
                    matcher.appendTail(out);
                    line = out.toString();
                }
            } else if (!text.isEmpty()) {
                line = resolve(base, text, proxy);
            }
            if (result.length() > 0) result.append('\n');
            result.append(line);
        }
        return result.toString();
    }

    // Large manifests still need proxy URLs, even when ad filtering is skipped.
    static InputStream rewriteStream(InputStream input, String base, Function<String, String> proxy) throws IOException {
        BufferedSource source = Okio.buffer(Okio.source(input));
        source.request(1024);
        String header = source.peek().readUtf8(Math.min(1024, source.getBuffer().size()));
        if (header.startsWith("\uFEFF")) header = header.substring(1);
        header = header.trim();
        if (!header.startsWith("#EXTM3U")) return source.inputStream();
        return Okio.buffer(new ForwardingSource(source) {
            private final Buffer pending = new Buffer();
            private boolean first = true;

            @Override public long read(Buffer sink, long count) throws IOException {
                if (count == 0) return 0;
                if (pending.size() == 0) {
                    if (source.exhausted()) return -1;
                    long limit = 2 * 1024 * 1024;
                    long end = source.indexOf((byte) '\n', 0, limit);
                    if (end < 0 && source.request(limit)) throw new IOException("Playlist line too long");
                    String line = source.readUtf8Line();
                    if (line == null) return -1;
                    if (first && line.startsWith("\uFEFF")) line = line.substring(1);
                    first = false;
                    pending.writeUtf8(rewrite(line, base, proxy)).writeByte('\n');
                }
                return pending.read(sink, count);
            }
        }).inputStream();
    }

    private static String resolve(String base, String value, Function<String, String> proxy) {
        try {
            // URI.resolve("?…") drops the last path segment on the JVM.
            URI target = value.startsWith("?") ? URI.create(base.split("[?#]", 2)[0] + value)
                    : URI.create(base).resolve(value);
            if ("http".equalsIgnoreCase(target.getScheme()) || "https".equalsIgnoreCase(target.getScheme())) return proxy.apply(target.toString());
        } catch (IllegalArgumentException ignored) { }
        return value;
    }
}
