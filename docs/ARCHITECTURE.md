# Architecture & Project Flow

Twilight Bots separates **real-time Minecraft physics and survival** (running natively at 20 TPS in Java with zero LLM cost) from **conversation and personality** (handled asynchronously by external AI bots over Local HTTP or Supabase).

---

## End-to-End Flow

```mermaid
flowchart TD
    World["Minecraft World (Singleplayer, LAN, or Dedicated Server)"] --> Events["MinecraftEventBridge (chat, join/leave, death, nightfall, advancement, rare ore)"]
    World --> Chat["NaturalChatCommandParser + LookTargetResolver (0ms direct orders & crosshair raycast)"]

    Events --> Bridge["BridgeManager"]
    Bridge -->|"localhost (port 3030)"| HTTP["LocalHttpTransport (Waguri, Madoka, local bots)"]
    Bridge -->|"outbound HTTPS"| Supa["SupabaseRelayTransport (Tahucchi / cloud bots)"]

    HTTP -->|"GET /events, POST /command"| Router["CommandRouter"]
    Supa -->|"poll mc_commands"| Router
    Chat --> Manager["CompanionManager"]
    Router --> Manager

    Manager --> Entity["CompanionEntity (Minecraft PathfinderMob)"]
    Entity --> Goals["0-Token Survival Goals (Build, Gather, Craft, Smelt, Chest/Sort, Ranch, Fish, Combat)"]
    Entity --> Reflex["SurvivalReflexController (eat, MLG water bucket, potions, shield/totem, lava escape)"]
    Manager <--> Store["CompanionPlayerStateStore (per-world .dat inventory, gear & waypoints)"]
```

---

## Core Concepts

### 1. One `.jar` Everywhere (`MinecraftServer` Lifecycle)
- `TwilightBotsMod` registers Fabric server/common hooks so the exact same `.jar` works in **Singleplayer**, **Open-to-LAN**, and **Dedicated Servers**.
- `WorldContextManager` writes a persistent `world_id` inside `<world>/data/twilight-bots-world.json` and emits `world_started` / `host_mode_changed` / `world_stopping` events so external bots recognize world switches and Singleplayer-to-LAN transitions.

### 2. Zero-Token Java Survival vs. External LLM Brain
- **Java (`com.twilight.bots.companion.survival.*`):** Pathfinding, combat (melee, bow/crossbow arrows, active shield blocking, totem rescue), block breaking/placing, building (`shelter`, `bridge`, `wall`, `staircase`), live `RecipeManager` crafting, smelting, chest `store`/`take`/`sort`, farming, ranching, fishing, water-bucket MLG, and emergency potions all run locally in Java with **0 LLM tokens**.
- **External AI Bots:** Only called when players chat or notable events occur (`player_death`, `low_health`, `nightfall`, `advancement`, `rare_find`). Bots send short actions back via `[MC: action arg]` or `/command` while the mod executes the action reliably.

### 3. Dual Bridge Transports (`BridgeManager`)
- **Local HTTP (`127.0.0.1:3030`):** Low-latency REST server (`GET /health`, `/status`, `/events?bot_id=...`, `POST /command`) with per-bot event cursors for locally running bots.
- **Supabase Relay:** Outbound HTTPS polling (`mc_events` and `mc_commands`) requiring zero port-forwarding for 24/7 cloud-hosted bots. `SupabaseRelayTransport.stop()` flushes pending `bot_left` and `world_stopping` events gracefully on server stop so Discord presence clears cleanly.

### 4. World Persistence & Cross-Dimension Following
- `CompanionPlayerStateStore` saves each companion's inventory, armor, health, hunger, behavior flags, and saved locations (`<world>/twilight-bots/<bot_id>.dat`).
- Un-dismissed companions only auto-restore when permitted by `inviteOnly` / owner rules (`CompanionManager.canRestoreSavedBotForPlayer`).
- While in `FOLLOW`, `GUARD`, or `COME` mode, `CompanionManager.tickCrossDimensionFollow` transfers companions across dimensions (e.g. Overworld ↔ Nether) with full state intact and auto-equips golden armor in the Nether.

### 5. Client vs. Server Boundary
- Server/common packages (`com.twilight.bots.*` excluding `client`) never reference `com.twilight.bots.client.*` or `net.minecraft.client.*`, preventing classloading crashes on Dedicated Servers.
- Client UI lives exclusively in `com.twilight.bots.client.*` (`CompanionPartyHud`, `TwilightInviteScreen`, `TwilightRadialMenuScreen`, `CompanionEntityRenderer`, `CompanionSkinManager`).

---

## Further Reading

- [Bridge JSON Protocol Guide](BRIDGE_PROTOCOL.md)
- [AI Agent & Codebase Map](../ai.md)
- [Getting Started & Controls](GETTING_STARTED.md)
