# Contributing to Twilight Bots

Thanks for helping build **Twilight Bots**! Please follow these rules so collaboration stays smooth and CI stays green.

---

## 1. Local Dev Setup
1. Install **Java `25`** *(on macOS Apple Silicon, use Eclipse Temurin 25 if Homebrew OpenJDK hits exit `137`)*.
2. Clone the repo and verify tests locally:
   ```bash
   ./gradlew clean test build --no-daemon
   ```
   On macOS with Temurin 25:
   ```bash
   JAVA_HOME="/Library/Java/JavaVirtualMachines/temurin-25.jdk/Contents/Home" ./gradlew clean test build --no-daemon
   ```

See [ai.md](../ai.md) for the full OOP package map and Minecraft `26.3` API notes before editing code.

---

## 2. Branching & Versioning Rules

### Branch Names *(Enforced by GitHub Rulesets)*
Never push directly to `main`. Branch off `main` using one of these prefixes:
- `feat/<short-name>` — new features
- `fix/<short-name>` — bug fixes & polish
- `docs/<short-name>` — documentation updates only
- `refactor/<short-name>` — structural refactors without behavior changes
- `test/<short-name>` — tests only
- `chore/<short-name>` — CI / tooling / maintenance
- `hotfix/<short-name>` — urgent fixes

### Strict `v0.x.y` Versioning (`gradle.properties`)
- **Do not bump to `v1.0.0`** without explicit owner approval (continue `0.9.x` → `0.10.0` → `0.11.0`, etc.).
- **New features:** bump the minor digit (`0.9.0` → `0.10.0`).
- **Bug fixes / patches:** bump the patch digit (`0.9.0` → `0.9.1`).
- **Docs-only / CI-only PRs:** leave `mod_version` unchanged.

---

## 3. Mandatory Pull Request Checklist & CI

Every Pull Request triggers [`.github/workflows/ci.yml`](../.github/workflows/ci.yml):
1. **`PR Template Check`** validates your PR description against [`.github/pull_request_template.md`](../.github/pull_request_template.md):
   - Keep both `what changes:` and `tests:` headings.
   - Describe your real changes under `what changes:`.
   - Mark **all** test boxes `- [x]` under `tests:` (leaving any `- [ ]` unchecked or 0 checked boxes fails CI).
2. **`Build & Test (Java 25)`** runs `./gradlew clean test build --no-daemon` on Temurin 25.

---

## 4. Code & Security Guidelines
- Keep Java code modular and cleanly OOP; never reference `com.twilight.bots.client.*` from server/common code.
- Never break either `LocalHttpTransport` (`127.0.0.1:3030`) or `SupabaseRelayTransport`.
- Never commit secrets, API keys, `.env`, `config/twilight-bots.json`, or personal absolute machine paths.
