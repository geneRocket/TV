package com.fongmi.android.tv.player;

import org.junit.Test;

import static org.junit.Assert.*;

public class FlagStatusTest {
    @Test
    public void sharedHostCooldownAndLineCooldownAreIndependent() {
        SourceHealthRegistry health = new SourceHealthRegistry();
        String url = "https://media.example/one";
        health.recordFlagSuccess("site", "a", 300, url);
        for (int i = 0; i < 3; i++) health.recordFlagFailure("site", "b", url);
        assertTrue(health.flagCooldownMs("site", "a") > 0);
        assertTrue(health.flagCooldownMs("site", "a") <= 600000);
        assertTrue(health.isFlagCircuitOpen("site", "a"));
        assertEquals(0, health.flagCooldownMs("other", "a"));
        health.recordFlagSuccess("site", "a", 500, url);
        assertEquals(0, health.flagCooldownMs("site", "a"));
        assertTrue(health.flagCooldownMs("site", "b") > 0);
        health.clear();
        assertFalse(health.isFlagCircuitOpen("site", "b"));
    }
}
