package com.twilight.bots.bridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.twilight.bots.config.BotProfile;
import com.twilight.bots.config.LocalBridgeConfig;
import com.twilight.bots.config.SupabaseBridgeConfig;
import com.twilight.bots.config.TwilightConfig;
import com.twilight.bots.world.HostType;
import com.twilight.bots.world.WorldContext;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class LocalHttpTransportTest {

    private static WorldContext sampleWorld() {
        return new WorldContext("world-abc", "Twilight SMP", HostType.LAN, false, 1000L);
    }

    @Test
    void servesStatusEventsAndQueuesCommandsOverHttp() throws Exception {
        TwilightConfig config = new TwilightConfig(
                1,
                new LocalBridgeConfig(true, "127.0.0.1", 0, false),
                SupabaseBridgeConfig.createDefault(),
                List.of(
                        new BotProfile("tahucchi", "Tahucchi", "Tahu", "", "", true, true),
                        new BotProfile("madoka", "Madoka", "Friend", "", "", true, false)
                )
        );

        BridgeManager manager = new BridgeManager();
        LocalHttpTransport transport = new LocalHttpTransport(
                config,
                manager,
                () -> Map.of("player_count", 2, "is_dark_outside", false),
                0
        );
        manager.registerTransport(transport);
        manager.start(sampleWorld());

        try {
            int port = transport.getBoundPort();
            assertTrue(port > 0);
            HttpClient client = HttpClient.newHttpClient();

            // 1. Check /status
            HttpResponse<String> statusRes = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/status")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, statusRes.statusCode());
            JsonObject statusJson = BridgeJson.gson().fromJson(statusRes.body(), JsonObject.class);
            assertTrue(statusJson.get("ok").getAsBoolean());
            assertEquals("world-abc", statusJson.getAsJsonObject("world").get("world_id").getAsString());

            // 2. Publish events and drain via /events?bot_id=madoka
            manager.publishEvent(BridgeEvent.broadcast(BridgeEventType.CHAT, sampleWorld(), Map.of("message", "yo")));
            manager.publishEvent(BridgeEvent.forBot(BridgeEventType.BOT_STATUS, sampleWorld(), "tahucchi", Map.of("hp", 20)));

            HttpResponse<String> eventsRes = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/events?bot_id=madoka")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, eventsRes.statusCode());
            JsonObject eventsJson = BridgeJson.gson().fromJson(eventsRes.body(), JsonObject.class);
            JsonArray events = eventsJson.getAsJsonArray("events");
            assertEquals(1, events.size());
            assertEquals("chat", events.get(0).getAsJsonObject().get("event_type").getAsString());

            // 3. POST /command
            HttpResponse<String> cmdRes = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/command"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(
                                    "{\"bot_id\":\"madoka\",\"action\":\"say\",\"arg\":\"ready!\"}",
                                    StandardCharsets.UTF_8))
                            .build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(202, cmdRes.statusCode());

            List<BridgeCommand> handled = new ArrayList<>();
            assertEquals(1, manager.processPendingCommands(handled::add));
            assertEquals("madoka", handled.get(0).botId());
            assertEquals("say", handled.get(0).action());
            assertEquals("ready!", handled.get(0).arg());
        } finally {
            manager.stop();
        }
    }

    @Test
    void enforcesPerBotTokenWhenRequired() throws Exception {
        TwilightConfig config = new TwilightConfig(
                1,
                new LocalBridgeConfig(true, "127.0.0.1", 0, true),
                SupabaseBridgeConfig.createDefault(),
                List.of(new BotProfile("madoka", "Madoka", "Friend", "", "secret-123", true, false))
        );

        BridgeManager manager = new BridgeManager();
        LocalHttpTransport transport = new LocalHttpTransport(config, manager, Map::of, 0);
        manager.registerTransport(transport);
        manager.start(sampleWorld());

        try {
            int port = transport.getBoundPort();
            HttpClient client = HttpClient.newHttpClient();
            String body = "{\"bot_id\":\"madoka\",\"action\":\"ping\"}";

            HttpResponse<String> unauthorized = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/command"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(body))
                            .build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(401, unauthorized.statusCode());

            HttpResponse<String> authorized = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/command"))
                            .header("Content-Type", "application/json")
                            .header("X-Bot-Token", "secret-123")
                            .POST(HttpRequest.BodyPublishers.ofString(body))
                            .build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(202, authorized.statusCode());
        } finally {
            manager.stop();
        }
    }
}
