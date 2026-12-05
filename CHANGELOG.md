# Changelog

This fork's history. Upstream (`Konstanius/MineCICD`) history up to and including
2.x is not repeated here.

Versioning note: **3.0 was never released as a separate artifact.** It is recorded
below as its own section because it is a large, self-contained body of work (the
Paper 26.1.2 / Java 25 / Folia-family port), and keeping it separate from 3.1 keeps
the history honest. The first build shipped from this fork is **3.1**, which
contains everything in both sections.

---

## 3.3 — 2026-11-26

### Added
- `/minecicd diff <local / remote> <file> [page]` shows the line-by-line diff of one
  file, colored, 15 lines per page, with the page count at the top and clickable
  Prev / Next buttons at the bottom. Secrets show as their `{{placeholders}}`,
  highlighted in light purple. Lines over 200 characters are cut short. Diff text is
  escaped, so a `<tag>` in a config file is shown as-is, not as formatting.
- The file argument tab-completes from the last `/minecicd diff local` or
  `/minecicd diff remote` listing.

### Fixed
- `server.properties` no longer shows as changed after every restart: the date line
  the server rewrites on startup is left out when comparing and committing.

---

## 3.2.1 — 2026-11-26

Bug-fix release.

### Added
- `webhooks.secret`: when set, the webhook listener verifies GitHub's
  `X-Hub-Signature-256` and rejects unsigned or wrongly signed requests with 401.
  Empty (the default) keeps the old unauthenticated behaviour and logs a warning.
- Config schema `20202` → `20203`. On first start, migration writes
  `webhooks.secret: ""` (with its comment) into an existing `config.yml`; other
  values are left alone.

### Fixed
- Scripts: `! ` system-shell lines dropped the first character of the command
  (`! echo hi` ran `cho hi`).
- Scripts: a script with no runnable lines (empty, or comments only) hung forever
  while holding the busy lock, blocking every later command and webhook.
- Webhooks: `allow-commands: false` was ignored; `CICD run` lines always ran.
- Push, add, remove, revert and the initial setup commit reported success when the
  remote rejected the push (e.g. it had commits the server had not pulled). They
  now fail with the rejection status.
- `/minecicd rollback` crashed (`NullPointerException`) when the target was two
  or more commits back.
- Commands only checked the busy lock instead of taking it, so a webhook arriving
  mid-command could run a second git operation on the repo at the same time.
  Commands now hold the lock until they finish.
- Startup no longer looks up the public IP from checkip.amazonaws.com. If that
  site was unreachable the plugin failed to enable (and `/minecicd status` gave no
  reply). The listener address is now logged as `http://<server-ip>:<port>/<path>`.
- Secret filtering silently did nothing for files whose path contains a space
  (`.gitattributes` splits on whitespace), so the real secret was committed and
  pushed. Such paths now match, and filter names are space-free.
- Webhooks: `CICD` actions in every commit of a push now run (oldest first). Only
  the newest commit's message was read, so actions in earlier commits, or behind
  a merge commit, were skipped.
- Webhooks: `CICD reload <plugin>` now uses the plugin's real name. It cut the name
  at the first `-`, `_`, `.` or space, so `Multiverse-Core` reloaded `Multiverse`.
- Webhooks: `CICD reload`, `run` and `script` need a space before their argument.
  `CICD reload` with no name cancelled every action in the push, and
  `CICD running tests` ran the console command `ing tests`.
