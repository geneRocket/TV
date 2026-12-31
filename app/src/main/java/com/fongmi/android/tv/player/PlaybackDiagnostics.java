package com.fongmi.android.tv.player;

import android.os.Build;

import androidx.media3.common.PlaybackException;
import androidx.media3.datasource.HttpDataSource;

import com.fongmi.android.tv.event.ErrorEvent;
import com.fongmi.android.tv.player.vod.PlaybackMetrics;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;
import java.util.Map;

/** Process-local snapshots. Never write signed URLs or credentials to disk or Logcat. */
public final class PlaybackDiagnostics {
    private static final ArrayDeque<String> recent = new ArrayDeque<>();
    private static final int LIMIT = 20;

    private PlaybackDiagnostics() {}

    public static void record(int player, int decode, String url, Map<String, String> headers,
                              String format, ErrorEvent event, Throwable cause) {
        try {
            StringWriter buffer = new StringWriter();
            PrintWriter out = new PrintWriter(buffer);
            String engine = PlayerType.isExo(player) ? "Exo" : player == PlayerType.MPV ? "MPV" : "IJK";
            out.println(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US).format(new Date())
                    + "  " + engine + "  " + event.getType() + "  code=" + event.getCode());
            out.println(Build.MANUFACTURER + " " + Build.MODEL + "  Android " + Build.VERSION.RELEASE
                    + " (API " + Build.VERSION.SDK_INT + ")  decode=" + decode + "  format=" + format);
            if (event.isExtract()) out.println(event.getMsg());
            if (url != null) out.println("URL: " + url);
            if (headers != null && !headers.isEmpty()) out.println("Playback headers: " + headers);
            if (cause instanceof PlaybackException) out.println(((PlaybackException) cause).getErrorCodeName());
            Throwable current = cause;
            for (int i = 0; current != null && i < 16; i++, current = current.getCause()) {
                if (current instanceof HttpDataSource.HttpDataSourceException) {
                    HttpDataSource.HttpDataSourceException http = (HttpDataSource.HttpDataSourceException) current;
                    out.println("HTTP URI: " + http.dataSpec.uri);
                    out.println("DataSpec headers: " + http.dataSpec.httpRequestHeaders);
                    out.println("position=" + http.dataSpec.position + " length=" + http.dataSpec.length);
                }
                if (current instanceof HttpDataSource.InvalidResponseCodeException) {
                    HttpDataSource.InvalidResponseCodeException response = (HttpDataSource.InvalidResponseCodeException) current;
                    out.println("HTTP " + response.responseCode + " " + response.headerFields);
                }
            }
            if (cause != null) cause.printStackTrace(out);
            String report = buffer.toString();
            if (report.length() > 65536) report = report.substring(0, 65536) + "\n[truncated]";
            synchronized (recent) {
                if (recent.size() == LIMIT) recent.removeLast();
                recent.addFirst(report);
            }
        } catch (RuntimeException ignored) {
            // Diagnostics must never interrupt playback recovery.
        }
    }

    public static String snapshot() {
        synchronized (recent) {
            String summary = PlaybackMetrics.report();
            return (summary.isEmpty() || recent.isEmpty() ? summary : summary + "\n\n")
                    + String.join("\n----------------------------------------\n\n", recent);
        }
    }

    public static void clear() {
        synchronized (recent) {
            recent.clear();
            PlaybackMetrics.clear();
        }
    }
}
