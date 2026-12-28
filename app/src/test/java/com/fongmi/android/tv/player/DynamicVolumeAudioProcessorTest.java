package com.fongmi.android.tv.player;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.Assert.assertEquals;

public class DynamicVolumeAudioProcessorTest {
    private static ByteBuffer buffer(int size) {
        return ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder());
    }

    @Test public void unityGainAcceptsMedia3SharedEmptyBuffer() {
        ByteBuffer empty = androidx.media3.common.audio.AudioProcessor.EMPTY_BUFFER;
        double gain = DynamicVolumeAudioProcessor.processPcm(empty, empty, 1, 32768, 1, 1);
        assertEquals(1, gain, 0);
        assertEquals(0, empty.remaining());
    }

    @Test public void unityGainPreservesExtremesAndOnlyConsumesTheSelectedSlice() {
        ByteBuffer input = buffer(9);
        input.putShort((short) 42).putShort(Short.MIN_VALUE).putShort(Short.MAX_VALUE).put((byte) 7);
        input.limit(7);
        input.position(2);
        ByteBuffer output = buffer(5);
        double gain = DynamicVolumeAudioProcessor.processPcm(input, output, 1, 32768, 1, 1);
        assertEquals(1, gain, 0);
        assertEquals(7, input.position());
        assertEquals(5, output.remaining());
        assertEquals(Short.MIN_VALUE, output.getShort());
        assertEquals(Short.MAX_VALUE, output.getShort());
        assertEquals(7, output.get());
    }

    @Test public void muteDoesNotLatchAfterRaisingLoudness() {
        ByteBuffer input = buffer(4);
        input.putShort((short) 4000).putShort((short) -4000);
        input.flip();
        ByteBuffer output = buffer(4);
        double muted = DynamicVolumeAudioProcessor.processPcm(input, output, 1, 0, 1, 1);
        assertEquals(0, muted, 0);
        assertEquals(0, output.getShort());
        assertEquals(0, output.getShort());
        input.rewind();
        output.clear();
        double gain = DynamicVolumeAudioProcessor.processPcm(input, output, muted, 1000, 0.5, 1);
        assertEquals(0.5, gain, 0);
        assertEquals(1000, output.getShort());
        assertEquals(-1000, output.getShort());
    }

    @Test public void silenceAndEmptyBuffersPreserveLimiterState() {
        for (int size : new int[]{0, 1, 16}) {
            ByteBuffer output = buffer(size);
            double gain = DynamicVolumeAudioProcessor.processPcm(buffer(size), output, 0.25, 1000, 1, 1);
            assertEquals(0.25, gain, 0);
            assertEquals(size, output.remaining());
        }
    }
}
