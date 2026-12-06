package com.twilight.bots.bridge;

import com.sun.net.httpserver.HttpServer;
import com.twilight.bots.config.SupabaseBridgeConfig;
import com.twilight.bots.world.HostType;
import com.twilight.bots.world.WorldContext;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class SupabaseRelayTransportTest {

    @Test
    void postsEventsAndPollsAndAcknowledgesCommandsAgainstMockSupabase() throws Exception {
        CountDownLatch eventReceived = new CountDownLatch(1);
        CountDownLatch commandAcknowledged = new CountDownLatch(1);
        CountDownLatch commandDelivered = new CountDownLatch(1);

        List<String> postedEvents = new CopyOnWriteArrayList<>();
        List<BridgeCommand> receivedCommands = new CopyOnWriteArrayList<>();
        AtomicBoolean commandPending = new AtomicBoolean(true);

        HttpServer mockSupabase = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockSupabase.createContext("/rest/v1/mc_events", exchange -> {
            assertEquals("sb_publishable_test_key", exchange.getRequestHeaders().getFirst("apikey"));
            assertNull(exchange.getRequestHeaders().getFirst("Authorization"),
                    "sb_publishable_* keys must not be sent in Authorization: Bearer header");
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            postedEvents.add(body);
            exchange.sendResponseHeaders(201, -1);
            exchange.close();
            eventReceived.countDown();
        });
        mockSupabase.createContext("/rest/v1/mc_commands", exchange -> {
            if ("GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                String json = commandPending.get()
                        ? "[{\"id\":42,\"world_id\":\"world-sb\",\"bot_id\":\"tahucchi\",\"action\":\"say\",\"arg\":\"yo\"}]"
                        : "[]";
                byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            } else if ("PATCH".equalsIgnoreCase(exchange.getRequestMethod())) {
                commandPending.set(false);
                exchange.sendResponseHeaders(204, -1);
                exchange.close();
                commandAcknowledged.countDown();
            } else {
                exchange.sendResponseHeaders(405, -1);
                exchange.close();
            }
        });
        mockSupabase.start();

        int port = mockSupabase.getAddress().getPort();
        SupabaseBridgeConfig cfg = new SupabaseBridgeConfig(
                true,
                "http://127.0.0.1:" + port + "/rest/v1/",
                "sb_publishable_test_key",
                "mc_events",
                "mc_commands",
                500L
        );

        assertFalse(SupabaseRelayTransport.isLegacyJwtKey("sb_publishable_test_key"));
        assertTrue(SupabaseRelayTransport.isLegacyJwtKey("eyJhbGciOiJIUzI1NiJ9.eyJyb2xlIjoiYW5vbiJ9.sig"));

        SupabaseRelayTransport transport = new SupabaseRelayTransport(cfg);
        WorldContext world = new WorldContext("world-sb", "Twilight", HostType.SINGLEPLAYER, false, 1000L);

        try {
            transport.start(world, cmd -> {
                receivedCommands.add(cmd);
                commandDelivered.countDown();
            });
            transport.publishEvent(BridgeEvent.broadcast(BridgeEventType.CHAT, world, Map.of("message", "hi tahucchi")));

            assertTrue(eventReceived.await(3, TimeUnit.SECONDS), "Expected POST to /rest/v1/mc_events");
            assertTrue(commandDelivered.await(3, TimeUnit.SECONDS), "Expected polled command from /rest/v1/mc_commands");
            assertTrue(commandAcknowledged.await(3, TimeUnit.SECONDS), "Expected PATCH acknowledgement for command 42");

            assertEquals(1, postedEvents.size());
            assertTrue(postedEvents.get(0).contains("hi tahucchi"));
            assertEquals(1, receivedCommands.size());
            assertEquals("tahucchi", receivedCommands.get(0).botId());
            assertEquals("say", receivedCommands.get(0).action());
            assertEquals("yo", receivedCommands.get(0).arg());
        } finally {
            transport.stop();
            mockSupabase.stop(0);
        }
    }
}
