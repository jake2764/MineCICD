# Porting MineCICD to CanvasMC (Folia-family)

This document tracks the work to make MineCICD compatible with [CanvasMC](https://canvasmc.io/), a fork of Folia
that upstreams from Paper and enforces Folia's region-threading rules. CanvasMC ships ahead of Folia's own release
cadence — CanvasMC has stable `26.2` builds while Folia itself is still on `26.1.2` — so this plugin targets
CanvasMC/Paper API `26.2` specifically, not an older Folia/Paper baseline.

Folia (and CanvasMC, which enforces the same rules) removes the single main/server thread in favor of per-region
threads. `org.bukkit.scheduler.BukkitScheduler` (`Bukkit.getScheduler()`) is unusable there, and any code that
assumes "one main thread" — shared static state, blocking `callSyncMethod(...).get()`, direct Bukkit API calls from
async threads with no thread-hop — has to be reworked against the regionized scheduler APIs
(`GlobalRegionScheduler`, `RegionScheduler`, `AsyncScheduler`, `Entity#getScheduler()`).

The work is split into ordered groups. **Each group is one commit that compiles and behaves correctly on its own**
(verifiable on regular Paper before Folia/CanvasMC support is ever claimed) — this list is meant to be followed and
checked off top to bottom, not implemented all at once.

## Compatibility target (verified against live PaperMC/CanvasMC sources)

- **Compile dependency:** `io.papermc.paper:paper-api`, version `26.2.build.<latest-stable>-stable`, from the
  already-configured `papermc-repo` (`https://repo.papermc.io/repository/maven-public/`). CanvasMC targets this
  same Paper API surface; a separate `io.canvasmc.canvas:canvas-api` exists on `maven.canvasmc.io` but is only
  needed for Canvas-specific extensions, which this plugin doesn't use.
- **Java version:** **Java 25** — required by both Paper 26.2's build toolchain and Minecraft 26.2 itself (older
  runtimes refuse to start).
- **`folia-supported: true`** is a hard load-time gate shared by the whole Folia family, including CanvasMC —
  merely setting it is not sufficient on its own; every call site below must actually be fixed first.
- The regionized scheduler API and `org.bukkit.boss.BossBar` are both unchanged and un-deprecated between
  Paper 1.21 and 26.2 — confirmed against `jd.papermc.io/paper/26.2` and the [26.2 changelog](https://papermc.io/news/26-2/).

## Checklist

### Group 1 — Build baseline (Java 25 + Paper API 26.2)
- [ ] `pom.xml` — `<java.version>1.8</java.version>` → `25` (and `maven.compiler.source`/`target`/`<release>`
  likewise). *CanvasMC 26.2 / Minecraft 26.2 requires Java 25+; an older runtime refuses to start the server.*
- [ ] `pom.xml` — `com.destroystokyo.paper:paper-api:1.13-R0.1-SNAPSHOT` → `io.papermc.paper:paper-api:26.2.build.<latest-stable>-stable`
  (repository already configured, no repo-block change needed). *The legacy 1.13 artifact predates the
  regionized scheduler interfaces entirely — nothing below compiles without this. Pin the exact `-stable` build
  number at implementation time via the Paper Maven repo or `jd.papermc.io/paper/26.2/`, since build numbers roll
  frequently.*
- [ ] `plugin.yml` — `api-version: '1.13'` → `'26.2'`. *Load-time compatibility gate matching the new API version.*
- [ ] `Readme.md` — update version claim to Java 25 / Paper 26.2, drop Spigot (Paper-only scheduler classes are
  being introduced). Full "Folia-family" wording finalized in Group 11.
- Verify: `mvn -q compile` succeeds unchanged; behavior on regular Paper is untouched.
- **Manual check before relying on this plan:** confirm the `folia-supported: true` requirement against
  `docs.canvasmc.io`'s own plugin-compatibility page in a browser (it renders via JS and resisted automated
  fetch during planning). Strongly corroborated by PaperMC's Folia-support docs and CanvasMC's own GitHub
  description, but not yet quoted directly from a CanvasMC page.

### Group 2 — New `FoliaScheduler` helper (unused until later groups)
New file `src/main/java/ml/konstanius/minecicd/FoliaScheduler.java` with four static helpers, one per scheduler
bucket:
- [ ] `runAsync(Runnable)` → `Bukkit.getAsyncScheduler().runNow(...)` — genuinely async I/O/git work.
- [ ] `runGlobal(Runnable)` → `Bukkit.getGlobalRegionScheduler().run(...)` — non-location-bound global actions
  (console commands, shutdown, reload).
