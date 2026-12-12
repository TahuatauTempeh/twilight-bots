# Getting Started & In-Game Controls

## 1. Installation
1. Install **Minecraft `26.3`**, **Fabric Loader `0.20.1+`**, and **Fabric API `0.169.0+26.3`**.
2. Drop `twilight-bots-<version>.jar` into your `.minecraft/mods/` (or server `mods/`) folder.
3. Launch Minecraft once to generate `config/twilight-bots.json`.

---

## 2. Configuration (`config/twilight-bots.json`)
Copy or customize [twilight-bots.example.json](twilight-bots.example.json):
- **Bot profiles (`bots`):** Set `botId`, `displayName`, `owner` (your exact Minecraft Java username), `inviteOnly`, `autoJoin`, and `enabled`.
- **Custom Skins:** Drop any standard 64×64 PNG skin at:
  ```text
  config/twilight-bots/skins/<bot_id>.png
  ```
- **Local HTTP Bridge:** Enabled by default on `127.0.0.1:3030` for locally hosted bots (`Waguri`, `Madoka`, custom scripts).
- **Supabase Relay (optional):** Run [supabase-schema.sql](supabase-schema.sql) in Supabase and provide your URL/key via environment variables (`TWILIGHT_SUPABASE_URL`, `TWILIGHT_SUPABASE_KEY`, `TWILIGHT_BOT_TOKEN_<BOT_ID>`) or `config/twilight-bots.json`. Never commit real keys.

---

## 3. In-Game Controls & Menus

| Input | Feature |
| --- | --- |
| **`G`** | **Quick Radial Wheel** — 8-slice menu (`Follow`, `Guard`, `Come Here`, `Shelter`, `Stay`, `Sort Chests`, `Auto-Prog`, `Dashboard`) for one bot or `ALL` |
| **`K`** *(or Esc → Twilight Bots)* | **Companion Dashboard** — live HP, hunger, gear, backpack summary, `TP`, quick commands, and owner-locked Invite / Dismiss |
| **`H`** | **Party Status HUD** — toggles the corner status overlay |
| **Right-click companion** | Opens her **27-slot Backpack GUI** directly |
| **Crouch-spam nearby** | Idle companions notice crouch-spamming and crouch-greet back |

---

## 4. Natural Chat & Slash Commands
In Singleplayer or when addressing a bot by name (`tahucchi ...`, `waguri ...`, `everyone ...`), you can give orders directly in normal Minecraft chat without `/` prefixes:

- **Movement & Combat:** `"follow me"`, `"guard me"`, `"stay"`, `"roam"`, `"sit"`, `"kill mobs"`, `"shoot skeleton"`, `"hop in the boat"`, `"dismount"`
- **Crosshair Targeting:** Aim at any block, tree, chest, spot, or mob and say `"mine that"`, `"break that"`, `"attack that"`, `"open that chest"`, `"go there"`, or `"build shelter here"`
- **Gathering, Crafting & Building:** `"mine a tree"`, `"mine cobblestone"`, `"craft wooden pickaxe"`, `"smelt iron"`, `"build a shelter"`, `"build a bridge 10"`, `"build a staircase down"`
- **Base Chores & Chests:** `"mark this chest as ores"`, `"store iron in the ore chest"`, `"sort chests"`, `"breed cows"`, `"shear sheep"`, `"go fish"`, `"harvest wheat"`
- **Squad Split Commands:** `"everyone follow me"` or `"Tahucchi mine iron, Waguri chop oak"`
- **Admin Commands:** `/twilight invite <bot>`, `/twilight dismiss <bot>`, `/twilight tp <bot>`, `/twilight action <bot|all> <action> [arg]`, `/twilight list`, `/twilight world`
