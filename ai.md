# AI Agent & Collaborator Guide — Twilight Bots (`twilight-bots`)

Read this entire file before making changes to this repository. Keep all code cleanly structured in **OOP**, follow the branch/versioning/security rules below, and verify with `./gradlew clean test build` before opening a Pull Request.

---

## 1. Project Purpose & Design Philosophy

**Twilight Bots** (`twilight-bots`) is a native **Minecraft Java Edition `26.3` Fabric** multi-bot AI companion mod that lets external AI bots (such as **Tahucchi**, **Waguri**, and **Madoka**) join, see, survive, build, craft, fight, and chat inside modded Minecraft worlds without needing Mineflayer.

Core architectural principles:
- **One `.jar` everywhere:** Runs identically in **Singleplayer**, **Open-to-LAN**, and **Dedicated Servers** via Fabric's unified `MinecraftServer` lifecycle.
- **Multi-bot first:** Never hardcode a single bot's name or behavior into core mechanics. All bots are configured via `BotProfile` entries in `config/twilight-bots.json` (each with `bot_id`, `displayName`, `owner`, `inviteOnly`, optional `authToken`, and drop-in 64×64 skin at `config/twilight-bots/skins/<bot_id>.png`).
- **Dual Bridge Transports:**
  - **Local HTTP Bridge (`127.0.0.1:3030`)** — direct low-latency REST bridge (`GET /health`, `/status`, `/events`, `POST /command`) for locally hosted bots (e.g., Waguri, Madoka).
  - **Supabase Relay** — outbound HTTPS polling (`mc_events` / `mc_commands`) with zero port-forwarding for 24/7 cloud-hosted bots (e.g., Tahucchi on Wispbyte).
  - **Never break either transport** when making changes.
- **0-Token Java Survival vs. LLM Brain Separation:**
  - Pathfinding, combat, block mining/placing, live recipe crafting, furnace smelting, chest deposit/take, digging, farming, bed sleeping, hazard reflexes, and natural-chat quick commands run **100% natively in Java (0 LLM tokens)**.
  - External LLM brains should only be called for conversation, personality, and high-level decisions—never on every game tick.
