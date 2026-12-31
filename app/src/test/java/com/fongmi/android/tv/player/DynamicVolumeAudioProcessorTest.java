package com.fongmi.android.tv.player;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class DynamicVolumeAudioProcessorTest {
    private static ByteBuffer buffer(int size) {
        return ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder());
    }

    @Test public void zeroLoudnessMutesPcmEvenWhileSystemVolumeIsZero() {
        ByteBuffer input = buffer(4);
        input.putShort(Short.MAX_VALUE).putShort(Short.MIN_VALUE).flip();
        ByteBuffer output = buffer(4);
        double gain = DynamicVolumeAudioProcessor.processPcm(input, output, 1, 0, 1, 0);
        assertEquals(0, output.getShort());
        assertEquals(0, output.getShort());
        input.rewind();
        output.clear();
        DynamicVolumeAudioProcessor.processPcm(input, output, gain, 32768, 1, 1);
        assertEquals(Short.MAX_VALUE, output.getShort());
        assertEquals(Short.MIN_VALUE, output.getShort());
    }

    @Test public void systemAndPlayerVolumeJointlyLimitBothChannels() {
        for (double system : new double[]{0.25, 0.5, 1}) {
            for (double player : new double[]{0, 0.25, 0.5, 1}) {
                ByteBuffer input = buffer(4);
                input.putShort((short) 8000).putShort((short) -8000).flip();
                ByteBuffer output = buffer(4);
                DynamicVolumeAudioProcessor.processPcm(input, output, 1, 1000, player, system);
                int expected = (int) Math.min(8000 * player, 1000 / system);
                assertEquals(expected, output.getShort());
                assertEquals(-expected, output.getShort());
            }
        }
    }

    @Test public void suddenPeakIsLimitedAndQuietSpeechRecoversGradually() {
        ByteBuffer input = buffer(2), output = buffer(2);
        double gain = 1;
        for (int value : new int[]{500, 16000, 500, 500, 500}) {
            input.clear();
            input.putShort((short) value).flip();
            output.clear();
            double previous = gain;
            gain = DynamicVolumeAudioProcessor.processPcm(input, output, gain, 1000, 1, 1);
            assertEquals(Math.round(value * gain), output.getShort());
            if (value == 16000) assertEquals(0.0625, gain, 0);
            else if (previous < 1) assertTrue(gain > previous && gain < 1);
        }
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

    @Test public void surroundChannelsShareGainWithoutChangingBalanceOrPolarity() {
        short[] samples = {12000, -6000, 3000, 0, -1500, 750};
        ByteBuffer input = buffer(samples.length * 2), output = buffer(samples.length * 2);
        for (short sample : samples) input.putShort(sample);
        input.flip();
        double gain = DynamicVolumeAudioProcessor.processPcm(input, output, 1, 1000, 1, 1);
        assertTrue(gain > 0 && gain < 1);
        double power = 0;
        for (short sample : samples) {
            int value = output.getShort();
            assertEquals(Math.round(sample * gain), value);
            power += value * value;
        }
        assertEquals(1000, Math.sqrt(power / samples.length), 0.5);
    }

    @Test public void readOnlySliceIgnoresLoudSamplesOutsideItsBounds() {
        ByteBuffer data = buffer(8);
        data.putShort(Short.MAX_VALUE).putShort((short) 400).putShort((short) -400).putShort(Short.MIN_VALUE);
        data.position(2).limit(6);
        ByteBuffer input = data.asReadOnlyBuffer().order(ByteOrder.nativeOrder());
        ByteBuffer output = buffer(4);
        assertEquals(1, DynamicVolumeAudioProcessor.processPcm(input, output, 1, 500, 0.5, 1), 0);
        assertEquals(200, output.getShort());
        assertEquals(-200, output.getShort());
        assertEquals(6, input.position());
        assertEquals(2, data.position());
    }

    @Test public void prolongedQuietAudioRecoversToUnityWithoutAmplification() {
        ByteBuffer input = buffer(2), output = buffer(2);
        double gain = 0.01;
        for (int i = 0; i < 1500; i++) {
            input.clear();
            input.putShort((short) -600).flip();
            output.clear();
            double previous = gain;
            gain = DynamicVolumeAudioProcessor.processPcm(input, output, gain, 1000, 1, 1);
            assertTrue(gain >= previous && gain <= 1);
            assertEquals(Math.round(-600 * gain), output.getShort());
        }
        assertEquals(1, gain, 0);
    }

    @Test public void rapidVolumeAndLoudnessChangesKeepOutputWithinRmsLimit() {
        java.util.Random random = new java.util.Random(123456);
        ByteBuffer input = buffer(512), output = buffer(512);
        double gain = 1;
        for (int step = 0; step < 2000; step++) {
            int samples = 1 + random.nextInt(256);
            input.clear();
            output.clear();
            for (int i = 0; i < samples; i++) input.putShort((short) random.nextInt());
            input.flip();
            int ceiling = step % 17 == 0 ? 0 : random.nextInt(5001);
            double player = random.nextInt(101) / 100.0;
            double system = random.nextInt(16) / 15.0;
            gain = DynamicVolumeAudioProcessor.processPcm(input, output, gain, ceiling, player, system);
            assertTrue(gain >= 0 && gain <= 1);
            assertEquals(0, input.remaining());
            assertEquals(samples * 2, output.remaining());
            double power = 0;
            while (output.hasRemaining()) {
                double value = output.getShort();
                if (ceiling == 0 || player == 0) assertEquals(0, value, 0);
                power += value * value;
            }
            assertTrue("step=" + step, Math.sqrt(power / samples) * system <= ceiling + 0.5);
        }
    }
}
