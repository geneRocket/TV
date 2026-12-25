package com.fongmi.android.tv.utils;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class M3u8StreamReaderTest {

    @Test
    public void readsCompletePayloadWithinLimit() throws Exception {
        byte[] data = "#EXTM3U\n#EXTINF:6,\nseg.ts\n".getBytes(StandardCharsets.UTF_8);
        M3u8StreamReader.Result result = M3u8StreamReader.read(new ByteArrayInputStream(data), data.length);
        assertFalse(result.exceeded());
        assertNull(result.replayStream);
        assertArrayEquals(data, result.bytes);
    }

    @Test
    public void replaysEntireStreamLosslesslyWhenLimitExceeded() throws Exception {
        byte[] data = new byte[20_000];
        for (int i = 0; i < data.length; i++) data[i] = (byte) (i % 127);

        M3u8StreamReader.Result result = M3u8StreamReader.read(new ByteArrayInputStream(data), 1024);
        assertTrue(result.exceeded());
        assertNull(result.bytes);
        assertArrayEquals(data, drain(result.replayStream));
    }

    private static byte[] drain(InputStream input) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        int n;
        while ((n = input.read(buf)) != -1) out.write(buf, 0, n);
        return out.toByteArray();
    }
}
