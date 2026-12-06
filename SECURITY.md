# Security Policy

## Supported Versions

| Version | Minecraft | Fabric Loader | Supported |
| ------- | --------- | ------------- | --------- |
| `0.1.x` | `26.3`    | `0.20.1+`     | Yes       |

## Reporting a Vulnerability

Please **do not** report security vulnerabilities (such as bridge authentication bypasses, command injection, or token leaks) in public GitHub Issues.

Instead, report them privately via GitHub's **Security** tab -> **Advisories** -> **Report a vulnerability** on this repository.

Please include:
- A clear description of the issue and potential impact
- Steps to reproduce (including whether Singleplayer, LAN, or Dedicated Server was used)
- Relevant log excerpts with all secrets/tokens redacted

## Security Guidelines for Users & Server Owners

- **Never commit secrets:** Keep `.env`, `config/twilight-bots.json`, and any file containing Supabase keys or bot tokens out of Git (they are ignored by `.gitignore`).
- **Keep the Local HTTP Bridge local:** By default, the local HTTP bridge should stay bound to `127.0.0.1` (`localhost`). Do not expose it directly to the public internet.
- **Use least-privilege credentials:** Never embed a Supabase `service_role` key in mod configs shared with players. Use dedicated per-bot tokens and scoped database access (Row Level Security / restricted endpoints).
- **Separate bot tokens:** Assign a unique token per bot profile (`tahucchi`, `waguri`, `madoka`) so one compromised bot cannot impersonate another.
