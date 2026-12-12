# Twilight Bots (`twilight-bots`)

A native **Minecraft Java Edition `26.3` (Fabric)** multi-bot AI companion mod that lets external AI bots (such as **Tahucchi**, **Waguri**, and **Madoka**) join, see, survive, build, craft, fight, and chat inside Minecraft without Mineflayer.

## Requirements

### Playing / Installing
- **Minecraft:** `26.3`
- **Fabric Loader:** `0.20.1+`
- **Fabric API:** `0.169.0+26.3`
- **Java:** `25+`

### Developing / Contributing
- **Java Development Kit:** JDK `25` *(Eclipse Temurin 25 recommended on macOS Apple Silicon)*
- **Gradle:** Wrapper included (`./gradlew` — Gradle `9.9.3`, Fabric Loom `1.19.7`)
- **Required PR Check:** Follow the [Contributing Guide](docs/CONTRIBUTING.md) and `.github/pull_request_template.md` (`what changes:` + checked `- [x]` `tests:`)

## Quick Build

```bash
./gradlew clean test build --no-daemon
```

Output JAR: `build/libs/twilight-bots-<version>.jar`

## Documentation & Links

| Document | Description |
| --- | --- |
| [Architecture & Project Flow](docs/ARCHITECTURE.md) | End-to-end flow diagram, Dual Bridge design, 0-token Java survival vs. LLM split, and server/client boundaries |
| [Getting Started & Controls](docs/GETTING_STARTED.md) | Installation, config setup, custom skins, Radial Wheel (`G`), Dashboard (`K`), HUD (`H`), and chat commands |
| [Bridge JSON Protocol](docs/BRIDGE_PROTOCOL.md) | HTTP & Supabase `mc_events` / `mc_commands` wire format and full action catalog |
| [Contributing Guide](docs/CONTRIBUTING.md) | Branch naming, strict `v0.x.y` versioning, PR checklist rules, and CI workflows |
| [AI Agent Guide](ai.md) | Package map, Minecraft `26.3` API gotchas, and codebase invariants for collaborators & AI agents |
| [Example Config](docs/twilight-bots.example.json) | Safe starter template for `config/twilight-bots.json` |
| [Supabase SQL Schema](docs/supabase-schema.sql) | Tables and minimal `anon` grants for cloud bots |
| [Security Policy](SECURITY.md) | Supported versions, private vulnerability reporting, and deployment security rules |
| [License](LICENSE.md) | MIT License |
