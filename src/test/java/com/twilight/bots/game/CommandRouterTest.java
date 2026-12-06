package com.twilight.bots.game;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CommandRouterTest {

    @Test
    void sanitizesNewlinesAndCapsChatLength() {
        assertEquals("hello world", CommandRouter.sanitizeChatText("  hello\nworld\r "));
        String oversized = "a".repeat(300);
        assertEquals(CommandRouter.MAX_CHAT_LENGTH, CommandRouter.sanitizeChatText(oversized).length());
    }
}
