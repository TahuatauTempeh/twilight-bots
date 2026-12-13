# Twilight Bots — Bridge JSON Protocol Guide

`twilight-bots` lets any external AI bot (**Tahucchi**, **Waguri**, **Madoka**, or your own bot in Python, JS, Go, etc.) join and play inside Minecraft `26.3` (Fabric `0.20.1`) without Mineflayer.

You can enable **Local HTTP**, **Supabase Relay**, or **both at the same time** in `config/twilight-bots.json` (see [`twilight-bots.example.json`](twilight-bots.example.json)).

---

## 1. Custom Skins (Drop-In, Zero Resource Pack Needed)

Drop a standard 64x64 Minecraft PNG skin into:

```text
<minecraft-dir>/config/twilight-bots/skins/<bot_id>.png
```

Examples:
- `config/twilight-bots/skins/tahucchi.png`
- `config/twilight-bots/skins/waguri.png`
- `config/twilight-bots/skins/madoka.png`

If no file is present, the mod automatically falls back to the default player skin.

---

## 2. World-Switching Awareness (`world_id`)

Every event includes:
- `world_id`: Persistent UUID saved inside `<world>/data/twilight-bots-world.json`
- `world_name`: World display name
- `host_type`: `"singleplayer"`, `"lan"`, or `"dedicated"`

**Recommended bot memory pattern:**
- Keep **global skills, personality, and friendships** across all worlds.
- Scope **world-specific memory** (base coordinates, chests, current objective) by `world_id`.
- Watch for `world_started` and `host_mode_changed` events to know when the user switches worlds or opens Singleplayer to LAN.

---

## 3. Transport A: Local HTTP Bridge (Locally Hosted Bots — Waguri / Madoka)

Default address: `http://127.0.0.1:3030`

### Endpoints

| Method | Path | Description |
| ------ | ---- | ----------- |
| `GET` | `/health` | Health check (`{"ok": true, "mod": "twilight-bots"}`) |
| `GET` | `/status` | Live world context, configured bots, online players, time, and active companions |
| `GET` | `/events?bot_id=<id>` | Drains recent broadcast + bot-specific events (`bot_id` optional) |
| `POST` | `/command` | Queues a command to run safely on the Minecraft server thread (`202 Accepted`) |

### `POST /command` Payload

```json
{
  "bot_id": "madoka",
  "action": "follow",
  "arg": "Tahu"
}
```

- If `bot_id` is omitted, the mod routes to the first enabled bot profile (for drop-in compatibility with single-bot scripts).
- If `localBridge.requireToken` is `true` (or `bindHost` is non-localhost), include header:
  - `X-Bot-Token: <bot_token>` (or `Authorization: Bearer <bot_token>`)

### Quick Python Example (Local HTTP)

```python
import json
import urllib.request

BASE = "http://127.0.0.1:3030"

def send_command(bot_id: str, action: str, arg: str = ""):
    data = json.dumps({"bot_id": bot_id, "action": action, "arg": arg}).encode("utf-8")
    req = urllib.request.Request(
        f"{BASE}/command",
        data=data,
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=5) as resp:
        return json.loads(resp.read().decode("utf-8"))

def poll_events(bot_id: str):
    with urllib.request.urlopen(f"{BASE}/events?bot_id={bot_id}", timeout=5) as resp:
        return json.loads(resp.read().decode("utf-8"))["events"]
```

---

## 4. Transport B: Supabase Relay (Cloud / Wispbyte Bots — Tahucchi)

1. Run [`supabase-schema.sql`](supabase-schema.sql) once in your Supabase SQL Editor.
2. Configure `supabaseBridge` in `config/twilight-bots.json` — or set environment variables (recommended, never persisted to disk):
   - `TWILIGHT_SUPABASE_URL`
   - `TWILIGHT_SUPABASE_KEY`
   - `TWILIGHT_BOT_TOKEN_TAHUCCHI`

### How Your Cloud Bot (e.g., Wispbyte `bot.py`) Connects
- **Read Minecraft events:** `SELECT` new rows from `public.mc_events` ordered by `id asc` (keep `last_event_id` in memory).
- **Send commands to Minecraft:** `INSERT` a row into `public.mc_commands`:

```sql
insert into public.mc_commands (world_id, bot_id, action, arg)
values ('<active_world_id_or_null>', 'tahucchi', 'say', 'yo im here');
```

The mod polls `mc_commands` every `pollIntervalMs` (default `1500ms`), executes the command on the server thread, and marks the row `status = 'processed'`.

---

## 5. Outbound Events (Minecraft -> Bot)