- [ ] `callGlobal(Callable<T>)` → global-scheduler run wrapped in a `CompletableFuture`, replacing
  `callSyncMethod(...).get()` (Folia has no direct equivalent). Document: only block on `.get()` from a thread
  that is *not* itself a region/global thread, to avoid self-deadlock.
- [ ] `runForPlayer(Player, Consumer<Player>)` → `player.getScheduler().run(...)` — per-player work (messages,
  boss-bar attach), since each player may be owned by a different region.
- Verify: compiles standalone, nothing references it yet.

### Group 3 — `busyLock`: `boolean` → `AtomicBoolean`
- [ ] `MineCICD.java:36` — field becomes `public static final AtomicBoolean busyLock = new AtomicBoolean(false);`
- [ ] `GitUtils.java` (7 acquire/release pairs) — `boolean ownsBusy = !busyLock; if (ownsBusy) busyLock = true;`
  → `busyLock.compareAndSet(false, true)`.
- [ ] `Script.java` — same CAS transform.
- [ ] `BaseCommand.java` — `if (busyLock)` → `if (busyLock.get())`.
- [ ] `WebhookHandler.java:279` — `.set(false)`; leave the spin-loop shape for Group 7.
- *Why:* this check-then-act race already existed on Paper but was rarely hit with one async pool; Folia's
  genuinely concurrent global/async/region threads make two git operations racing on the same working directory
  a real risk, not a theoretical one.
- Verify: compiles, same semantics on Paper.

### Group 4 — Boss bars: `busyBars` → `ConcurrentHashMap`; route mutation through global/entity schedulers
- [ ] `MineCICD.java:35` — `HashMap` → `ConcurrentHashMap`. *Concurrent put/remove/iterate from multiple
  scheduler threads.*
