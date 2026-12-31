package com.fongmi.android.tv.player.engine;

import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

public class EngineCleanupTest {
    @Test public void listenerAndSurfaceFailuresStillCloseBridgeAndDestroyPlayer() {
        List<String> steps = new ArrayList<>();
        EngineCleanup.release(
                () -> { throw new IllegalStateException("listener already removed"); },
                () -> steps.add("observer"),
                () -> { throw new UnsatisfiedLinkError("detach"); },
                () -> steps.add("bridge"),
                () -> steps.add("destroy"));
        assertEquals(List.of("observer", "bridge", "destroy"), steps);
    }
}
