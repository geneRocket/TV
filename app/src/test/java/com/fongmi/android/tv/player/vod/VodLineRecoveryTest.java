package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.Flag;
import org.junit.Test;
import java.util.Arrays;
import java.util.List;
import static org.junit.Assert.*;

public class VodLineRecoveryTest {
    private Flag line(String key, String name) {
        Flag flag = new Flag();
        flag.setFlag(key);
        Episode item = new Episode();
        item.setName(name);
        flag.getEpisodes().add(item);
        return flag;
    }

    @Test public void checksNeverReserveAndFailedOrCoolingLinesDoNotShortenBuffering() {
        Flag a = line("a", "12");
        Flag b = line("b", "第12集");
        Flag c = line("c", "12");
        List<Flag> lines = Arrays.asList(a, b, c, line("wrong", "13"));
        VodLineRecovery recovery = new VodLineRecovery();
        assertSame(b, recovery.peek(lines, a, "12", f -> f == c));
        assertSame(b, recovery.peek(lines, a, "12", f -> f == c));
        assertSame(b, recovery.next(lines, a, "12", f -> f == c));
        assertNull(recovery.peek(lines, b, "第12集", f -> f == c));
        assertSame(c, recovery.next(lines, b, "第12集", f -> f == c));
        assertNull(recovery.peek(lines, c, "12", f -> false));
    }

    @Test public void resumesFromLastLineWithoutCycling() {
        Flag fast = line("a", "12");
        Flag slow = line("b", "第12集");
        Flag saved = line("c", "12");
        List<Flag> lines = Arrays.asList(fast, slow, saved);
        VodLineRecovery recovery = new VodLineRecovery();
        assertTrue(fast == recovery.next(lines, saved, "12", f -> false));
        assertTrue(slow == recovery.next(lines, fast, "12", f -> false));
        assertTrue(null == recovery.next(lines, slow, "12", f -> false));
        recovery.reset();
        assertTrue(fast == recovery.next(lines, slow, "12", f -> false));
    }

    @Test public void skipsWrongEpisodeAndDefersCoolingLine() {
        Flag current = line("a", "12");
        Flag cooling = line("b", "12");
        Flag healthy = line("c", "12");
        List<Flag> lines = Arrays.asList(line("x", "13"), cooling, current, healthy, line("a", "12"));
        VodLineRecovery recovery = new VodLineRecovery();
        assertTrue(healthy == recovery.next(lines, current, "12", f -> f == cooling));
        assertTrue(cooling == recovery.next(lines, healthy, "12", f -> f == cooling));
        assertTrue(null == recovery.next(lines, cooling, "12", f -> false));
    }
}
