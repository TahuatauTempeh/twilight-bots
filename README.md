# Twilight Bots (`twilight-bots`)

A multi-bot AI companion bridge mod for **Minecraft Java Edition (Fabric)** that lets external AI bots (such as **Tahucchi**, **Waguri**, and **Madoka**) join, roam, survive, and chat inside modded Minecraft worlds without needing Mineflayer.

## Features (Planned & In Progress)

- **One `.jar` Everywhere:** Works in **Singleplayer**, **Open-to-LAN**, and **Dedicated / Self-Hosted Servers** using Fabric's unified `MinecraftServer` lifecycle.
- **Multi-Bot Friendly:** Configurable bot profiles (`bot_id`, display name, custom skin, auth token) with a shared, language-agnostic JSON bridge protocol.
- **Dual Bridge Transports:** Supports running either or both transports at the same time:
  - **Supabase Relay** — outbound HTTPS with no port-forwarding (ideal for lightweight cloud hosts like Wispbyte).
  - **Local HTTP Bridge** — direct `localhost` / LAN bridge (ideal for locally hosted LLM bots).
- **World-Switching Awareness:** Each world gets a persistent `world_id` so bots keep their global skills and memories across worlds while understanding when you switch worlds.
- **Token-Conscious Survival:** Pathfinding, physics, eating, combat reflexes, and hazard avoidance run natively in Java so LLMs are only called for chat and high-level decisions.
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

## Roadmap

- [x] **Stage 0:** Architecture, version alignment (`MC 26.3` / `Fabric 0.20.1` / `Java 25`), and dual-bridge design
- [ ] **Stage 1:** Config system, world-context manager, and Dual Bridge (Supabase + Local HTTP) for chat & world events
- [ ] **Stage 2:** In-world AI companions (custom skins, `roam`, `follow`, `stay`, `sit`, `look_at`, inventory)
- [ ] **Stage 3:** Autonomous Java survival instincts (eat, fight/flee, sleep, gather) + documented JSON protocol for connecting any external bot

## Security Note

Never hardcode or commit API keys, Supabase credentials, or bot tokens. Local configuration files (`.env`, `config/twilight-bots.json`, `twilight-bots.local.json`) are excluded by `.gitignore`.

## License

MIT