| `event_type` | Scope | Key `payload` Fields |
| ------------ | ----- | -------------------- |
| `world_started` | Broadcast | `world_name`, `host_type`, `hardcore` |
| `world_stopping` | Broadcast | `world_name` |
| `host_mode_changed` | Broadcast | `previous_host_type`, `host_type` |
| `chat` | Broadcast | `sender`, `sender_uuid`, `message` |
| `player_join` | Broadcast | `player`, `player_uuid` |
| `player_leave` | Broadcast | `player`, `player_uuid` |
| `player_death` | Broadcast | `player`, `player_uuid`, `cause`, `x`, `y`, `z` |
| `nightfall` | Broadcast | `overworld_time`, `is_dark_outside` |
| `advancement` | Broadcast | `player`, `advancement_id`, `title` |
| `rare_find` | Broadcast | `player`, `block`, `x`, `y`, `z` |
| `low_health` | Per-bot | Companion status snapshot (rate-limited to once per 30s) |
| `bot_joined` | Per-bot | `bot_id`, `display_name`, `world_name`, `host_type` (emitted when owner invites bot) |
| `bot_left` | Per-bot | `bot_id`, `world_name` (emitted when owner dismisses bot) |
| `bot_status` | Per-bot | Command execution result, `pong`, or live status snapshot |

---

## 6. Supported Actions (Bot -> Minecraft)

| Action (Aliases) | `arg` Example | Behavior (0 LLM Tokens in Java) |
| ---------------- | ------------- | ------------------------------- |
| `say` (`chat`) | `"hello world"` | Sends formatted chat `<DisplayName> hello world` |
| `status` | `""` | Emits live `bot_status` snapshot |
| `ping` | `""` | Emits `{"pong": true}` |
| `join` (`spawn`, `connect`) | `""` | Spawns the bot's in-world companion near its owner |
| `leave` (`despawn`, `quit`) | `""` | Despawns the bot cleanly |
| `roam` (`free`, `wander`, `auto`) | `""` | Autonomous casual wandering + survival instincts |
| `follow` | `"Tahu"` *(optional)* | Follows specified player (or owner) |
| `come` (`here`) | `"Tahu"` *(optional)* | Walks to player once, then stays |
| `stay` (`stop`, `idle`) | `""` | Stops active movement/task and waits |
| `sit` | `""` | Crouches/sits in place |
| `stand` (`wake`) | `""` | Stands up or wakes from bed |
| `look_at` (`look`) | `"Tahu"` | Turns head to look at player |
| `jump` | `""` | Performs a short hop |
| `guard` | `"Tahu"` *(optional)* | Follows player and fights nearby hostile mobs |
| `attack` (`fight`) | `"zombie"` *(optional)* | Attacks nearest hostile mob (optionally filtered by name) |
| `eat` (`feed`) | `""` | Eats best food item from backpack (auto-runs when hungry too) |
| `armor` (`equip`) | `""` | Equips best armor, weapon, and shield from backpack |
| `unarmor` | `""` | Moves equipped armor/offhand back into backpack |
| `sleep` | `""` | Walks to nearest bed and sleeps (auto-runs at night while roaming) |
| `mine` (`gather`) | `"oak_log 8"` or `"cobblestone 8"` | Strict whole-token matching, whole-tree flood-fill, single-tree mode (`"mine a tree"`), spatial targeting (`by the water/beach`, `in front of me/you`), natural `stone` -> `cobblestone` matching, real tool-based drops (`Block.dropResources`), and auto-preparing a pickaxe/wood when needed! |
| `craft` | `"wooden_sword"` or `"bucket"` | Queries Minecraft's live `RecipeManager` (ALL 1,000+ vanilla & modded recipes!): 2x2 crafts in-hand, 3x3 uses or places a real `crafting_table` first (and chops 1 tree first if out of wood)! |
| `recipe` | `"piston"` or `"cake"` | Looks up the exact grid size, crafting-table requirement, and ingredients straight from Minecraft's live `RecipeManager` |
| `place` | `"crafting_table"` or `"logs 4"` | Places 1–16 matching blocks from backpack on solid ground nearby (handles plurals & `"blocks"`) |
| `pillar` | `"1"` | Jump-places a solid block (`dirt`, `cobblestone`, `*_planks`, `*_log`, or fallback block) under feet |
| `store` (`deposit`) | `"all"`, `"iron 64 @ore"`, or `"all @here"` | Walks to nearest or designated chest/barrel (`@<label>`, `@here`, `@x,y,z`, or anvil-named container) and deposits matching items |
| `take` (`grab`) | `"food"`, `"coal 8 @fuel"` | Walks to nearest or designated chest/barrel and retrieves matching items |
| `view_chest` (`chest`) | `""` or `"@ore"` | Inspects nearest or designated chest/barrel and reports its contents |
| `setchest` (`mark_chest`, `save_chest`) | `"ores"` or `"food"` | Marks the nearest chest/barrel to the owner/companion as a persistent named storage target |
| `smelt` (`cook`) | `"iron"` or `"beef"` | Uses nearest furnace (or crafts & places one from 8 cobblestone), loads fuel, smelts via live `RecipeType.SMELTING`, collects results, and reclaims temporary field furnaces |
| `dig` (`tunnel`, `clear`) | `"tunnel 6"`, `"down 5"`, or `"clear 5 5"` | Digs a 2-high tunnel, safe downward staircase (3-block lava/drop check), or NxM cleared area |
| `surface` | `""` or `"32"` | Step-digs safely upward out of caves until seeing open sky (12–48 steps) |
| `farm` (`harvest`) | `"all"` or `"wheat"` | Harvests nearby mature crops and replants them automatically |
| `build` (`shelter`, `bridge`, `wall`, `staircase`) | `"shelter"`, `"bridge 10"`, `"wall"`, `"staircase down 8"` | Builds a 5x5 hut (with doorway & torch), straight bridge, wall, or ascending/descending staircase using safe backpack blocks |
| `list_houses` (`housing`) | `""` | Lists available built-in vanilla & device `.nbt` house blueprints in chat |
| `build_nbt_preview` (`preview_house`) | `"taiga_cabin"` or `"custom:my_house"` | Analyzes a `.nbt` house blueprint's ingredients (`have` vs `missing`) and asks the player to confirm before gathering & building |
| `confirm_build` | `""` | Confirms the pending `.nbt` house preview and starts auto-gathering missing ingredients + building |
| `build_nbt` / `build_nbt_look` | `"vanilla:taiga_cabin"` | Checks `.nbt` house materials, automatically queues gather/smelt/craft steps for missing blocks, and builds block-by-block |
| `breed` | `"cows"` or `"all"` | Feeds nearby adult animals with matching feed in backpack to breed them |
| `shear` | `""` | Uses `shears` from backpack/mainhand to shear nearby woolly sheep |
| `fish` | `""` or `"5"` | Walks to nearby water bank with a `fishing_rod` and rolls real vanilla `FISHING` loot tables into backpack |
| `sort` (`sort_chests`) | `""` | Auto-sorts backpack items into marked/named chests (`ores`, `wood`, `food`, `stone`, `gear`, `misc`) while keeping tools/buckets/1 food stack |
| `emote` (`wave`, `nod`, `crouch`) | `"wave"`, `"nod"`, `"crouch"` | Plays friendly visual emotes (plus automatic crouch-spam greeting when players crouch-spam nearby) |
| `boat` / `dismount` | `""` | Hops into a nearby player boat seat (auto-triggered while following a boater) or dismounts cleanly |
| `goto_look` *(in-game `/twilight`)* | `""` | Resolves player crosshair block and commands bot (`or all`) to `goto` that spot |
| `remember` (`mark`) | `"base"` or `"mine"` | Saves current coordinates as a persistent named location (up to 16 per world) |
| `goto` | `"base"` or `"100 64 -20"` | Navigates back to a remembered place or explicit coordinates |
| `behavior` (`mode_flag`) | `"self_defense off"`, `"cowardice on"`, `"auto_progress on"` | Toggles 0-token reflexes (`self_defense`, `cowardice`, `auto_torch`, `auto_pickup`, `auto_sleep`, `auto_hunt`, `auto_progress`) |
| `progress` (`auto_progress`) | `"on"`, `"off"`, or `""` (toggle) | Toggles 0-token autonomous survival progression & companion mutual-help (combat backup, sharing food/tools/materials, Y-level/sky-safe hunting) |
| `chain` | `"mine oak_log 4; craft wooden_pickaxe"` | Queues up to 5 sequential actions executed natively in Java (0 extra LLM calls) |
| `hunt` | `""` | Hunts nearby passive animals for food (surfaces first if underground at Y < 52 with no sky view) |
| `recover` | `""` | Walks back to the companion's last death coordinates (jump-pillars out of pits if stuck) |
| `inventory` (`inv`) | `""` | Emits backpack item counts |
| `drop` | `"all"` or `"oak_log 4"` | Drops matching items onto the ground |

