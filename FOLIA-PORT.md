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

Separately, the `paper-api` bump from `1.13` to `26.2` doesn't force it (`CommandSender.sendMessage(BaseComponent...)`
is deprecated in 26.2, not removed), but the plugin's messaging system is also being migrated off the legacy
`net.md_5.bungee.api.chat.BaseComponent` API to Adventure Components authored via MiniMessage — see Group 2.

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
- **Build verification must use `mvn -q clean compile`, not `mvn -q compile`.** An incremental build can
  return success without actually recompiling when `target/classes` is already populated (e.g. by an IDE) and
  no `.java` sources changed. This produced a false pass on Group 1: the `javax.annotation` fallout from the
  `paper-api` bump (see Group 1's Nullable fix) only surfaced once a later change forced a full recompile.
- **`folia-supported: true`** is a hard load-time gate shared by the whole Folia family, including CanvasMC —
  merely setting it is not sufficient on its own; every call site below must actually be fixed first.
- The regionized scheduler API and `org.bukkit.boss.BossBar` are both unchanged and un-deprecated between
  Paper 1.21 and 26.2 — confirmed against `jd.papermc.io/paper/26.2` and the [26.2 changelog](https://papermc.io/news/26-2/).
- `CommandSender.sendMessage(BaseComponent...)` is present in 26.2, only `@Deprecated`, not removed — the version
  bump alone doesn't force the messaging migration in Group 2, it's a deliberate choice. `CommandSender`/`Player`
  implement Adventure's `Audience` directly, and MiniMessage has been bundled in Paper's API since 1.18+ — no new
  dependency needed for Group 2.

## Checklist

### Group 1 — Build baseline (Java 25 + Paper API 26.2)
- [x] `pom.xml` — `<java.version>1.8</java.version>` → `25` (and `maven.compiler.source`/`target`/`<release>`
  likewise). *CanvasMC 26.2 / Minecraft 26.2 requires Java 25+; an older runtime refuses to start the server.*
- [x] `pom.xml` — `com.destroystokyo.paper:paper-api:1.13-R0.1-SNAPSHOT` → `io.papermc.paper:paper-api:26.2.build.<latest-stable>-stable`
  (repository already configured, no repo-block change needed). *The legacy 1.13 artifact predates the
  regionized scheduler interfaces entirely — nothing below compiles without this. Pin the exact `-stable` build
  number at implementation time via the Paper Maven repo or `jd.papermc.io/paper/26.2/`, since build numbers roll
  frequently.*
- [x] `plugin.yml` — `api-version: '1.13'` → `'26.2'`. *Load-time compatibility gate matching the new API version.*
- [x] `Readme.md` — update version claim to Java 25 / Paper 26.2, drop Spigot (Paper-only scheduler classes are
  being introduced). Full "Folia-family" wording finalized in Group 12.
- Verify: `mvn -q clean compile` succeeds unchanged; behavior on regular Paper is untouched.
- **Manual check before relying on this plan:** confirm the `folia-supported: true` requirement against
  `docs.canvasmc.io`'s own plugin-compatibility page in a browser (it renders via JS and resisted automated
  fetch during planning). Strongly corroborated by PaperMC's Folia-support docs and CanvasMC's own GitHub
  description, but not yet quoted directly from a CanvasMC page.
- **Fallout landed after this group merged:**
  - `javax.annotation.Nullable` → `org.jspecify.annotations.Nullable` in `BaseCommandTabCompleter.java` — the
    legacy `paper-api:1.13` exposed `javax.annotation` transitively (old Guava → findbugs jsr305);
    `paper-api:26.2` ships `org.jspecify` instead, which is what Paper's own API now uses. Fixed in `9918d6e`,
    which is also what prompted this doc's verify steps to switch to `mvn -q clean compile` (see the
    compatibility-target note above) after the incremental-build false pass masked the break.
  - `.gitignore` missing from both the plain and shaded jar at runtime — `GitUtils.loadGitIgnore()` NPEs on
    `Objects.requireNonNull(getResource(".gitignore"))` during `onEnable()`. Root cause: `maven-jar-plugin`'s
    `addDefaultExcludes` (on by default; Group 1's `pom.xml` edits never touched it — confirmed via
    `git diff 81a6537^ 81a6537 -- pom.xml`) drops VCS-metadata files like `.gitignore` when packaging
    `target/classes` into the jar. `maven-resources-plugin` copies it into `target/classes` correctly, so this
    was purely an archiver-level exclusion, not a resources-copy issue. Pre-existing since `.gitignore`-as-a-
    resource was introduced in `92dbd0e`, long before this port — not caused by Group 1. **Fix landed in
    `pom.xml`:** explicitly declare `maven-jar-plugin:3.4.1` with `<addDefaultExcludes>false</addDefaultExcludes>`.
    Verified via `unzip -l` on both `target/original-MineCICD-2.2.1.jar` and the shaded
    `target/MineCICD-2.2.1.jar` — `.gitignore` now present in both; all other bundled resources (`config.yml`,
    `messages.yml`, `secrets.yml`, `example_script.sh`, `linux-replace.exe`, `windows-replace.exe`) were never
    affected.