- Webhooks: payloads up to 25 MB (GitHub's limit) are accepted; big pushes over
  the old 512 KB cap were rejected and never pulled.
- Scripts: `! ` programs no longer run on the server tick thread. A slow one froze
  the server, and past 60 s Paper's watchdog could kill it.
- `/minecicd reset` and `rollback` now commit the restored files and push them.
  A bare hard reset was undone by the next pull.
- `/minecicd add` and `remove` with auto-commit now commit only the target path
  and `.gitignore`, not every other pending edit on the server.
- Author names and file paths are escaped in chat messages; a crafted author name
  or path could put a clickable command in staff chat.
- Secret filtering replaces longer secrets first, so a secret that contains
  another one (user `mc`, password `mc2024!`) is no longer partly committed.
- Config migrations now run on a normal startup. They only ran on the 1.x upgrade
  path, so `auto-commit` was never written into older `config.yml` files.
- Pulls fetch from the remote once instead of two or three times.
- First-time clone (e.g. after `resolve repo-reset`) never found the remote branch,
  so it committed the server's files as an unrelated setup commit and tried to push
  it. It now resets to the remote branch, and aborts with a clear error if that fails.
- First-time clone and checkouts wrote `{{placeholders}}` to disk instead of the real
  secrets, because the secret filters were missing or ignored during the reset.

### Removed
- Dead and duplicated code: four copies of the PlugMan load/unload block (now one
  helper), the unused `getLatestRemoteRevision`, a no-op `Git.open` in `onEnable`,
  and the superseded `dart-replace-src`. `getChangesBetween` no longer closes its
  `DiffFormatter` before using it.

---

## 3.2 — 2026-11-04

### Added
- **`secrets.template.yml`**: a tracked list of every secret identifier per file, with
  no values. After a pull, secrets it lists that are missing locally are added to
  `secrets.yml` as blank entries and logged, so a fresh server shows exactly what to
  fill in instead of silently running with `{{PLACEHOLDER}}` values. Blank secrets are
  skipped (with a warning) rather than filtered.

### Fixed
- **Secret filtering failed on macOS and ARM Linux** (`cannot execute binary file`): the
  bundled replace binaries are x86-64 only. The plugin now does the replacement in-process
  through JGit's built-in filter hook, so it works on any OS/CPU. This also stops filtered
  files gaining a trailing newline on every add/checkout, and non-UTF-8 files no longer
  break the filter. The native binaries are still configured for plain `git` use.
- **Secrets containing a `/` crashed `/minecicd add` on Linux** with `sed: -e
  expression #1, char 11: unknown option to 's'`. The Linux filter path built a
  raw `sed -e 's/secret/{{id}}/g'` command with the secret spliced in unescaped,
  so any secret containing `/` (or other `sed`/shell metacharacters) broke the
  generated command. Linux now always uses the same bundled literal-replacement
  binary Windows already used, so no secret value can break the filter syntax.
- **A secret containing a literal newline silently shipped to the repository
  unscrubbed.** Because `sed` matches line-by-line, a multi-line secret value
  could never match its own placeholder pattern, so the filter ran, reported
  success, and quietly left the raw secret in the staged/committed content.
  The literal-replacement binary does not split on lines, so this can no longer
  happen.
- The copied replace binary's executable bit is now explicitly (re)asserted on
  Linux/macOS after being copied out of the plugin jar; a prior copy without it
  would fail every filter invocation with a permission error.
- `secrets.yml` values and identifiers may now contain a single quote — that
  restriction was a leftover requirement of the old `sed`-based filter and is
  no longer needed.

---

## 3.1 — 2026-09-06

First released build of this fork. Includes all of 3.0.

### Added
- **`auto-commit` config option** (default `true`; existing behaviour unchanged).
  When set to `false`, `/minecicd add` and `/minecicd remove` only *stage* their
  change — they edit `.gitignore` and update the Git index, then stop. Nothing is
  committed or pushed until you run `/minecicd push` yourself. This lets you import
  an existing server as a single clean commit instead of hundreds, and inspect
  exactly what will be pushed (including verifying secret scrubbing) beforehand.
- New messages for the staged path: `add-staged-success`, `remove-staged-success`,
  `bossbar-added-staged`, `bossbar-removed-staged`. Missing keys in an existing
  `messages.yml` fall back to the bundled default (logged at `WARNING`), as usual.
- Readme: a "Reviewing changes before pushing" workflow, and an explicit warning
  that `/minecicd reload` rewrites the secret filter config but does **not**
  re-stage already-indexed files — you must `git add --renormalize .` (or re-run
  `/minecicd add <path>`) after changing `secrets.yml` or a stale, unscrubbed blob
  is what gets pushed.

### Changed
- With `auto-commit: false`, the "added / removed" count in the command result and
  boss bar is read from the index (`status.getAdded()` / `getRemoved()`) instead of
  a HEAD-tree comparison. Nothing is committed in that mode, so the old comparison
  always reported `0`.
- Config schema `20201` → `20202`. Migration writes `auto-commit: true` into an
  existing `config.yml` that lacks it (an explicit value you set is left alone). A
  config without the key never throws — it resolves to the bundled default.

### Fixed
- `GitUtils.getIncludedFiles()` no longer throws `NullPointerException` on a
  repository with an unborn `HEAD` (no commits yet); it returns an empty list.

---

## 3.0

The port of MineCICD off the legacy Spigot 1.13 / Java 8 / BungeeCord-chat stack
onto modern Paper and the Folia-family regionized threading model. Every item here
also ships in 3.1.

### Platform
- **Requires Java 25** (was Java 8) and **Paper API 26.1.2+** (was
  `paper-api:1.13`). **Spigot is no longer supported** — the plugin now uses
  Paper-only scheduler APIs.
- **`folia-supported: true`.** Runs on Folia itself and Folia-family servers
  (e.g. CanvasMC), not only on standard Paper.
- `api-version` raised to `26.1`.

### Folia / regionized threading
- All work is dispatched through a new `FoliaScheduler` helper wrapping the
  regionized scheduler APIs (`GlobalRegionScheduler`, `RegionScheduler`,
  `AsyncScheduler`, `Entity#getScheduler()`). `Bukkit.getScheduler()` is unusable
  under Folia and has been removed from the code path.
- Command bodies run on the async scheduler; replies to a player hop back onto that
  player's entity scheduler; console output is dispatched on the global scheduler.
- Boss bars migrated to Adventure `BossBar` and shown/hidden per-viewer through the
  regionized schedulers.
- `Bukkit.shutdown()` / server reload routed through the global region scheduler.
- Webhook handling wrapped in an async entry point with an atomic busy-lock spin
  and per-player notify dispatch.
- `Script` execution collapsed onto the scheduler with atomic result flags.
- `busyLock` changed from a plain `boolean` to `AtomicBoolean`.

### Messaging
- Chat messaging migrated from `net.md_5.bungee.api.chat.BaseComponent` to Adventure
  `Component`s authored in [MiniMessage](https://docs.advntr.dev/minimessage/format.html).
- `messages.yml` rewritten from `&`-codes to MiniMessage tags. **Existing customised
  `&`-coded `messages.yml` files keep working** via automatic legacy-format
  detection and a `LegacyComponentSerializer` fallback.
- Legacy-vs-MiniMessage detection hardened against content injection: values
  substituted into `{message}` / `{error}` are escaped so diff/commit/exception text
  cannot open MiniMessage tags or flip which serializer runs.

### Fixes rolled in during the port
- `/minecicd log` and the webhook "Changes" block: corrected a reversed diff
  direction and `/dev/null` path handling.
- `/minecicd log` on a repository's root commit no longer errors — it diffs against
  the empty tree and lists the files the root commit introduced.
- `/minecicd add`, `/minecicd remove`, and `/minecicd script` accept paths and
  script names containing spaces (quote the argument to preserve leading/trailing
  spaces).
- `/minecicd reset` and `/minecicd revert` tab-complete commit hashes; commit-hash
  tab-completion lookups are bounded to 50 commits.
- `.gitignore` is now packaged into both the plain and shaded jars
  (`maven-jar-plugin` `addDefaultExcludes` was silently dropping it, causing an
  `onEnable()` NPE).
- `javax.annotation.Nullable` → `org.jspecify.annotations.Nullable`
  (`paper-api:26.1` ships jSpecify, not jsr305).

---

## Credit

MineCICD was created by **Konstantin Dubnack (Konstanius)** —
<https://github.com/Konstanius/MineCICD>. This is a fork; all 1.x/2.x design and
implementation is his.