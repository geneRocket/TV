package com.fongmi.android.tv.player.engine;

import com.fongmi.android.tv.utils.ThreadPools;

/** A failed native detach must not prevent closing the stream or destroying the player. */
final class EngineCleanup {
    private EngineCleanup() {}

    static void release(Runnable... steps) {
        for (Runnable step : steps) {
            try {
                step.run();
            } catch (RuntimeException | LinkageError error) {
                ThreadPools.log(error, "Player resource release failed.");
            }
        }
    }
}
