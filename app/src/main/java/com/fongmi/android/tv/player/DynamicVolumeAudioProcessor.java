package com.fongmi.android.tv.player;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioManager;
import android.util.Log;

import androidx.media3.common.C;
import androidx.media3.common.audio.BaseAudioProcessor;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.Setting;

import java.nio.ByteBuffer;

public class DynamicVolumeAudioProcessor extends BaseAudioProcessor {

    private static final double TARGET_GAIN = 1D;
    private static volatile double volume = 1.0D;
    private static boolean registered;

    private double gain;

    public DynamicVolumeAudioProcessor() {
        registerReceiver();
    }

    private static synchronized void registerReceiver() {
        if (registered) return;
        // The process-wide receiver must not retain a processor or its PCM buffers.
        try {
            androidx.core.content.ContextCompat.registerReceiver(App.get(), new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    updateVolume();
                }
            }, new IntentFilter("android.media.VOLUME_CHANGED_ACTION"), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED);
            registered = true;
        } catch (SecurityException error) {
            Log.w("DynamicVolume", "Volume broadcasts unavailable", error);
        }
        updateVolume();
    }

    private static void updateVolume() {
        try {
            AudioManager manager = (AudioManager) App.get().getSystemService(Context.AUDIO_SERVICE);
            int max = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            volume = max == 0 ? 0D : manager.getStreamVolume(AudioManager.STREAM_MUSIC) / (double) max;
        } catch (Exception ignored) {
        }
    }

    @Override
    protected AudioFormat onConfigure(AudioFormat inputAudioFormat) {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) return AudioFormat.NOT_SET;
        gain = TARGET_GAIN;
        return inputAudioFormat;
    }

    private double getVolume() {
        return volume;
    }

    @Override
    public void queueInput(ByteBuffer inputBuffer) {
        ByteBuffer outputBuffer = replaceOutputBuffer(inputBuffer.remaining());
        gain = processPcm(inputBuffer, outputBuffer, gain, Setting.getLoudness(), Setting.getVolumeScale(), getVolume());
    }

    /** Consumes the input slice and returns the limiter gain for the next buffer. */
    static double processPcm(ByteBuffer inputBuffer, ByteBuffer outputBuffer, double gain,
                             double maxVolume, double volumeScale, double volumeRatio) {
        // Mute the queued PCM independently of the current Android mixer volume.
        if (maxVolume <= 0) {
            applyGain(inputBuffer, outputBuffer, 0);
            return 0;
        }
        double currentVolume = calculateRms(inputBuffer);
        if (currentVolume != 0 && volumeRatio > 0 && volumeScale > 0) {
            if (gain <= 0D) gain = TARGET_GAIN;
            double maxGain = maxVolume / (currentVolume * volumeRatio * volumeScale);
            double currentVolumeAfterGain = currentVolume * gain * volumeRatio * volumeScale;
            if (currentVolumeAfterGain > maxVolume) {
                gain = Math.min(gain, maxGain);
            } else if (gain < TARGET_GAIN) {
                gain = Math.min(gain * 1.005D, TARGET_GAIN);
            }
            gain = Math.min(gain, maxGain);
        }
        applyGain(inputBuffer, outputBuffer, gain * volumeScale);
        return gain;
    }

    private static double calculateRms(ByteBuffer inputBuffer) {
        int samples = inputBuffer.remaining() / 2;
        if (samples == 0) return 0D;
        int end = inputBuffer.position() + samples * 2;
        double sum = 0D;
        for (int i = inputBuffer.position(); i < end; i += 2) {
            double sample = inputBuffer.getShort(i);
            sum += sample * sample;
        }
        return Math.sqrt(sum / samples);
    }

    private static void applyGain(ByteBuffer inputBuffer, ByteBuffer outputBuffer, double gain) {
        final int position = inputBuffer.position();
        final int limit = inputBuffer.limit();
        final int end = position + ((limit - position) / 2) * 2;
        // Preserve the original PCM bytes when no attenuation is needed.
        if (gain == 1D && inputBuffer.order() == outputBuffer.order()) {
            // Media3 may use the same EMPTY_BUFFER for input and output before the first sample.
            if (inputBuffer.hasRemaining()) outputBuffer.put(inputBuffer);
            outputBuffer.flip();
            return;
        }

        for (int i = position; i < end; i += 2) {
            outputBuffer.putShort(saturateToShort(inputBuffer.getShort(i) * gain));
        }
        for (int i = end; i < limit; i++) outputBuffer.put(inputBuffer.get(i));

        inputBuffer.position(limit);
        outputBuffer.flip();
    }

    private static short saturateToShort(double value) {
        long rounded = Math.round(value);
        if (rounded > Short.MAX_VALUE) return Short.MAX_VALUE;
        if (rounded < Short.MIN_VALUE) return Short.MIN_VALUE;
        return (short) rounded;
    }

    @Override
    protected void onReset() {
        gain = TARGET_GAIN;
    }

}