### Group 2 — Migrate messaging from `BaseComponent` to Adventure/MiniMessage
- [x] `Messages.java` — remove `net.md_5.bungee.api.ChatColor`/`BaseComponent`/`ComponentBuilder`/`TextComponent`
  imports; add `net.kyori.adventure.text.Component`, `net.kyori.adventure.text.minimessage.MiniMessage`,
  `net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer`.
  - Replace `messageToComponent(String)` (was `BaseComponent[]`) with a method returning `Component`: detect
    legacy `&[0-9a-fk-or]` patterns first and route through `LegacyComponentSerializer.legacyAmpersand().deserialize(message)`;
    otherwise `MiniMessage.miniMessage().deserialize(message)`. *Preserves existing users' customized `&`-coded
    `messages.yml` files while letting the bundled default move to MiniMessage tags.*
  - `getRichMessage(...)` (×2 overloads) return type changes from `BaseComponent[]` to `Component`.
  - `getMessage`/`getCleanMessage` (plain-`String` helpers) are untouched — they never touched `BaseComponent`.
- [x] `BaseCommand.java` — no direct bungee imports exist here (it only consumes `Messages`' static-imported
  helpers), so changing `getRichMessage`'s return type should resolve the existing `sender.sendMessage(...)`
  calls onto the `Audience.sendMessage(Component)` overload automatically. Compile and confirm no call site
  needs a manual edit; fix any ambiguous-overload errors if they surface rather than pre-emptively rewriting
  all 68 sites.
- [x] `WebhookHandler.java:170,175` — `BaseComponent[] components = Messages.messageToComponent(rawMsg); ...
  p.sendMessage(components);` → `Component component = Messages.messageToComponent(rawMsg); ...
  p.sendMessage(component);`. Swap the `BaseComponent` import for `Component`.
- [x] `src/main/resources/messages.yml` — rewrite all 68 keys from `&`-codes to MiniMessage tags (e.g.
  `&7[&aMine&bCI&dCD&7] &r` → `<gray>[<green>Mine<aqua>CI<light_purple>CD<gray>] `). Keep `{placeholder}` tokens
  exactly as-is (substituted via `String.replace` before MiniMessage parsing — no syntax collision with
  MiniMessage's `<tag>` format). Update the file's header comment to document the new authoring format and note
  that old `&`-coded custom files still work via the legacy-detection fallback in `Messages.java`.
- Verify: compiles; manually diff a sampling of rendered messages before/after to confirm colors match; simulate
  an existing user by placing a `&`-coded on-disk `messages.yml` in the plugin data folder and confirm it still
  renders correctly via the fallback path.

**Known gap, found after landing (boss bar titles render literal MiniMessage tags):** `getCleanMessage(...)`
strips only legacy `&[0-9a-fk-or]` codes via regex. Now that `messages.yml` is 100% MiniMessage tags (zero `&`
codes remain), that regex is a no-op — `getCleanMessage` returns the raw tagged source unchanged. Every single
`getCleanMessage` call site (all 33 of them, 29 distinct `bossbar-*` keys, across `BaseCommand.java`,
`GitUtils.java`, `Script.java`, `WebhookHandler.java`) feeds `MineCICD.addBar`/`changeBar`'s `String title`
straight into legacy `org.bukkit.boss.BossBar` (`Bukkit.createBossBar`/`BossBar#setTitle`), which doesn't parse
MiniMessage — players see the literal `<gray>[<green>...` tags in the boss bar. `getRichMessage`'s 68 call
sites (all routed through `Audience.sendMessage(Component)`) and `getMessage`'s call sites (all explicitly
routed through `Messages.messageToComponent(...)` before sending) are unaffected — chat renders correctly.
- **Fix scope decision:** the actual Adventure `net.kyori.adventure.bossbar.BossBar` type migration (title
  becomes `Component`, `BarColor`/`BarStyle` become `BossBar.Color`/`Overlay` — both map 1:1 for every value
  this plugin uses: `BLUE`/`GREEN`/`RED`/`YELLOW` and `SOLID`→`PROGRESS`/`SEGMENTED_12`→`NOTCHED_12`) is folded
  into **Group 5** below rather than done as a standalone fix now — Group 5 already rewrites every line touching
  `addBar`/`changeBar`/`removeBar` for scheduler-safety, and Adventure's per-viewer `Audience.showBossBar`/
  `hideBossBar` model is the same per-player dispatch Group 5 is already moving into `FoliaScheduler.runForPlayer`;
  splitting the type swap out would mean editing those same lines twice.
  - Once Group 5 lands, boss bars take `Component` directly via `getRichMessage`, and `getCleanMessage` is no
    longer needed for boss bars at all.
  - The visible bug itself doesn't require waiting for Group 5, though: a narrow, isolated fix — have
    `getCleanMessage` parse via `messageToComponent(...)` and flatten with
    `PlainTextComponentSerializer.plainText().serialize(...)` instead of the stale regex — fixes it without
    touching `addBar`/`changeBar`/`removeBar` or any scheduler code, and won't be redone by Group 5's later
    type swap. Left unapplied pending a decision on timing.
