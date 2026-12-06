# Twilight Bots (`twilight-bots`)

A multi-bot AI companion bridge mod for **Minecraft Java Edition (Fabric)** that lets external AI bots (such as **Tahucchi**, **Waguri**, and **Madoka**) join, roam, survive, and chat inside modded Minecraft worlds without needing Mineflayer.

## Features

- **One `.jar` Everywhere:** Works in **Singleplayer**, **Open-to-LAN**, and **Dedicated / Self-Hosted Servers** using Fabric's unified `MinecraftServer` lifecycle.
- **Multi-Bot Friendly:** Configurable bot profiles (`bot_id`, display name, custom skin, auth token) with a shared, language-agnostic JSON bridge protocol.
- **Dual Bridge Transports:** Supports running either or both transports at the same time:
  - **Supabase Relay** — outbound HTTPS with no port-forwarding (ideal for lightweight cloud hosts like Wispbyte).
  - **Local HTTP Bridge** — direct `localhost` / LAN bridge (ideal for locally hosted LLM bots).
- **World-Switching Awareness:** Each world gets a persistent `world_id` so bots keep their global skills and memories across worlds while understanding when you switch worlds or open Singleplayer to LAN.
- **Drop-In Custom Skins:** Place any 64x64 PNG at `config/twilight-bots/skins/<bot_id>.png` — no resource pack needed.
- **0-Token Java Survival Instincts:** Pathfinding, auto-eating (vanilla + modded foods), armor/weapon equipping, lava/fire avoidance, self-defense/fleeing, sleeping at night, and block gathering run natively in Java so LLMs are only called for chat and high-level decisions.
- **Mod-Friendly:** Designed to run cleanly alongside optimization and lightweight gameplay mods (Sodium, Lithium, FerriteCore, Farmer's Delight, etc.).

## Requirements

- **Minecraft:** `26.3`
- **Fabric Loader:** `0.20.1+`
- **Fabric API:** `0.169.0+26.3`
- **Java:** `25+`

## Building from Source

```bash
./gradlew build
```

The compiled mod `.jar` is output to `build/libs/twilight-bots-<version>.jar`.

## Documentation & Setup Templates

- [Bridge JSON Protocol Guide](docs/BRIDGE_PROTOCOL.md) — connecting Tahucchi, Waguri, Madoka, or any external bot
- [Example Config](docs/twilight-bots.example.json) — template for `config/twilight-bots.json`
- [Supabase SQL Schema](docs/supabase-schema.sql) — `mc_events` and `mc_commands` tables for Wispbyte / cloud relay

## Roadmap

- [x] **Stage 0:** Architecture, version alignment (`MC 26.3` / `Fabric 0.20.1` / `Java 25`), and dual-bridge design
- [x] **Stage 1:** Config system, world-context manager, and Dual Bridge (Supabase + Local HTTP) for chat & world events
- [x] **Stage 2:** In-world AI companions (player model + drop-in custom skins, `roam`, `follow`, `stay`, `sit`, `look_at`, backpack inventory, `/twilight` command)
- [x] **Stage 3:** Autonomous 0-token Java survival instincts (auto-eat, equip gear, fight/guard/flee, hazard avoidance, sleep, gather/mine, death recovery) + documented JSON protocol

## Security Note

Never hardcode or commit API keys, Supabase credentials, or bot tokens. Local configuration files (`.env`, `config/twilight-bots.json`, `twilight-bots.local.json`) are excluded by `.gitignore`. See [SECURITY.md](SECURITY.md) for reporting and deployment guidance.

## License

MIT