---

## 7. Owner-Only Invite UI & In-Game Commands (`/twilight`)

When a bot has `"inviteOnly": true` in `config/twilight-bots.json`, it will **not** auto-join or spawn from external bridge commands until its configured `owner` invites it:
- **Pause Menu (`Esc`):** Click **Twilight Bots** (top-right) to open the Companion Dashboard (status inspector, equipment/backpack summary, quick actions, `TP`, Invite/Dismiss).
- **Keybinds:**
  - Press **`K`** in-game to open the Companion Dashboard directly.
  - Press **`H`** in-game to toggle the corner Party Status HUD (skin portrait, HP/hunger bars, mode badge, held item).
- **Per-World Persistence:** Companion inventories, armor, health, hunger, waypoints, behaviors, and last world/dimension coordinates are stored in `<world>/twilight-bots/<bot_id>.dat` so companions keep their state across dismiss/re-invite and world restarts.
- **Chat Commands:**
  - `/twilight invite <bot_id>` (alias: `/twilight spawn <bot_id>`) — owner-only
  - `/twilight dismiss <bot_id>` (alias: `/twilight despawn <bot_id>`) — owner-only
  - `/twilight tp <bot_id>` — owner-only teleport to companion's live (or last saved) position across dimensions
  - `/twilight list`
  - `/twilight world`
  - `/twilight action <bot_id> <action> [arg]`