- **Every other `getMessage`/`getRichMessage` consumer was checked for the same failure mode; all resolve to
  Adventure-aware sinks.** One fragile-but-working case, not a bug: `Script.java`'s `script-error-console`
  messages are built via plain `getMessage(...)`, stored in a `String`, and thrown as `Exception.getMessage()`
  before being fed back into `getRichMessage("script-failed", ...)`'s `{error}` variable — the MiniMessage tags
  survive that round-trip fine since the combined string is parsed once via `messageToComponent` at the end.
  But `MineCICD.logError(e)` also logs that same raw tagged string straight to the console/log file, so tags
  show up unrendered there. Not a regression — the equivalent `&`-coded string leaked into the log the same way
  pre-migration — and not something to fix, just recorded as the only other consumer that touches unparsed
  MiniMessage source outside of `getCleanMessage`.

### Group 3 — New `FoliaScheduler` helper (unused until later groups)
New file `src/main/java/ml/konstanius/minecicd/FoliaScheduler.java` with four static helpers, one per scheduler
bucket:
- [x] `runAsync(Runnable)` → `Bukkit.getAsyncScheduler().runNow(...)` — genuinely async I/O/git work.
- [x] `runGlobal(Runnable)` → `Bukkit.getGlobalRegionScheduler().run(...)` — non-location-bound global actions
  (console commands, shutdown, reload).
- [x] `callGlobal(Callable<T>)` → global-scheduler run wrapped in a `CompletableFuture`, replacing
  `callSyncMethod(...).get()` (Folia has no direct equivalent). Document: only block on `.get()` from a thread
  that is *not* itself a region/global thread, to avoid self-deadlock.
- [x] `runForPlayer(Player, Consumer<Player>)` → `player.getScheduler().run(...)` — per-player work (messages,
  boss-bar attach), since each player may be owned by a different region.
- Verify: `mvn -q clean compile` succeeds — confirmed, compiles standalone; nothing references it yet.

### Group 4 — `busyLock`: `boolean` → `AtomicBoolean`
- [x] `MineCICD.java:37` — field becomes `public static final AtomicBoolean busyLock = new AtomicBoolean(false);`
  (shifted from :36 to :37 by the added `AtomicBoolean` import).
- [x] `GitUtils.java` (7 acquire/release pairs) — `boolean ownsBusy = !busyLock; if (ownsBusy) busyLock = true;`
  → `busyLock.compareAndSet(false, true)`.
- [x] `Script.java` — same CAS transform.
- [x] `BaseCommand.java` — `if (busyLock)` → `if (busyLock.get())`.
- [x] `WebhookHandler.java:279` — `.set(false)`; leave the spin-loop shape for Group 8. Also needed `.get()`/
  `.set(true)` at lines 64/74 (the spin-wait check and the post-wait set) purely to compile against the new
  type — same racy shape as before, not yet collapsed into the atomic CAS loop Group 8 introduces.
