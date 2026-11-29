package com.fongmi.android.tv.player;

/** Converts the existing RMS ceiling and linear volume to mpv's compressor settings. */
public final class MpvAudio {
    private static final double MIN_THRESHOLD = 0.00097563;
    private static final double RATIO = 20.0;
    private static final double MIN_CEILING = Math.pow(MIN_THRESHOLD, (RATIO - 1) / RATIO);

    private MpvAudio() {}

    private static double ceiling(int loudness, double systemVolume, double playerVolume) {
        double outputVolume = systemVolume * playerVolume;
        if (outputVolume <= 0) return 1.0;
        return Math.max(0, Math.min(1, loudness / (32768.0 * outputVolume)));
    }

    public static double threshold(int loudness, double systemVolume, double playerVolume) {
        return Math.max(MIN_THRESHOLD, Math.pow(ceiling(loudness, systemVolume, playerVolume), RATIO / (RATIO - 1)));
    }

    public static double volume(int loudness, double systemVolume, double playerVolume) {
        if (loudness <= 0) return 0;
        double ceiling = ceiling(loudness, systemVolume, playerVolume);
        return playerVolume * Math.min(1, ceiling / MIN_CEILING);
    }
}
