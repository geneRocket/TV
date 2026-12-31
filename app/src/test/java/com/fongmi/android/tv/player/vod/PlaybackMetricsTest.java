package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.player.PlaybackDiagnostics;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;

public class PlaybackMetricsTest {
    private long now;
    private final PlaybackMetrics metrics = new PlaybackMetrics(() -> now);

    @Before @After public void clear() { PlaybackDiagnostics.clear(); }

    private void tick(long position, long frames) {
        metrics.sample(new VodPlaybackCheckpoint(null, position, 100000, 1, true, frames));
    }

    @Test public void separatesResolveParsePrepareAndRequiresRealProgress() {
        metrics.begin(true);
        now = 120;
        metrics.parsing();
        now = 180;
        metrics.resolved();
        now = 500;
        metrics.phase(VodPlaybackPhase.READY);
        tick(12000, 5);
        tick(13000, 5);
        assertTrue(PlaybackMetrics.report().contains("换源成功 —"));
        now = 750;
        metrics.phase(VodPlaybackPhase.READY);
        tick(14000, 7);
        tick(15000, 8);
        metrics.phase(VodPlaybackPhase.ERROR);
        String report = PlaybackDiagnostics.snapshot();
        for (String text : new String[]{"接口 120 ms (1)", "解析 60 ms (1)", "准备 320 ms (1)",
                "请求到就绪 500 ms (1)", "换源成功 1/1 (100.0%)"}) assertTrue(report, report.contains(text));
    }

    @Test public void cancelledOrReplacedRequestsDoNotInflateFailureCounts() {
        metrics.begin(true);
        metrics.phase(VodPlaybackPhase.SUSPENDED);
        metrics.begin(true);
        metrics.begin(false);
        metrics.phase(VodPlaybackPhase.ERROR);
        metrics.phase(VodPlaybackPhase.ERROR);
        metrics.begin(true);
        metrics.resolved();
        metrics.phase(VodPlaybackPhase.READY);
        tick(0, -1);
        metrics.resetSample();
        tick(40000, -1);
        metrics.phase(VodPlaybackPhase.ERROR);
        metrics.begin(false);
        metrics.resolved();
        metrics.phase(VodPlaybackPhase.READY);
        tick(500, -1);
        tick(1500, -1);
        String report = PlaybackMetrics.report();
        assertTrue(report, report.contains("点播起播成功 1/3 (33.3%)"));
        assertTrue(report, report.contains("换源成功 0/1"));
    }

    @Test public void clearDiscardsInFlightMeasurementsAndIndependentTimers() {
        metrics.begin(false);
        PlaybackMetrics.httpResponse(42_000_000);
        PlaybackMetrics.firstFrame(240_000_000);
        assertTrue(PlaybackDiagnostics.snapshot().contains("首帧 240 ms"));
        assertTrue(PlaybackDiagnostics.snapshot().contains("响应头 42 ms"));
        PlaybackDiagnostics.clear();
        metrics.phase(VodPlaybackPhase.ERROR);
        assertEquals("", PlaybackDiagnostics.snapshot());
    }
}
