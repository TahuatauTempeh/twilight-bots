package com.twilight.bots.bridge;

import com.twilight.bots.world.WorldContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Coordinates all registered {@link BridgeTransport} instances, isolates transport errors,
 * buffers recent outbound events for polling endpoints, and queues inbound commands
 * so they are always executed safely on the Minecraft server thread.
 */
public final class BridgeManager {
    public static final int DEFAULT_MAX_BUFFERED_EVENTS = 100;
    public static final int DEFAULT_MAX_COMMANDS_PER_TICK = 16;

    private static final Logger LOGGER = LoggerFactory.getLogger(BridgeManager.class);

    private final List<BridgeTransport> transports = new CopyOnWriteArrayList<>();
    private final ConcurrentLinkedQueue<BridgeCommand> pendingCommands = new ConcurrentLinkedQueue<>();
    private final Deque<BridgeEvent> recentEvents = new ArrayDeque<>();
    private final Deque<SequencedEvent> eventHistory = new ArrayDeque<>();
    private final Map<String, Long> subscriberCursors = new HashMap<>();
    private long nextEventSeq = 1L;
    private final int maxBufferedEvents;

    private record SequencedEvent(long seq, BridgeEvent event) {
    }

    private volatile WorldContext activeWorld;
    private volatile boolean running;

    public BridgeManager() {
        this(DEFAULT_MAX_BUFFERED_EVENTS);
    }

    public BridgeManager(int maxBufferedEvents) {
        this.maxBufferedEvents = Math.max(10, maxBufferedEvents);
    }

    public void registerTransport(BridgeTransport transport) {
        Objects.requireNonNull(transport, "transport must not be null");
        transports.add(transport);
    }

    public List<BridgeTransport> getTransports() {
        return Collections.unmodifiableList(transports);
    }

    public WorldContext getActiveWorld() {
        return activeWorld;
    }

    public boolean isRunning() {
        return running;
    }

    public void start(WorldContext worldContext) {
        Objects.requireNonNull(worldContext, "worldContext must not be null");
        this.activeWorld = worldContext;
        this.running = true;

        int startedCount = 0;
        for (BridgeTransport transport : transports) {
            if (!transport.isEnabled()) {
                LOGGER.info("Skipping disabled bridge transport '{}'", transport.getName());
                continue;
            }
            try {
                transport.start(worldContext, this::enqueueCommand);
                startedCount++;
                LOGGER.info("Started bridge transport '{}'", transport.getName());
            } catch (Exception e) {
                LOGGER.error("Failed to start bridge transport '{}'", transport.getName(), e);
            }
        }
        LOGGER.info("BridgeManager active for world '{}' ({}, host={}) with {} transport(s).",
                worldContext.worldName(), worldContext.worldId(), worldContext.hostType().getWireName(), startedCount);
    }

    public void updateWorldContext(WorldContext updatedWorld) {
        this.activeWorld = Objects.requireNonNull(updatedWorld, "updatedWorld must not be null");
    }

    public void publishEvent(BridgeEvent event) {
        Objects.requireNonNull(event, "event must not be null");
        synchronized (recentEvents) {
            while (recentEvents.size() >= maxBufferedEvents) {
                recentEvents.removeFirst();
            }
            recentEvents.addLast(event);
            while (eventHistory.size() >= maxBufferedEvents) {
                eventHistory.removeFirst();
            }
            eventHistory.addLast(new SequencedEvent(nextEventSeq++, event));
        }

        if (!running) {
            return;
        }

        for (BridgeTransport transport : transports) {
            if (!transport.isEnabled()) {
                continue;
            }
            try {
                transport.publishEvent(event);
            } catch (Exception e) {
                LOGGER.error("Transport '{}' failed while publishing event {}",
                        transport.getName(), event.type().getWireName(), e);
            }
        }
    }

    /**
     * Thread-safe entry point for transports to enqueue commands received off-thread.
     */
    public void enqueueCommand(BridgeCommand command) {
        if (command == null || !running) {
            return;
        }
        pendingCommands.offer(command);
    }

    /**
     * Drains up to {@code maxCommands} queued commands on the Minecraft server thread.
     */
    public int processPendingCommands(CommandHandler handler, int maxCommands) {
        Objects.requireNonNull(handler, "handler must not be null");
        int limit = Math.max(1, maxCommands);
        int processed = 0;
        while (processed < limit) {
            BridgeCommand command = pendingCommands.poll();
            if (command == null) {
                break;
            }
            try {
                handler.handle(command);
            } catch (Exception e) {
                LOGGER.error("Error executing bridge command {} for bot '{}'",
                        command.action(), command.botId(), e);
            }
            processed++;
        }
        return processed;
    }

    public int processPendingCommands(CommandHandler handler) {
        return processPendingCommands(handler, DEFAULT_MAX_COMMANDS_PER_TICK);
    }

    /**
     * Cursor-based non-destructive poll so multiple bots (e.g., madoka & kaoruko)
     * each receive all broadcast events (like player chat) without draining from each other.
     */
    public List<BridgeEvent> pollRecentEventsForBot(String botIdFilter) {
        String key = (botIdFilter == null || botIdFilter.isBlank())
                ? "__all__"
                : botIdFilter.trim().toLowerCase();
        String normalizedFilter = "__all__".equals(key) ? null : key;

        List<BridgeEvent> matched = new ArrayList<>();
        synchronized (recentEvents) {
            long lastSeen = subscriberCursors.getOrDefault(key, 0L);
            long maxSeq = lastSeen;
            for (SequencedEvent entry : eventHistory) {
                if (entry.seq() <= lastSeen) {
                    continue;
                }
                maxSeq = Math.max(maxSeq, entry.seq());
                BridgeEvent ev = entry.event();
                if (normalizedFilter == null || ev.isBroadcast() || normalizedFilter.equals(ev.targetBotId())) {
                    matched.add(ev);
                }
            }
            subscriberCursors.put(key, maxSeq);
        }
        return matched;
    }

    /**
     * Drains buffered outbound events (used by polling transports like GET /events).
     */
    public List<BridgeEvent> drainRecentEvents(String botIdFilter) {
        String normalizedFilter = (botIdFilter == null || botIdFilter.isBlank())
                ? null
                : botIdFilter.trim().toLowerCase();

        List<BridgeEvent> matched = new ArrayList<>();
        synchronized (recentEvents) {
            if (normalizedFilter == null) {
                matched.addAll(recentEvents);
                recentEvents.clear();
            } else {
                Deque<BridgeEvent> remaining = new ArrayDeque<>();
                for (BridgeEvent event : recentEvents) {
                    if (event.isBroadcast() || normalizedFilter.equals(event.targetBotId())) {
                        matched.add(event);
                    } else {
                        remaining.addLast(event);
                    }
                }
                recentEvents.clear();
                recentEvents.addAll(remaining);
            }
        }
        return matched;
    }

    public void stop() {
        this.running = false;
        pendingCommands.clear();
        synchronized (recentEvents) {
            recentEvents.clear();
            eventHistory.clear();
            subscriberCursors.clear();
            nextEventSeq = 1L;
        }
        for (BridgeTransport transport : transports) {
            if (!transport.isEnabled()) {
                continue;
            }
            try {
                transport.stop();
                LOGGER.info("Stopped bridge transport '{}'", transport.getName());
            } catch (Exception e) {
                LOGGER.error("Error stopping bridge transport '{}'", transport.getName(), e);
            }
        }
        this.activeWorld = null;
    }
}
