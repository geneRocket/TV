package com.fongmi.android.tv.player.exo;

import androidx.media3.common.DataReader;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.ParserException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Pattern;

/** Inspect only the beginning of a response, then replay it to the real Media3 reader. */
final class MediaPrefix implements DataReader {
    // An explicit generic MIME prevents Media3 from trusting a misleading .m3u8 or .mpd suffix.
    static final String PROGRESSIVE = "application/octet-stream";
    private static final Pattern XML_PREFIX = Pattern.compile("(?s)^(?:\\s++|<\\?.*?\\?>|<!--.*?-->)*+");
    private static final Pattern DASH = Pattern.compile("^<(?:[\\w.-]+:)?MPD(?:[\\s/>])");
    private static final Pattern SMOOTH = Pattern.compile("^<SmoothStreamingMedia(?:[\\s/>])");
    private final DataReader upstream;
    private final byte[] bytes = new byte[4096];
    private int size;
    private int offset;

    MediaPrefix(DataReader upstream) {
        this.upstream = upstream;
    }

    String sniff(String contentType) throws IOException {
        String text = "";
        while (size < bytes.length) {
            int count = upstream.read(bytes, size, bytes.length - size);
            if (count <= 0) break;
            size += count;
            int first = bytes[0] & 0xff;
            if (first != 0xef && first != '<' && first != '#' && !Character.isWhitespace(first)) return PROGRESSIVE;
            text = new String(bytes, 0, size, StandardCharsets.UTF_8);
            if (text.startsWith("\uFEFF")) text = text.substring(1);
            text = XML_PREFIX.matcher(text).replaceFirst("");
            if (text.startsWith("#EXTM3U")) return MimeTypes.APPLICATION_M3U8;
            if (DASH.matcher(text).find()) return MimeTypes.APPLICATION_MPD;
            if (SMOOTH.matcher(text).find()) return MimeTypes.APPLICATION_SS;
            if (text.regionMatches(true, 0, "<html", 0, 5)
                    || text.regionMatches(true, 0, "<!doctype html", 0, 14)) {
                // Not a network failure: retrying would fetch the same page.
                throw ParserException.createForMalformedContainer("Media endpoint returned HTML", null);
            }
            // Do not wait for a full buffer on live binary streams or slow connections.
            if (!text.isEmpty() && !text.startsWith("<") && !"\uFFFD".equals(text)
                    && !"#EXTM3U".startsWith(text)) return PROGRESSIVE;
        }
        if (size == 0) throw new IOException("Empty media response");
        String type = contentType.toLowerCase(Locale.ROOT).split(";", 2)[0].trim();
        if (text.startsWith("<")) {
            if (type.equals(MimeTypes.APPLICATION_MPD)) return MimeTypes.APPLICATION_MPD;
            if (type.equals(MimeTypes.APPLICATION_SS)) return MimeTypes.APPLICATION_SS;
        }
        return PROGRESSIVE;
    }

    @Override
    public int read(byte[] buffer, int start, int length) throws IOException {
        if (offset == size) return upstream.read(buffer, start, length);
        int count = Math.min(length, size - offset);
        System.arraycopy(bytes, offset, buffer, start, count);
        offset += count;
        return count;
    }
}