- [ ] `MineCICD.java` `addBar` — keep `createBossBar`/map `put` synchronous (so an immediately-following
  `changeBar` call doesn't race a deferred map population); dispatch only `bar.addPlayer(p)` per-player via
  `FoliaScheduler.runForPlayer`.
- [ ] `MineCICD.java` `changeBar` — wrap in `FoliaScheduler.runGlobal` (a bar can span players in many regions —
  no single owning region).
- [ ] `MineCICD.java` `removeBar` — swap `Bukkit.getScheduler().runTaskTimer/runTaskLater` for
  `Bukkit.getGlobalRegionScheduler().runAtFixedRate/runDelayed`. Known caveat: cleanup scheduled from
  `onDisable()` during full server shutdown is best-effort (cosmetic only).
- Verify: compiles; Paper's shim runs callbacks near-immediately, so behavior is unchanged there.

### Group 5 — `BaseCommand.java`: async scheduler swap
- [ ] `BaseCommand.java:53` — `Bukkit.getScheduler().runTaskAsynchronously(...)` → `Bukkit.getAsyncScheduler().runNow(...)`.
  *Command body is all git/JGit I/O — the async bucket, not global.*
- Verify: compiles, lambda body needs no internal changes.

### Group 6 — `BaseCommand.java`: reply via sender's entity scheduler
- [ ] Add `private static void reply(CommandSender, BaseComponent[])` — routes through
  `FoliaScheduler.runForPlayer` when sender is a `Player`, direct call otherwise (console is unbound/safe).
- [ ] Replace all `sender.sendMessage(...)` call sites in the switch body with `reply(sender, ...)`. *After
  Group 5, these all run on the async worker, off whatever region thread owns the sending player.*
- Verify: compiles; Paper's entity scheduler runs near-instantly, no perceptible latency added.

### Group 7 — `WebhookHandler.java`: async wrapper, atomic busy-lock spin, per-player notify, console dispatch hop
- [ ] `WebhookHandler.java:63` — `runTaskAsynchronously` → `Bukkit.getAsyncScheduler().runNow(...)`.
- [ ] `WebhookHandler.java:64-74` — collapse wait-loop + set into
  `while (!MineCICD.busyLock.compareAndSet(false, true)) { sleep(100); }`, closing the residual race window left
  by Group 3's minimal transform.
- [ ] `WebhookHandler.java:172-180` — per-player notify loop dispatches `p.sendMessage(components)` through
  `FoliaScheduler.runForPlayer`. *Currently runs with zero thread-hop — already unsafe on Paper, UB on Folia.*
- [ ] `WebhookHandler.java:184` — `Bukkit.getScheduler().runTask(...)` → `FoliaScheduler.runGlobal(...)` for the
  console `dispatchCommand`. *Console isn't owned by any region — global bucket.*
- Verify: compiles; `callSyncMethod`/`shutdown`/`reload` sites untouched here (Groups 8-9), file still compiles
  mid-migration.

### Group 8 — Replace `callSyncMethod(...).get()` (GitUtils x4, WebhookHandler x1)
- [ ] `GitUtils.java:339,381,448,489` and `WebhookHandler.java:226-259` — `callSyncMethod(...).get()` →
  `FoliaScheduler.callGlobal(...).get(30, TimeUnit.SECONDS)`. *Folia has no `callSyncMethod` equivalent;
  `callGlobal` is the closest concept, wrapped in a `CompletableFuture` to preserve the blocking-until-done
  ergonomics this code needs (sequential plugin unload/load).* The bounded timeout is added defensive hygiene
  while touching the line, not itself Folia-required.
- Blocking `.get()` is safe here specifically because every call site is reached only from an async-scheduler
  worker (never a region/global thread) — this is a convention to preserve, not compiler-enforced.
- **Known limitation, not something to fix:** individual-plugin-reload depends on the third-party PlugManX
  plugin's own Folia-readiness, which is outside this codebase's control. Document in `Readme.md` for anyone
  enabling `webhooks.allow-individual-reload` / `experimental-jar-loading` on Folia-family servers.
- Verify: compiles, unchanged behavior on Paper.

### Group 9 — `WebhookHandler.java`: `Bukkit.shutdown()` / `Bukkit.reload()` through global scheduler
- [ ] `WebhookHandler.java:266-270` — wrap both calls in `FoliaScheduler.runGlobal(...)`. *These currently run
  directly on the async webhook thread with no hop at all — whole-server lifecycle actions need
  global-scheduler coordination across regions.*
- Verify: compiles, one extra hop on Paper, no functional difference.

### Group 10 — `Script.java`: drop redundant nested scheduler hop, fix unsynchronized result flags
- [ ] `Script.java:50-128` — collapse the outer `runTask` + redundant inner `runTask` (which returns before
  completion via non-blocking `.getOwner()`) into a single `FoliaScheduler.runGlobal(...)` wrapping the whole
  line loop.
- [ ] `int[] result` / `String[] output` → `AtomicInteger` / `AtomicReference<String>`. *No visibility guarantee
  between writer (scheduled task thread) and the busy-waiting caller thread under the Java Memory Model —
  incidentally masked on Paper by scheduler-related memory barriers, a real hang risk once Folia's genuinely
  parallel threads remove that incidental protection.*
- Known limitation: long scripts / `! <shell>` steps still occupy the global scheduler thread for their
  duration, same as they occupied the main thread before — not a new regression, out of scope to redesign as
  per-line async.
- Verify: compiles, unchanged behavior on Paper.

### Group 11 — Flip `folia-supported: true`, refresh docs (last commit)
- [ ] `plugin.yml` — add `folia-supported: true`. *Hard load-time gate shared by the whole Folia family,
  including CanvasMC — must only be set once every prior group has landed.*
- [ ] `Readme.md` — add a "Folia-family support" section: min Paper API 26.2 / Java 25, Spigot no longer
  supported, PlugManX caveat from Group 8. Say **"Folia-family servers, including CanvasMC"** rather than
  "Folia" alone, since CanvasMC — the actual deployment target — is a Folia fork with its own faster release
  cadence, not Folia itself.
- Verify end-to-end on a **real CanvasMC 26.2 server jar** (first commit where the plugin will actually be
  allowed to load): `/minecicd pull`, `/minecicd push`, trigger a webhook, exercise
  individual-reload/`experimental-jar-loading` if PlugManX is available on Canvas.

## Verification summary
- After each group: `mvn -q compile` (and ideally `mvn -q package`) must succeed.
- After Groups 1-10: manually smoke-test on a regular Paper server (`/minecicd` subcommands, webhook trigger,
  boss bar) to confirm no regression before Folia-family support is claimed.
- After Group 11: repeat the smoke test on an actual **CanvasMC 26.2** server jar.