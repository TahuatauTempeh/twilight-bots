package com.twilight.bots.bridge;

import com.twilight.bots.world.HostType;
import com.twilight.bots.world.WorldContext;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class BridgeManagerTest {

    private static WorldContext sampleWorld() {
        return new WorldContext("world-123", "Twilight SMP", HostType.LAN, false, 1000L);
    }

    @Test
    void fansOutEventsToEnabledTransportsAndQueuesCommandsSafely() {
        BridgeManager manager = new BridgeManager();
        RecordingTransport local = new RecordingTransport("local-http", true);
        RecordingTransport supabase = new RecordingTransport("supabase", true);
        RecordingTransport disabled = new RecordingTransport("disabled", false);

        manager.registerTransport(local);
        manager.registerTransport(supabase);
        manager.registerTransport(disabled);
        manager.start(sampleWorld());

        assertTrue(local.started);
        assertTrue(supabase.started);
        assertFalse(disabled.started);

        BridgeEvent event = BridgeEvent.broadcast(BridgeEventType.CHAT, sampleWorld(), Map.of("text", "yo"));
        manager.publishEvent(event);

        assertEquals(1, local.events.size());
        assertEquals(1, supabase.events.size());
        assertEquals(0, disabled.events.size());

        // Simulate inbound commands arriving from both transports simultaneously
        local.simulateIncoming(BridgeCommand.create("madoka", "follow", "Tahu", "local-http"));
        supabase.simulateIncoming(BridgeCommand.create("tahucchi", "say", "ok", "supabase"));

        List<BridgeCommand> handled = new ArrayList<>();
        int count = manager.processPendingCommands(handled::add);

        assertEquals(2, count);
        assertEquals("madoka", handled.get(0).botId());
        assertEquals("tahucchi", handled.get(1).botId());

        manager.stop();
        assertTrue(local.stopped);
        assertTrue(supabase.stopped);
    }

    @Test
    void drainsRecentEventsByBotFilter() {
        BridgeManager manager = new BridgeManager();
        manager.start(sampleWorld());

        manager.publishEvent(BridgeEvent.broadcast(BridgeEventType.NIGHTFALL, sampleWorld(), Map.of()));
        manager.publishEvent(BridgeEvent.forBot(BridgeEventType.BOT_STATUS, sampleWorld(), "tahucchi", Map.of("hp", 20)));
        manager.publishEvent(BridgeEvent.forBot(BridgeEventType.BOT_STATUS, sampleWorld(), "madoka", Map.of("hp", 18)));

        List<BridgeEvent> tahucchiEvents = manager.drainRecentEvents("tahucchi");
        assertEquals(2, tahucchiEvents.size());

        List<BridgeEvent> remainingMadokaEvents = manager.drainRecentEvents("madoka");
        assertEquals(1, remainingMadokaEvents.size());
        assertEquals("madoka", remainingMadokaEvents.get(0).targetBotId());
    }

    @Test
    void pollRecentEventsForBotDeliversBroadcastsToBothTwins() {
        BridgeManager manager = new BridgeManager();
        manager.start(sampleWorld());

        manager.publishEvent(BridgeEvent.broadcast(BridgeEventType.CHAT, sampleWorld(), Map.of("message", "hi twins")));
        manager.publishEvent(BridgeEvent.forBot(BridgeEventType.BOT_STATUS, sampleWorld(), "madoka", Map.of("hp", 20)));
        manager.publishEvent(BridgeEvent.forBot(BridgeEventType.BOT_STATUS, sampleWorld(), "kaoruko", Map.of("hp", 19)));

        List<BridgeEvent> madokaPolled = manager.pollRecentEventsForBot("madoka");
        List<BridgeEvent> kaorukoPolled = manager.pollRecentEventsForBot("kaoruko");
        assertEquals(2, madokaPolled.size());
        assertEquals(2, kaorukoPolled.size());
        assertEquals(0, manager.pollRecentEventsForBot("madoka").size());
    }

    private static final class RecordingTransport implements BridgeTransport {
        private final String name;
        private final boolean enabled;
        private final List<BridgeEvent> events = new ArrayList<>();
        private Consumer<BridgeCommand> sink;
        private boolean started;
        private boolean stopped;

        private RecordingTransport(String name, boolean enabled) {
            this.name = name;
            this.enabled = enabled;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public boolean isEnabled() {
            return enabled;
        }

        @Override
        public void start(WorldContext worldContext, Consumer<BridgeCommand> commandSink) {
            this.started = true;
            this.sink = commandSink;
        }

        @Override
        public void publishEvent(BridgeEvent event) {
            events.add(event);
        }

        @Override
        public void stop() {
            this.stopped = true;
        }

        void simulateIncoming(BridgeCommand command) {
            if (sink != null) {
                sink.accept(command);
            }
        }
    }
}
