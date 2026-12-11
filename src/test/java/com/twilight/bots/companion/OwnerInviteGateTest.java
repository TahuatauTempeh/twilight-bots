package com.twilight.bots.companion;

import com.twilight.bots.bridge.SupabaseRelayTransport;
import com.twilight.bots.config.BotProfile;
import com.twilight.bots.config.LocalBridgeConfig;
import com.twilight.bots.config.SupabaseBridgeConfig;
import com.twilight.bots.config.TwilightConfig;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class OwnerInviteGateTest {

    @Test
    void enforcesOwnerOnlyPermissionsOnInviteAndDismiss() {
        TwilightConfig config = new TwilightConfig(
                1,
                LocalBridgeConfig.createDefault(),
                SupabaseBridgeConfig.createDefault(),
                List.of(
                        new BotProfile("tahucchi", "Tahucchi", "Tahu", "", "", true, false, true),
                        new BotProfile("madoka", "Madoka", "FriendOne", "", "", true, false, true)
                )
        );
        CompanionManager manager = new CompanionManager(config);

        assertTrue(manager.isInviteOnly("tahucchi"));
        assertTrue(manager.canPlayerControlInvite("tahucchi", "Tahu", false, false));
        assertTrue(manager.canPlayerControlInvite("tahucchi", "tahu", true, false));
        assertFalse(manager.canPlayerControlInvite("tahucchi", "FriendOne", false, false));
        assertFalse(manager.canPlayerControlInvite("tahucchi", "RandomPlayer", true, false));
        assertTrue(manager.canPlayerControlInvite("tahucchi", "", true, true));

        // External bridge actions cannot spawn an invite-only bot without owner authorization
        ActionResult blockedJoin = manager.executeAction(null, "tahucchi", "join", "", false);
        assertFalse(blockedJoin.ok());
        assertEquals("invite_required", blockedJoin.message());

        ActionResult blockedFollow = manager.executeAction(null, "tahucchi", "follow", "FriendOne", false);
        assertFalse(blockedFollow.ok());
        assertEquals("invite_required", blockedFollow.message());
    }

    @Test
    void normalizesSupabaseBaseUrlEvenWithRestV1Suffix() {
        assertEquals(
                "https://example.supabase.co",
                SupabaseRelayTransport.normalizeSupabaseBaseUrl("https://example.supabase.co/rest/v1/")
        );
        assertEquals(
                "https://example.supabase.co",
                SupabaseRelayTransport.normalizeSupabaseBaseUrl("https://example.supabase.co/rest/v1")
        );
        assertEquals(
                "https://example.supabase.co",
                SupabaseRelayTransport.normalizeSupabaseBaseUrl("https://example.supabase.co/")
        );
    }

    @Test
    void enforcesOwnerOnlyOnSavedInviteOnlyRejoin() {
        BotProfile ownerLocked = new BotProfile("tahucchi", "Tahucchi", "TahuAtauTempeh", "", "", true, false, true);
        BotProfile publicBot = new BotProfile("waguri", "Waguri", "FriendOne", "", "", true, false, false);
        BotProfile ownerlessInvite = new BotProfile("madoka", "Madoka", "", "", "", true, false, true);

        // Owner-locked inviteOnly bot restores ONLY when owner joins (both LAN and Dedicated)
        assertTrue(CompanionManager.canRestoreSavedBotForPlayer(ownerLocked, "TahuAtauTempeh", false));
        assertTrue(CompanionManager.canRestoreSavedBotForPlayer(ownerLocked, "tahuatautempeh", true));
        assertFalse(CompanionManager.canRestoreSavedBotForPlayer(ownerLocked, "FriendOne", false));
        assertFalse(CompanionManager.canRestoreSavedBotForPlayer(ownerLocked, "FriendOne", true));
        assertFalse(CompanionManager.canRestoreSavedBotForPlayer(ownerLocked, null, false));

        // Non-inviteOnly bots can always restore
        assertTrue(CompanionManager.canRestoreSavedBotForPlayer(publicBot, "Anyone", true));
        assertTrue(CompanionManager.canRestoreSavedBotForPlayer(publicBot, null, false));

        // Ownerless inviteOnly restores only in non-dedicated (Singleplayer/LAN)
        assertTrue(CompanionManager.canRestoreSavedBotForPlayer(ownerlessInvite, "LocalPlayer", false));
        assertFalse(CompanionManager.canRestoreSavedBotForPlayer(ownerlessInvite, "RemotePlayer", true));
    }
}