- *Why:* this check-then-act race already existed on Paper but was rarely hit with one async pool; Folia's
  genuinely concurrent global/async/region threads make two git operations racing on the same working directory
  a real risk, not a theoretical one.
- Verify: `mvn -q clean compile` succeeds — confirmed, `BUILD SUCCESS`, 10 source files recompiled, no errors
  (one pre-existing unrelated `Migration.java` deprecation warning).

### Group 5 — Boss bars: `busyBars` → `ConcurrentHashMap`; route mutation through global/entity schedulers;
migrate to Adventure `BossBar`
- [x] `MineCICD.java:35` — `HashMap<String, BossBar>` → `ConcurrentHashMap<String, BossBar>`, where `BossBar` is
  now `net.kyori.adventure.bossbar.BossBar` (see below), not `org.bukkit.boss.BossBar`. *Concurrent put/remove/
  iterate from multiple scheduler threads.*
- [x] Swap `org.bukkit.boss.BossBar`/`BarColor`/`BarStyle` for `net.kyori.adventure.bossbar.BossBar`/
  `BossBar.Color`/`BossBar.Overlay` everywhere they're referenced (`MineCICD.java`, `BaseCommand.java`,
  `GitUtils.java`, `Script.java`, `WebhookHandler.java`). Folded in here from the Group 2 gap noted above, since
  it touches the exact same lines this group already rewrites for scheduler-safety. Mapping (1:1, no lossy
  cases for anything this plugin uses): `BarColor.BLUE/GREEN/RED/YELLOW` → `BossBar.Color.BLUE/GREEN/RED/YELLOW`;
  `BarStyle.SOLID` → `BossBar.Overlay.PROGRESS`; `BarStyle.SEGMENTED_12` → `BossBar.Overlay.NOTCHED_12`.
  `Bukkit.createBossBar(title, color, style)` → `BossBar.bossBar(component, progress, color, overlay)`.
