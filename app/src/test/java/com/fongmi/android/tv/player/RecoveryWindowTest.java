package com.fongmi.android.tv.player;

import org.junit.Test;

import static org.junit.Assert.*;

public class RecoveryWindowTest {
    @Test public void readyImmediatelyEndsRecovery() {
        RecoveryWindow window = new RecoveryWindow();
        assertTrue(window.begin());
        assertTrue(window.isRecovering());

        window.ready();

        assertEquals(RecoveryWindow.Phase.IDLE, window.getPhase());
        assertFalse(window.isActive());
        assertFalse(window.isRecovering());
    }

    @Test public void cancelBlocksBeginUntilReset() {
        RecoveryWindow window = new RecoveryWindow();
        assertTrue(window.begin());
        window.cancel();
        assertEquals(RecoveryWindow.Phase.CANCELLED, window.getPhase());
        assertFalse(window.isActive());
        assertFalse(window.begin());

        window.reset();
        assertEquals(RecoveryWindow.Phase.IDLE, window.getPhase());
        assertTrue(window.begin());
        assertTrue(window.isRecovering());
    }

    @Test public void readyIsNoOpWhenIdleOrCancelled() {
        RecoveryWindow window = new RecoveryWindow();
        window.ready();
        assertEquals(RecoveryWindow.Phase.IDLE, window.getPhase());

        window.cancel();
        window.ready();
        assertEquals(RecoveryWindow.Phase.CANCELLED, window.getPhase());
    }
}
