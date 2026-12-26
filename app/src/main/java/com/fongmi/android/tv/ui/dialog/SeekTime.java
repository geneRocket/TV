package com.fongmi.android.tv.ui.dialog;

final class SeekTime {
    private SeekTime() {}

    // Read from the right, so 5, 105 and 10105 mean 5s, 1m05s and 1h01m05s.
    static long parse(CharSequence digits, long duration) {
        if (digits == null || digits.length() == 0 || digits.length() > 6) return -1;
        int value = 0;
        for (int i = 0; i < digits.length(); i++) {
            int digit = Character.digit(digits.charAt(i), 10);
            if (digit < 0) return -1;
            value = value * 10 + digit;
        }
        int seconds = value % 100;
        int minutes = value / 100 % 100;
        int hours = value / 10000;
        if (seconds >= 60 || minutes >= 60) return -1;
        long target = (hours * 3600L + minutes * 60L + seconds) * 1000;
        return target < duration ? target : -1;
    }
}
