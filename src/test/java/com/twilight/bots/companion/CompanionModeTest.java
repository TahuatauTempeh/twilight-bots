package com.twilight.bots.companion;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CompanionModeTest {

    @Test
    void parsesStandardAndMadokaAliasModes() {
        assertEquals(CompanionMode.ROAM, CompanionMode.fromWireName("roam"));
        assertEquals(CompanionMode.ROAM, CompanionMode.fromWireName("free"));
        assertEquals(CompanionMode.ROAM, CompanionMode.fromWireName("wander"));
        assertEquals(CompanionMode.COME, CompanionMode.fromWireName("here"));
        assertEquals(CompanionMode.STAY, CompanionMode.fromWireName("stop"));
        assertEquals(CompanionMode.STAY, CompanionMode.fromWireName("stand"));
        assertEquals(CompanionMode.SIT, CompanionMode.fromWireName("sit"));
        assertEquals(CompanionMode.IDLE, CompanionMode.fromWireName("unknown-value"));
    }

    @Test
    void parsesDropCommandArguments() {
        CompanionManager.DropRequest all = CompanionManager.parseDropArg("");
        assertEquals("all", all.itemQuery());
        assertEquals(Integer.MAX_VALUE, all.count());

        CompanionManager.DropRequest specific = CompanionManager.parseDropArg("oak_log 8");
        assertEquals("oak_log", specific.itemQuery());
        assertEquals(8, specific.count());

        CompanionManager.DropRequest badCount = CompanionManager.parseDropArg("cobblestone nope");
        assertEquals("cobblestone", badCount.itemQuery());
        assertEquals(Integer.MAX_VALUE, badCount.count());
    }
}
