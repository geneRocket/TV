package com.fongmi.android.tv.player;

import android.content.Intent;
import android.media.AudioManager;
import android.os.Looper;

import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessingPipeline;
import androidx.media3.common.audio.AudioProcessor.AudioFormat;
import androidx.media3.common.audio.ToInt16PcmAudioProcessor;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.Setting;
import com.github.catvod.utils.Prefers;
import com.google.common.collect.ImmutableList;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, manifest = Config.NONE, application = AudioLevelIntegrationTest.AudioApp.class)
public class AudioLevelIntegrationTest {
    public static class AudioApp extends App {
        @Override public void onCreate() { /* No network or cast services in audio tests. */ }
    }

    private AudioManager audio;

    @Before public void setup() {
        // Config.NONE omits the permission normally contributed by AndroidX Core.
        shadowOf(App.get()).grantPermissions(App.get().getPackageName() + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION");
        audio = App.get().getSystemService(AudioManager.class);
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC), 0);
        Prefers.getPrefers().edit().clear().commit();
        // Robolectric replaces the application and its registered receivers between cases.
        ReflectionHelpers.setStaticField(DynamicVolumeAudioProcessor.class, "registered", false);
    }

    private DynamicVolumeAudioProcessor processor() throws Exception {
        DynamicVolumeAudioProcessor processor = new DynamicVolumeAudioProcessor();
        processor.configure(new AudioFormat(48000, 2, C.ENCODING_PCM_16BIT));
        processor.flush();
        assertTrue(processor.isActive());
        return processor;
    }

    private static ByteBuffer buffer(int bytes) {
        return ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
    }

    private static void check(DynamicVolumeAudioProcessor processor, int expected) {
        ByteBuffer input = buffer(4);
        input.putShort((short) 8000).putShort((short) -8000).flip();
        processor.queueInput(input);
        assertFalse(input.hasRemaining());
        ByteBuffer output = processor.getOutput();
        assertEquals(4, output.remaining());
        assertEquals(expected, output.getShort());
        assertEquals(-expected, output.getShort());
    }

    @Test public void liveSettingChangesAffectNextBufferWithoutRecreatingPlayer() throws Exception {
        DynamicVolumeAudioProcessor processor = processor();
        check(processor, Setting.LOUDNESS_DEFAULT);
        Setting.putLoudness(500);
        check(processor, 500);
        Setting.putLoudness(0);
        check(processor, 0);
        Setting.putLoudness(2000);
        check(processor, 2000);
    }

    @Test public void savedVolumeAndLoudnessSurviveProcessorReplacement() throws Exception {
        Setting.putVolumeScale(0.25f);
        Setting.putLoudness(3000);
        check(processor(), 2000);
        Setting.putLoudness(750);
        check(processor(), 750);
        assertEquals(0.25f, Setting.getVolumeScale(), 0f);
    }

    @Test public void musicVolumeBroadcastRecomputesLimitOnRunningProcessor() throws Exception {
        int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, max / 2, 0);
        DynamicVolumeAudioProcessor processor = processor();
        int current = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
        assertTrue(current > 0 && current < max);
        check(processor, Math.round(Setting.LOUDNESS_DEFAULT * (float) max / current));
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, max, 0);
        App.get().sendBroadcast(new Intent("android.media.VOLUME_CHANGED_ACTION"));
        shadowOf(Looper.getMainLooper()).idle();
        check(processor, Setting.LOUDNESS_DEFAULT);
    }

    @Test public void newTrackDoesNotInheritAttenuationFromPreviousTrack() throws Exception {
        DynamicVolumeAudioProcessor processor = processor();
        Setting.putLoudness(100);
        check(processor, 100);
        processor.queueEndOfStream();
        assertTrue(processor.isEnded());
        Setting.putLoudness(32768);
        processor.reset();
        processor.configure(new AudioFormat(44100, 2, C.ENCODING_PCM_16BIT));
        processor.flush();
        check(processor, 8000);
    }

    @Test public void corruptPreferenceFallsBackToDefaultOnActualPcm() throws Exception {
        Prefers.getPrefers().edit().putString("loudness", "invalid").commit();
        check(processor(), Setting.LOUDNESS_DEFAULT);
    }

    @Test public void rawFloatRequiresConversionBeforeLimiterCanProcessIt() throws Exception {
        DynamicVolumeAudioProcessor processor = new DynamicVolumeAudioProcessor();
        assertEquals(AudioFormat.NOT_SET, processor.configure(new AudioFormat(48000, 2, C.ENCODING_PCM_FLOAT)));
        processor.flush();
        assertFalse(processor.isActive());
        processor.configure(new AudioFormat(48000, 2, C.ENCODING_PCM_16BIT));
        processor.flush();
        assertTrue(processor.isActive());
        check(processor, Setting.LOUDNESS_DEFAULT);
    }

    @Test public void highResolutionPcmIsLimitedAfterMedia3Conversion() throws Exception {
        for (int encoding : new int[]{C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT}) {
            AudioProcessingPipeline chain = new AudioProcessingPipeline(ImmutableList.of(
                    new ToInt16PcmAudioProcessor(), new DynamicVolumeAudioProcessor()));
            AudioFormat output = chain.configure(new AudioFormat(48000, 2, encoding));
            chain.flush();
            assertEquals(C.ENCODING_PCM_16BIT, output.encoding);
            ByteBuffer input = buffer(8);
            if (encoding == C.ENCODING_PCM_FLOAT) input.putFloat(0.5f).putFloat(-0.5f);
            else if (encoding == C.ENCODING_PCM_32BIT) input.putInt(1 << 30).putInt(-(1 << 30));
            else input.put(new byte[]{0, 0, 64, 0, 0, -64});
            input.flip();
            chain.queueInput(input);
            ByteBuffer samples = chain.getOutput();
            assertEquals(4, samples.remaining());
            assertEquals(1000, samples.getShort());
            assertEquals(-1000, samples.getShort());
            chain.reset();
        }
    }
}