- [x] `MineCICD.java` `addBar` — title param becomes `Component` (fed from `getRichMessage(...)` instead of
  `getCleanMessage(...)` at every call site — retires `getCleanMessage`'s use for boss bars, closing the Group 2
  gap noted above for good instead of just patching the regex). Keep bar construction/map `put` synchronous (so
  an immediately-following `changeBar` call doesn't race a deferred map population); dispatch only
  `player.showBossBar(bar)` per-player via `FoliaScheduler.runForPlayer` (replaces `bar.addPlayer(p)`).
- [x] `MineCICD.java` `changeBar` — `bar.setTitle(title)`/`.setColor(...)`/`.setStyle(...)` → `bar.name(component)`/
  `.color(...)`/`.overlay(...)`. Wrap in `FoliaScheduler.runGlobal` (a bar can span players in many regions — no
  single owning region).
- [x] `MineCICD.java` `removeBar` — `bar.removeAll()` → per-player `player.hideBossBar(bar)` (Adventure has no
  bulk `removeAll`; iterate `Bukkit.getOnlinePlayers()` the same way `addBar` does). Swap
  `Bukkit.getScheduler().runTaskTimer/runTaskLater` for `Bukkit.getGlobalRegionScheduler().runAtFixedRate/
  runDelayed`. Known caveat: cleanup scheduled from `onDisable()` during full server shutdown is best-effort
  (cosmetic only).
- Verify: `mvn -q clean compile` succeeds — confirmed, `BUILD SUCCESS`, 11 source files recompiled, no new
  warnings (pre-existing, unrelated deprecations only: `java.net.URL(String)` in `MineCICD.java`/`BaseCommand.java`,
  `Plugin#getPluginLoader()` in `Migration.java`, `Runtime#exec(String)` in `GitSecret.java`). Manual in-game
  confirmation that boss bar titles render MiniMessage tags correctly (the Group 2 gap's actual symptom) and that
  color/style still match what `BarColor`/`BarStyle` produced before is still outstanding — not done as part of
  this change.
- **Group 2 gap closed:** `getCleanMessage` (both overloads) is now dead code — every call site listed in the
  Group 2 gap note above was migrated to `getRichMessage`, which now feeds boss bar titles as `Component`
  directly. Removed `getCleanMessage` from `Messages.java` entirely rather than leaving it unused.

### Group 6 — `BaseCommand.java`: async scheduler swap
- [x] `BaseCommand.java:53` — `Bukkit.getScheduler().runTaskAsynchronously(...)` → `Bukkit.getAsyncScheduler().runNow(...)`.
  *Command body is all git/JGit I/O — the async bucket, not global.* Implemented as `FoliaScheduler.runAsync(...)`
  rather than inlining `Bukkit.getAsyncScheduler().runNow(...)` directly — behaviorally identical (that's exactly
  what `runAsync` wraps, per Group 3), but keeps the raw Paper scheduler API confined to `FoliaScheduler` instead
  of leaking into `BaseCommand.java` too. `Bukkit` import dropped from `BaseCommand.java` — no longer referenced
  anywhere else in the file.
- Verify: `mvn -q clean compile` succeeds — confirmed, `BUILD SUCCESS`, lambda body needed no internal changes.

### Group 7 — `BaseCommand.java`: reply via sender's entity scheduler
- [x] Add `private static void reply(CommandSender, Component)` — routes through `FoliaScheduler.runForPlayer`
  when sender is a `Player`, direct call otherwise (console is unbound/safe). *`Component`, not `BaseComponent[]`,
  since Group 2 already migrated `Messages`' return types.*
- [x] Replace all `sender.sendMessage(...)` call sites in the switch body with `reply(sender, ...)`. *After
  Group 6, these all run on the async worker, off whatever region thread owns the sending player.* 65 call sites
  converted (all of them inside the `FoliaScheduler.runAsync` lambda, including the two `Messages.
  messageToComponent(...)`-based ones in the `log` case). The two `sender.sendMessage(...)` calls outside the
  async block (permission-denied and busy-lock replies, both still on whatever thread called `onCommand`) were
  deliberately left as direct calls — they're synchronous, pre-dispatch, and out of scope for this group.
- Verify: `mvn -q clean compile` succeeds — confirmed, `BUILD SUCCESS`; Paper's entity scheduler runs
  near-instantly, no perceptible latency added.

### Group 8 — `WebhookHandler.java`: async wrapper, atomic busy-lock spin, per-player notify, console dispatch hop
- [x] `WebhookHandler.java:63` — `runTaskAsynchronously` → `Bukkit.getAsyncScheduler().runNow(...)`. Implemented
  as `FoliaScheduler.runAsync(...)`, same rationale as Group 6.
- [x] `WebhookHandler.java:64-74` — collapse wait-loop + set into
  `while (!MineCICD.busyLock.compareAndSet(false, true)) { sleep(100); }`, closing the residual race window left
  by Group 4's minimal transform. The now-redundant `MineCICD.busyLock.set(true);` inside the `try` block was
  removed — the CAS loop itself is the acquire.
- [x] `WebhookHandler.java:172-180` — per-player notify loop dispatches `p.sendMessage(component)` (singular
  `Component`, per Group 2) through `FoliaScheduler.runForPlayer`. *Currently runs with zero thread-hop — already
  unsafe on Paper, UB on Folia.*
- [x] `WebhookHandler.java:184` — `Bukkit.getScheduler().runTask(...)` → `FoliaScheduler.runGlobal(...)` for the
  console `dispatchCommand`. *Console isn't owned by any region — global bucket.*
- Verify: `mvn -q clean compile` succeeds — confirmed, `BUILD SUCCESS`, no new warnings; `callSyncMethod`/
  `shutdown`/`reload` sites confirmed untouched (Groups 9-10), file still compiles mid-migration.

### Group 9 — Replace `callSyncMethod(...).get()` (GitUtils x4, WebhookHandler x1)
- [x] `GitUtils.java` (4 sites, actual lines 337/379/446/487 — plan's 339/381/448/489 had drifted) and
  `WebhookHandler.java:225` — `MineCICD.plugin.getServer().getScheduler().callSyncMethod(MineCICD.plugin, ...).get()`
  → `FoliaScheduler.callGlobal(...).get(30, TimeUnit.SECONDS)`. *Folia has no `callSyncMethod` equivalent;
  `callGlobal` is the closest concept, wrapped in a `CompletableFuture` to preserve the blocking-until-done
  ergonomics this code needs (sequential plugin unload/load).* The bounded timeout is added defensive hygiene
  while touching the line, not itself Folia-required. `import java.util.concurrent.TimeUnit;` added to both
  files. All 5 catch blocks already catch `Exception`, so the new `TimeoutException` needs no new handling.
- Blocking `.get()` is safe here specifically because every call site is reached only from an async-scheduler
  worker (never a region/global thread) — this is a convention to preserve, not compiler-enforced.
  **Trace verified before implementing (all three entry points):**
  - *Command* (`/minecicd pull`, incl. the `experimental-jar-loading` plugman sub-paths): `BaseCommand.onCommand`
    does only the permission/busy check on its calling thread (Paper main; Folia player→region or console→global
    thread), then `FoliaScheduler.runAsync(...)` — the whole switch body incl. `GitUtils.pull()` runs on an
    AsyncScheduler worker.
  - *Webhook*: `WebhookHandler.handle` runs on the `com.sun.net.httpserver` dispatcher thread (`setExecutor(null)`
    → inline on that JDK thread, not a Bukkit thread at all); everything from line 62 on — `GitUtils.pull()` and
    the `WebhookHandler:225` site — is inside `FoliaScheduler.runAsync(...)`, i.e. an AsyncScheduler worker.
  - *onEnable / onDisable*: neither reaches `pull()` or any `callSyncMethod` site. `Migration.migrate()` has no
    such references; `MineCICD.reload()` (also reachable from the `reload` command) touches config/messages/
    gitignore/branch/secret/webhook only. So the global-thread deadlock path the guard below protects against is
    not currently exercised — but it is not structurally prevented either.
- **Addition beyond the plan — runtime deadlock guard in `FoliaScheduler.callGlobal`.** On entry it checks
  `Bukkit.isPrimaryThread() || Bukkit.isGlobalTickThread()` (both present and un-deprecated in paper-api 26.2 —
  `Server.isPrimaryThread()` is true for any Folia tick thread, region or global, and for the Paper main thread;
  `isGlobalTickThread()` is the explicit global-region check) and throws `IllegalStateException` naming the
  offending thread instead of returning a future whose `.get()` could only ever deadlock that tick loop
  (silently, no exception, just a stopped thread). A loud crash beats a silent hang.
- **Addition beyond the plan — `callGlobal` Javadoc** now states the invariant plainly: every caller must
  already be on an async worker; this is a convention, not compiler-enforced; the guard is only a backstop.
- **Correction (Group 12):** this originally flagged individual-plugin-reload as depending on PlugManX's own
  Folia-readiness, an open question outside this codebase's control, and called for a Readme caveat. Confirmed
  PlugManX is Folia-compatible, so no caveat is needed — `webhooks.allow-individual-reload` /
  `experimental-jar-loading` need no special warning on Folia-family servers.
- Verify: `mvn -q clean compile` succeeds — confirmed, `BUILD SUCCESS`, 11 source files recompiled, only the
  pre-existing unrelated `Migration.java` `getPluginLoader()` deprecation warning. Behavior on Paper unchanged
  (the guard's condition is false on an async worker, which is where every call site already runs).

### Group 10 — `WebhookHandler.java`: `Bukkit.shutdown()` / `Bukkit.reload()` through global scheduler
- [x] `WebhookHandler.java:266-270` — wrap both calls in `FoliaScheduler.runGlobal(...)`. *These currently run
  directly on the async webhook thread with no hop at all — whole-server lifecycle actions need
  global-scheduler coordination across regions.*
- Verify: `mvn -q clean compile` succeeds — confirmed, `BUILD SUCCESS`.

### Group 11 — `Script.java`: drop redundant nested scheduler hop, fix unsynchronized result flags
- [x] `Script.java:50-128` — collapse the outer `runTask` + redundant inner `runTask` (which returns before
  completion via non-blocking `.getOwner()`) into a single `FoliaScheduler.runGlobal(...)` wrapping the whole
  line loop. **Confirmed before implementing, not assumed:** the inner `runTask(...).getOwner()` call never
  blocked — `getOwner()` just returns the owning plugin — and Bukkit's single-threaded scheduler doesn't
  re-enter its pending queue until the *outer* task's `run()` returns, so the `if (result[0] == 1) break;`
  check immediately following the inner schedule call always ran before the inner task itself ever executed.
  The inner hop provided no real ordering guarantee to begin with; collapsing it makes `dispatchCommand` run
  synchronously in line with the loop instead of fixing a real synchronization point.
- [x] `int[] result` / `String[] output` → `AtomicInteger` / `AtomicReference<String>`. *No visibility guarantee
  between writer (scheduled task thread) and the busy-waiting caller thread under the Java Memory Model —
  incidentally masked on Paper by scheduler-related memory barriers, a real hang risk once Folia's genuinely
  parallel threads remove that incidental protection.*
- Known limitation: long scripts / `! <shell>` steps still occupy the global scheduler thread for their
  duration, same as they occupied the main thread before — not a new regression, out of scope to redesign as
  per-line async.
- Verify: `mvn -q clean compile` succeeds — confirmed, `BUILD SUCCESS`.

### Group 12 — Flip `folia-supported: true`, refresh docs (last commit)
- [x] `plugin.yml` — add `folia-supported: true`. *Hard load-time gate shared by the whole Folia family,
  including CanvasMC — must only be set once every prior group has landed.*
- [x] `Readme.md` — added a "Folia-family support" section: min Paper API 26.2 / Java 25, Spigot no longer
  supported, plus a note on the MiniMessage authoring format from Group 2. Says **"Folia-family servers,
  including CanvasMC"** rather than "Folia" alone, since CanvasMC — the actual deployment target — is a Folia
  fork with its own faster release cadence, not Folia itself. The PlugManX caveat originally planned here was
  dropped: PlugManX is confirmed Folia-compatible (see the Group 9 correction above), so there's nothing to
  warn about.
- [x] Version bumped `2.2.1` → `2.3` in `pom.xml`, `plugin.yml`, and the `Readme.md` version banner, alongside
  this group's changes.
- Verify end-to-end on a **real CanvasMC 26.2 server jar** (first commit where the plugin will actually be
  allowed to load): `/minecicd pull`, `/minecicd push`, trigger a webhook, exercise
  individual-reload/`experimental-jar-loading`.

## Verification summary
- After each group: `mvn -q clean compile` (and ideally `mvn -q clean package`) must succeed. Always
  `clean` — an incremental `mvn compile` can report success without recompiling when `target/classes` is
  already populated and no sources changed, which is exactly what produced the false pass on Group 1.
- After Groups 1-11: manually smoke-test on a regular Paper server (`/minecicd` subcommands, webhook trigger,
  boss bar, chat message colors) to confirm no regression before Folia-family support is claimed.
- After Group 12: repeat the smoke test on an actual **CanvasMC 26.2** server jar.

## Message-system hardening (found during in-game testing, fixed separately from the port)

- **`log <hash>` (and independently, the webhook notification) rendered literal MiniMessage tags.** Root
  cause: `BaseCommand.java`'s `log <hash>` branch and `WebhookHandler.java`'s webhook notification both built
  their `{changes}` placeholder from hardcoded legacy `&`-codes (`&a+`, `&c-`, `&b#`, `&7No changes`) left over
  from before Group 2 — Group 2 only migrated `messages.yml`, never these inline Java literals. Once
  substituted into `log-single-commit`/`webhook-event` (both pure MiniMessage since Group 2), the assembled
  string contained both `<tag>` syntax and `&`-codes; `Messages.messageToComponent`'s legacy-detection regex
  matched the leftover `&`-codes and routed the *whole* message through `LegacyComponentSerializer` instead of
  MiniMessage, which doesn't understand `<gray>`/`<green>` tags — they passed through as literal text. Fixed
  (commit converting the 8 literals to MiniMessage tags): `&a`→`<green>`, `&c`→`<red>`, `&b`→`<aqua>`,
  `&7`→`<gray>`.
- **The legacy/MiniMessage decision itself was a live injection risk, hardened separately.**
  `messageToComponent`'s auto-detection ran on the fully-*assembled* string (template + substituted
  `{placeholder}` values), so arbitrary content flowing through `{message}` (git commit messages) or `{error}`
  (exception text) containing a literal `&`-code could flip an otherwise-MiniMessage message into the legacy
  branch — the exact failure mode above, just from user/exception content instead of a hardcoded literal.
  Hardened in `Messages.java` (separate commit from the literal-conversion fix above, since it's a message-system
  behavior change, not port work):
  - **Decide format from the raw template, not the assembled string** (`Messages.isLegacyTemplate(key, prefixed)`)
    — checks the on-disk `messages.yml` value for a key (and the `prefix` template too, if applicable) *before*
    any `{placeholder}` substitution. `getMessage`/`getRichMessage` and the three direct `messageToComponent`
    callers (`log <hash>`, the `log <page>` list view, the webhook notification) all decide this way now, so
    substituted content can never influence which serializer runs.
  - **Escape `<` (only `<`, not `>`) in `{message}`/`{error}` substitutions when the destination is MiniMessage**
    — these are the two placeholders that carry genuinely arbitrary freeform text (commit messages, exception
    text); `\<` renders as a literal `<` character rather than being read as tag-open syntax. Deliberately
    *not* applied to every substituted value — `{changes}` is built by the plugin itself using intentional
    MiniMessage tags (the fix above), and blanket-escaping would have neutralized those tags too. Confirmed via
    a standalone test harness run against the real code path before committing: a commit message
    `fix <config> parsing & retry` renders with `<config>` shown as literal characters and `&` untouched (not
    misread as a color code), while `{changes}`'s `<green>+ path` still renders as actual green color.
    `>` needs no escaping — MiniMessage only treats it specially while closing an already-open tag, so with `<`
    escaped a lone `>` is inert; escaping it anyway left an unconsumed literal backslash (verified, then
    reverted) since MiniMessage has no `\>` escape.
  - No equivalent escape exists for the legacy `&`-code format (no backslash-escape convention), so a legacy
    branch is unaffected either way — the same residual risk that has always existed for arbitrary text on
    Bukkit/Spigot's legacy chat-color system, not something this port introduced or was asked to close.
  - Options C (decide format once per whole file) and D (drop legacy support entirely) were considered and
    explicitly not taken — C loses support for a partially hand-migrated custom file, D breaks Group 2's
    backward-compatibility promise for existing legacy-format installs.

## Post-port follow-ups (found during in-game testing, not part of the port itself)

- **`reset`/`revert` didn't tab-complete commit hashes, unlike `log`. Fixed** (own commit, not part of any port
  group). `BaseCommandTabCompleter.getUnfiltered`'s switch had cases for `add`, `remove`, `diff`, `resolve`,
  `script`, `log` — `reset` and `revert` fell through to `default: return new ArrayList<>();`, so tab after
  `/minecicd reset ` or `/minecicd revert ` suggested nothing, even though both take the same kind of argument
  (a 40-char commit hash or a commit URL) as `log`. Confirmed pre-existing: this file has no scheduler/Adventure/
  messaging content and wasn't touched by Groups 1-8.
  - Fix: added a shared `case "reset": case "revert":` mirroring `log`'s commit-hash lookup (`Git.open(new
    File("."))` + `git.log().call()`, collecting every `commit.getName()`), but without `log`'s page-number
    suffix — `reset`/`revert` take a hash or URL, not a page number.
  - **Checked before copying the pattern, not assumed:** whether opening the repo and walking the *entire*
    commit history on every tab keypress is a performance concern for a large history. Benchmarked JGit's
    exact `git.log().call()` + collect-into-`ArrayList` path (matching the completer's code) against synthetic
    repos built via `git fast-import`: **5,000 commits** → ~480ms cold, ~40ms warm per call; **50,000 commits**
    → ~870ms cold, ~230-260ms warm per call. Tab-completion runs synchronously on whatever thread handles the
    completion request (no async hop in Bukkit's `TabCompleter` API) — so on a server with tens of thousands of
    commits, every keypress while typing `/minecicd log/reset/revert <tab>` would stall that thread for roughly
    a quarter-second to the better part of a second. **This is a real, measured concern, not hypothetical** —
    but it's pre-existing in `log`'s completer, not something this fix introduces; adding `reset`/`revert`
    extends the same already-expensive pattern to two more subcommands rather than making the per-call cost any
    worse. Implemented as instructed (mirror `log`'s pattern) rather than redesigning it (e.g. bounding the walk
    with `setMaxCount(...)`, caching, or debouncing) — flagged here as a worthwhile follow-up if the plugin ever
    needs to support genuinely large repository histories.
  - **Bounded, own commit:** all three `git.log()` call sites (`log`, `reset`, `revert`) now use
    `git.log().setMaxCount(50).call()`, capping the walk instead of collecting the entire history on every tab
    keypress. Caching/debouncing weren't pursued — a 50-commit cap alone puts every call well inside the
    sub-millisecond range implied by the benchmark above, and tab-completion only ever needs the most recent
    commits, not deep history.
  - **Confirmed the no-repo-yet path**, empirically: `Git.open(new File("."))` throws
    `org.eclipse.jgit.errors.RepositoryNotFoundException` (an `IOException`) when no `.git` exists at that path.
    The new `reset`/`revert` cases use the identical `try { ... } catch (Exception e) { return new
    ArrayList<>(); }` wrapping `log` already uses, so this can't throw into the completer either.