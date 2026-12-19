package com.fongmi.android.tv.player.engine;

import java.net.URI;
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

    private static String resolve(String base, String value, Function<String, String> proxy) {
        try {
            URI target = URI.create(base).resolve(value);
            if ("http".equalsIgnoreCase(target.getScheme()) || "https".equalsIgnoreCase(target.getScheme())) return proxy.apply(target.toString());
        } catch (IllegalArgumentException ignored) { }
        return value;
    }
}
