# Security Policy

## Supported Versions

| Version | Minecraft | Fabric Loader | Supported |
| ------- | --------- | ------------- | --------- |
| `0.9.x` | `26.3`    | `0.20.1+`     | Yes (Current) |
| `0.8.x` | `26.3`    | `0.20.1+`     | Security fixes only (upgrade to `0.9.x` recommended) |
| `< 0.8.0` | `26.3`  | `0.20.1+`     | No |

---

## Reporting a Vulnerability

Please **do not** report security vulnerabilities (such as bridge authentication bypasses, owner-check bypasses, command injection, or token leaks) in public GitHub Issues or Pull Requests.

Instead, report them privately via GitHub's **Security** tab → **Advisories** → **Report a vulnerability** on this repository.

Please include:
- A clear description of the vulnerability and potential impact
- Steps to reproduce (note whether Singleplayer, Open-to-LAN, or Dedicated Server was used)
- Relevant log excerpts with all secrets, keys, and tokens redacted

---

## Security Guidelines for Users, Server Owners & Contributors

- **Never commit secrets or machine paths:** Keep `.env`, `config/twilight-bots.json`, `twilight-bots.local.json`, tokens, and personal file paths out of Git. Use environment overrides (`TWILIGHT_SUPABASE_URL`, `TWILIGHT_SUPABASE_KEY`, `TWILIGHT_BOT_TOKEN_<BOT_ID>`) for real deployments.
- **Keep the Local HTTP Bridge bound locally:** Leave `localBridge.bindHost` on `127.0.0.1` (`localhost`). If bound to another host, set `localBridge.requireToken: true` and use strong per-bot tokens.
- **Use least-privilege Supabase credentials:** Never embed a Supabase `service_role` key in mod configs. Use a publishable/anon key paired with minimal RLS / table grants (`docs/supabase-schema.sql`), and preserve `SupabaseRelayTransport.isLegacyJwtKey()` so `sb_publishable_*` keys are only sent via the `apikey` header.
- **Separate bot tokens:** Assign a unique token per bot profile (`tahucchi`, `waguri`, `madoka`) so one compromised credential cannot control other bots.
- **Preserve server-side owner gates:** Keep `inviteOnly` / `owner` checks enforced in `CompanionManager` and `TwilightCommands` across manual invite, dismiss, teleport, squad (`all`), and auto-rejoin restoration (`canRestoreSavedBotForPlayer`).
- **Keep client code isolated:** Never import `com.twilight.bots.client.*` or `net.minecraft.client.*` in server/common classes so Dedicated Servers stay stable and safe.