- **Mod-Friendly:** Designed to run smoothly alongside optimization & gameplay mods (Sodium, Lithium, FerriteCore, ImmediatelyFast, Jade, JEI, Farmer's Delight, etc.). Use vanilla registries, `DataComponents`, and Minecraft's live `RecipeManager` so modded foods, tools, blocks, and recipes work automatically.

---

## 2. Verified Toolchain & Build Commands

| Component | Version |
| --- | --- |
| Minecraft | `26.3` *(natively unobfuscated — official Mojang mappings)* |
| Fabric Loader | `0.20.1` |
| Fabric API | `0.169.0+26.3` |
| Fabric Loom | `1.19.7` |
| Gradle | `9.9.3` (wrapper included) |
| Java | `25` |

### Build & Test
```bash
./gradlew clean test build
```
- Compiled `.jar` output: `build/libs/twilight-bots-<mod_version>.jar`
- **macOS Apple Silicon note:** If Homebrew OpenJDK 25 crashes with exit code `137` (`SIGKILL`), point `JAVA_HOME` to **Eclipse Temurin 25** (e.g., `/Library/Java/JavaVirtualMachines/temurin-25.jdk/Contents/Home`).
- **MC `26.3` Gradle note:** Minecraft `26.3` is natively unobfuscated—do **not** add a `mappings` block or `modImplementation`; use standard `implementation` as configured in `build.gradle`.

---

## 3. Repository Architecture (Strict OOP Package Map)

Keep responsibilities separated into small, single-purpose OOP classes:

- **`com.twilight.bots`**
  - `TwilightBotsMod` — server/common entrypoint wiring config, world context, bridge, companions, events, commands, and tick hooks.
- **`com.twilight.bots.config`**
  - `TwilightConfig`, `BotProfile`, `LocalBridgeConfig`, `SupabaseBridgeConfig`, `ConfigManager` (JSON config loading/defaults, env overrides, redacted logging).
- **`com.twilight.bots.world`**
  - `WorldContext`, `HostType` (`singleplayer` / `lan` / `dedicated`), `WorldContextManager` (persists stable `world_id` in `<world>/data/twilight-bots-world.json`).
- **`com.twilight.bots.bridge`**
  - `BridgeTransport`, `BridgeManager` (includes per-bot cursor-based polling `pollRecentEventsForBot`), `BridgeEvent`, `BridgeEventType`, `BridgeCommand`, `CommandHandler`, `BridgeJson`, `LocalHttpTransport`, `SupabaseRelayTransport`.
- **`com.twilight.bots.companion`**
  - `CompanionEntity` (`extends PathfinderMob`) — persistent humanoid companion, 27-slot right-click Backpack GUI, door/gate/trapdoor traversal, real `hurtServer` shield blocking & Totem of Undying protection, friendly crouch-spam greeting + `wave`/`nod` emotes, named spatial memory (`savedPlaces`), action feedback (`lastActionResult`, `recentReflexes`), synced HUD/dashboard state + full live `DATA_INVENTORY_COUNTS`, `PendingBuildConfirmation`, and bounded 14-step `chain` queue.
  - `CompanionPlayerStateStore` — per-world compressed `.dat` persistence (`<world>/twilight-bots/<bot_id>.dat`) preserving inventory, gear, health, hunger, waypoints, behavior flags, and last coordinates/dimension across dismiss/re-invite and server restarts.
  - `CompanionRegistry`, `CompanionInventory`, `CompanionMode` (includes `BUILD`, `RANCH`, `FISH`, `sanitizeForRestore`), `CompanionBehaviorConfig` (includes `auto_progress`), `CompanionActionGoal` (includes automatic boat-passenger boarding & dismounting), `CompanionManager` (includes cross-dimension portal following via `transferCompanionToLevel`, `teleportPlayerToCompanion`), `ActionResult`.
- **`com.twilight.bots.companion.survival`**
  - `SurvivalReflexController` — hunger/regen, banned-food-safe auto-eat, water-bucket MLG on >4b falls, emergency healing/fire-res potion drinking, water-bucket/water fire extinguish, falling-block dodge, lava avoidance, underground auto-torch, periodic Nether gold-armor check, rate-limited `low_health` alerts.
  - `EquipmentSelector` — armor/Nether gold armor (`ensureGoldArmorInNether`), offhand shield & low-HP `totem_of_undying` switching, melee (`sword`, `axe`, `trident`, `mace`) + ranged (`bow`, `crossbow` + arrows) + native `getDestroySpeed(state)` tool scoring.
  - `BlockInteractionHelper` — Mineflayer-inspired visible-face LOS raycasting, real vanilla break-time math, yaw look alignment, directional block facing, anti-self-overlap collision checks, and `breakAndCollectBlock` immediate drop collection.
  - `PathObstacleBreaker` — safely clears blocking natural terrain/foliage along navigation paths while protecting player builds, farms, containers, stations, and fluid pockets.
  - `CompanionProgressPlanner` — 0-token autonomous survival progression & companion mutual help (combat backup, sharing spare food/tools/materials, per-slot armor checks, Y-level/sky/grounded-aware hunting with surfacing).
  - `MovementAssist` — jump-pillaring (`dirt`/`cobblestone`/`*_planks`/`*_log`/fallback blocks) & soft obstacle clearing.
  - `LiveRecipeResolver` — reads directly from `server.getRecipeManager().getRecipes()` for all vanilla & modded 2×2/3×3 recipes, recursive intermediate crafting with cycle protection, and exact missing-ingredient summaries.
  - `BasicCrafter` — crafting table placement, plural/multi-block placement, auto-torch, sapling replanting.
  - `WorldScanner` — 0-lag environmental vision with 8s per-bot caching (`nearby_blocks`, `players`, `hostiles`, `animals`, `biome`, `weather`, `standing_on`, `light_level`, `craftable_now`).
  - Goal classes: `CompanionSurvivalGoal` (active Shield blocking, melee + real arrow shooting, creeper kiting, Enderman + neutral Piglin/ZombifiedPiglin safety, vanilla bed sleep), `CompanionGatherGoal` (whole-tree flood-fill, spatial hints, `deepslate_*_ore`, auto tool-tier prep), `CompanionBuildGoal` (`SHELTER`, `BRIDGE`, `WALL`, `STAIRCASE_DOWN`/`UP`, and full `.nbt` `NBT_STRUCTURE` placement with property/door support), `NbtBlueprint`, `NbtBlueprintLibrary` (device `config/twilight-bots/blueprints/*.nbt` + built-in vanilla village houses), `BuildMaterialPlanner` (`Have`/`Missing` material analyzer + auto-gather/smelt/craft prep planner), `CompanionRanchGoal` (`BREED`, `SHEAR`), `CompanionFishGoal` (real `BuiltInLootTables.FISHING` loot rolling), `CompanionCraftGoal` (2×2 hand vs placed 3×3 table + temp station reclaim), `CompanionSmeltGoal` (live `RecipeType.SMELTING` + furnace fuel/lit check + reclaim), `CompanionChestGoal` (`store`/`take`/`view_chest`/`sort`, designated `@label`/`@here`/`@x,y,z` & anvil-named chests via loaded-chunk block-entity lookup, lid animation), `CompanionDigGoal` (`tunnel`/`clear`/`down`/`surface`), `CompanionFarmGoal` (harvest & replant), `AutonomousRoutineGoal` (grounded starvation-only emergency hunt), `GatherHint`.
- **`com.twilight.bots.client`** *(CLIENT-ONLY!)*
  - `TwilightBotsClientMod`, `CompanionPartyHud` (corner Party Status HUD toggled with `H`), `TwilightInviteScreen` (Pause menu `"Twilight Bots"` button + `K` Companion Dashboard with live status/equipment/bag inspector, quick controls, `TP`, `Housing Studio` button, and owner-gated Invite/Dismiss), `TwilightRadialMenuScreen` (clean 3-page × 6-slice `G` Quick Radial Wheel with scroll/button paging & `Housing` slice), `TwilightHousingScreen` (detailed `.nbt` Housing Studio GUI browsing device `.nbt` & vanilla houses with live item-icon ingredient breakdown & Confirm/Crosshair build), `CompanionEntityRenderer` (with emote crouching), `CompanionRenderState`, `CompanionSkinManager` (shared singleton resolving `bot_id` and `displayName` skins).
  - **CRITICAL:** Never reference any `com.twilight.bots.client.*` or `net.minecraft.client.*` class from common/server packages, or Dedicated Servers will crash on startup.
- **`com.twilight.bots.game`**
  - `MinecraftEventBridge` (chat, join/leave, death, nightfall, `ADVANCEMENT`, `RARE_FIND`), `LookTargetResolver` (crosshair block & entity raycasting), `ServerStatusSnapshot`, `CommandRouter`, `NaturalChatCommandParser` (0ms in-game normal chat parser including crosshair targeting, squad group words & split multi-bot sentences, `build`, `breed`, `shear`, `fish`, `sort`, `boat`, `emote`, `setchest`, `progress`, and `tp_player`), `TwilightCommands` (`/twilight invite|dismiss|tp|list|world|action [<bot>|all]`).
- **`docs/` & Root Documentation**
  - `README.md` — concise project overview, play/dev requirements, quick build command, and links to all documentation.
  - `docs/ARCHITECTURE.md` — end-to-end Mermaid project flow diagram, Dual Bridge design, 0-token Java survival vs. external LLM split, persistence, and server/client isolation.
  - `docs/GETTING_STARTED.md` — installation, `twilight-bots.json` & custom skin setup, `G`/`K`/`H` UI controls, and chat/slash commands.
  - `docs/CONTRIBUTING.md` — local Java 25 build setup, branch naming, strict `v0.x.y` versioning, PR checklist, and CI rules.
  - `docs/BRIDGE_PROTOCOL.md` — full HTTP & Supabase JSON protocol and action catalog.
  - `docs/twilight-bots.example.json` — safe template config (never put real keys here).
  - `docs/supabase-schema.sql` — PostgreSQL schema & minimal `anon` grants for `mc_events`, `mc_commands`, `mc_worlds`.
  - `SECURITY.md` — supported versions (`0.9.x`, `0.8.x`), private vulnerability reporting, and deployment/security rules.
  - `LICENSE.md` — standard MIT License.
  - `.github/pull_request_template.md` & `.github/workflows/ci.yml` — mandatory `what changes:` / `- [x]` `tests:` PR template and Java 25 Gradle CI workflow.

---

## 4. Minecraft `26.3` API Gotchas (Read Before Coding!)

Minecraft `26.3` renamed or moved several vanilla & Fabric APIs compared to `1.21.x`:
- Use **`net.minecraft.resources.Identifier`** (not `ResourceLocation`).
- Entity persistence uses **`ValueOutput` / `ValueInput`** (not `CompoundTag`).
- Arm swing requires **`SwingAnimation.DEFAULT`**: `entity.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT)`.
- Beds use **`AbstractBedBlock.PART`**, **`AbstractBedBlock.OCCUPIED`**, **`AbstractBedBlock.getConnectedDirection(state)`**, and `Items.BED.asList().getFirst()`.
- Arrows live in **`net.minecraft.world.entity.projectile.arrow.Arrow`** / **`AbstractArrow`** (use `ProjectileUtil.getMobArrow(...)`).
- `PathType` uses **`PathType.LAVA`**, **`PathType.FIRE`**, **`PathType.FIRE_IN_NEIGHBOR`** (not `DANGER_FIRE`/`DAMAGE_FIRE`).
- Overworld helpers: `overworld.isDarkOutside()`, `overworld.isThundering()`, `overworld.getRespawnData().pos()`.
- Live recipes: `server.getRecipeManager().getRecipes()` with `NormalCraftingRecipe.assemble(CraftingInput.EMPTY)` and `recipe.placementInfo().ingredients()`.
- Client UI/input: `minecraft.gui.screen()` / `setScreen(...)`, `Screens.getWidgets(screen)`, `KeyMappingHelper.registerKeyMapping(...)`, `InputConstants.Type.KEYBOARD`, `GuiGraphicsExtractor`, `EntityRenderers.register(...)`.
- `.nbt` structure palettes in `26.3` use lowercase **`id`** / **`properties`** instead of legacy **`Name`** / **`Properties`** (`NbtBlueprint.parseFromTag` supports both).
- When unsure of a `26.3` method signature, inspect the merged Loom jar with `javap` instead of guessing.

---

## 5. Git, Branching & Versioning Rules

### Branch Naming (Enforced by GitHub Rulesets)
- **Never push directly to `main`** (protected branch; always open a Pull Request).
- Branch names **must** match one of:
  - `feat/<short-name>` — new features or capabilities
  - `fix/<short-name>` — bug fixes and polish patches
  - `docs/<short-name>` — documentation-only updates
  - `refactor/<short-name>` — code structure improvements without behavior changes
  - `chore/<short-name>` — build/tooling/maintenance updates
  - `test/<short-name>` — test additions/fixes
  - `hotfix/<short-name>` — urgent production fixes

### Commit Style & Push Discipline
- Use clear Conventional Commits (`feat: ...`, `fix: ...`, `docs: ...`, `refactor: ...`, `test: ...`, `chore: ...`).
- Make incremental local commits during multi-step work, and **push once `./gradlew clean test build` passes cleanly** with all JUnit tests green.

### Pull Request Template & CI Checks (Mandatory)
- Every PR must follow `.github/pull_request_template.md`:
  - `what changes:` — list real changes (cannot be empty).
  - `tests:` — check **all** `- [x]` verification boxes (unchecked `- [ ]` boxes fail CI!).
- `.github/workflows/ci.yml` automatically runs **`PR Template Check`** and **`Build & Test (Java 25)`** (`./gradlew clean test build --no-daemon`) on every Pull Request.

### Strict `v0.x.y` Versioning Rule (`gradle.properties`)
- **NEVER bump to `v1.0.0`** unless the repository owner explicitly approves a 1.0 release (after `0.9.x`, continue to `0.10.0`, `0.11.0`, etc.).
- **Bug fixes / patches:** bump the patch digit (`v0.x.(y+1)`, e.g. `0.7.0` → `0.7.1`).
- **New features:** bump the minor digit (`v0.(x+1).0`, e.g. `0.7.x` → `0.8.0`).
- **Docs-only PRs:** leave `mod_version` unchanged.

---

## 6. Hard Security & Gameplay Invariants

1. **Zero secrets in Git:** Never hardcode, log, print, or commit API keys, Supabase URLs/keys, Discord tokens, bot auth tokens, or personal absolute file paths. Keep `.env`, `config/twilight-bots.json`, and `twilight-bots.local.json` excluded via `.gitignore`.
2. **Supabase publishable keys (`sb_publishable_*`):** Modern Supabase publishable keys must be sent in the `apikey` header **only** (never `Authorization: Bearer`); legacy JWT keys (`eyJ...`) send both. Preserve `SupabaseRelayTransport.isLegacyJwtKey()`.
3. **Graceful shutdown flush:** Preserve `SupabaseRelayTransport.stop()` flushing pending `bot_left` and `world_stopping` events before terminating its executor so external Discord bots don't get stuck showing *"Playing Minecraft"*.
4. **Owner-only invite lock:** Never bypass server-side `inviteOnly` / `owner` checks in `CompanionManager` or `TwilightCommands`.
5. **Zero player friendly-fire:** Companions must **never** attack or retaliate against `Player` or other `CompanionEntity` instances (`CompanionEntity.setLastHurtByMob` + `CompanionSurvivalGoal`).
6. **Chill default roaming:** Newly invited companions default to `ROAM`—do not add unprompted tree chopping, terrain destruction, or unsolicited crafting when the player hasn't asked.
7. **Tool safety while working:** Never let backpack-change listeners yank away a companion's active pickaxe/axe/shovel/shears/fishing rod/building blocks for a sword during `MINE`, `DIG`, `FARM`, `BUILD`, `RANCH`, or `FISH` modes.

---

## 7. Checklist: Adding a New Companion Action or Capability

When adding a new in-game action, touch each layer cleanly:
1. **`CompanionMode`** *(if it needs a sustained multi-tick AI goal)* — add the enum value and exclude it from `CompanionActionGoal.canUse()`.
2. **Goal / Helper in `com.twilight.bots.companion.survival`** — write a focused OOP `Goal` (using `BlockInteractionHelper`, `EquipmentSelector`, `MovementAssist`, and `companion.recordActionResult(...)` + `companion.sayInChat(...)` on failure).
3. **`CompanionEntity`** — register the goal in `registerGoals()`, add task state + cleanup inside `setMode(...)`, and update `isBusyWithTask()` if applicable.
4. **`CompanionManager.executeAction(...)`** — wire the wire action name (and any helpful aliases) returning a structured `ActionResult`.
5. **`NaturalChatCommandParser`** — add natural-language chat trigger(s) if players should be able to ask for it in normal chat (make sure it doesn't hijack unrelated phrases like `go to sleep` or `craft a chest`!).
6. **`docs/BRIDGE_PROTOCOL.md` & User Docs** — document the new action name, arguments, and behavior in `docs/BRIDGE_PROTOCOL.md`, and update `docs/GETTING_STARTED.md` / `docs/ARCHITECTURE.md` (and `ai.md`) when adding major user-facing features or architectural flows. Keep `README.md` concise as a landing page.
7. **Unit Tests (`src/test/java/...`)** — add JUnit 5 tests covering parsing, edge cases, and pure logic, then run `./gradlew clean test build`.
