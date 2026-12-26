package com.fongmi.android.tv.player;

import org.junit.Test;

import static com.fongmi.android.tv.player.RecoveryWindow.Phase.*;
import static org.junit.Assert.assertEquals;

public class RecoveryWindowStateMachineTest {
    private enum Event { BEGIN, READY, CANCEL, RESET }

    // Rows: IDLE, RECOVERING, CANCELLED. Columns: Event order.
    private static final RecoveryWindow.Phase[][] TRANSITIONS = {
            {RECOVERING, IDLE, CANCELLED, IDLE},
            {RECOVERING, IDLE, CANCELLED, IDLE},
            {CANCELLED, CANCELLED, CANCELLED, IDLE}
    };

    @Test public void allFourEventSequencesRespectRecoveryAndCancelInvariants() {
        int sequences = 1;
        for (int i = 0; i < 4; i++) sequences *= Event.values().length;
        for (RecoveryWindow.Phase initial : RecoveryWindow.Phase.values()) {
            for (int code = 0; code < sequences; code++) {
                RecoveryWindow window = new RecoveryWindow();
                if (initial == CANCELLED) window.cancel();
                else if (initial == RECOVERING) window.begin();
                RecoveryWindow.Phase expected = initial;
                int remaining = code;
                for (int step = 0; step < 4; step++) {
                    Event event = Event.values()[remaining % Event.values().length];
                    remaining /= Event.values().length;
                    String context = initial + " sequence=" + code + " step=" + step + " " + event;
                    switch (event) {
                        case BEGIN: assertEquals(context, expected != CANCELLED, window.begin()); break;
                        case READY: window.ready(); break;
                        case CANCEL: window.cancel(); break;
                        case RESET: window.reset(); break;
                    }
                    expected = TRANSITIONS[expected.ordinal()][event.ordinal()];
                    assertEquals(context, expected, window.getPhase());
                    assertEquals(context, expected == RECOVERING, window.isRecovering());
                }
            }
        }
    }
}
