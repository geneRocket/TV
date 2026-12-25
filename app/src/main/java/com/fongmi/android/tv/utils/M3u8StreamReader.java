package com.fongmi.android.tv.utils;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.util.Arrays;

/** Bounded reader for M3U8 playlists that preserves the original stream when exceeding the byte cap. */
public final class M3u8StreamReader {

    public static final int MAX_FILTER_BYTES = 2 * 1024 * 1024;

    private M3u8StreamReader() {}

    public static Result read(InputStream input) throws IOException {
        return read(input, MAX_FILTER_BYTES);
    }

    public static Result read(InputStream input, int maxBytes) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int n;
        while ((n = input.read(chunk)) != -1) {
            if (buffer.size() + n > maxBytes) {
                InputStream replay = new SequenceInputStream(
                        new ByteArrayInputStream(buffer.toByteArray()),
                        new ByteArrayInputStream(Arrays.copyOf(chunk, n)));
                return new Result(null, new SequenceInputStream(replay, input));
            }
            buffer.write(chunk, 0, n);
        }
        return new Result(buffer.toByteArray(), null);
    }

    public static final class Result {
        public final byte[] bytes;
        public final InputStream replayStream;

        private Result(byte[] bytes, InputStream replayStream) {
            this.bytes = bytes;
            this.replayStream = replayStream;
        }

        public boolean exceeded() {
            return bytes == null;
        }
    }
}
