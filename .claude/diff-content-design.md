# Design: in-game staged-diff viewer (`/minecicd diff <path>`)

**Status:** shelved, not implemented. This is a complete design hand-off so a fresh
session can pick it up cold. Nothing in this document has been written to code.

**Owner decisions already made** (see "Decisions recorded" at the bottom):
permission split — take it; `diff local` consolidation — take it;
`DISPLAY_LINE_MAX` — 100, not 160.

---

## 1. Feature description

Let server admins inspect *staged* diffs from in-game chat, without shell access to
the host. Hosted panels frequently give no shell, so `git show :path` /
`git diff --cached` are not available to most users — this feature is their only way
to verify what a `/minecicd push` will actually send, in particular that secret
scrubbing worked, before anything reaches the remote.

Two parts:

### 1a. `/minecicd diff local` — make the file list actionable

Keep the current behaviour (list of changed paths) but for the **local** list only:

- Each path becomes **clickable**: `ClickEvent.runCommand("/minecicd diff <path>")`.
- Each path becomes **hoverable**: `HoverEvent.showText(...)` showing the change type
  and `+added / -removed` line counts.
- `diff remote` entries are **not** touched — they are incoming changes from
  `origin`, not staged, so a staged-diff drill-in is meaningless for them.

Paths from `GitUtils.getLocalChanges()` are already forward-slash, repo-relative, so
they round-trip straight back into the `runCommand` string with no massaging.

Computing `+/-` per file means one `DiffFormatter.toFileHeader(entry).toEditList()`
per entry. Above `STAT_FILECOUNT_CAP` (100) staged files, skip the counts and show
change-type only (hover text: "run `/minecicd diff <path>` for line counts") so a
big import does not stall the command for seconds.

### 1b. `/minecicd diff <path> [page]` — new subcommand form

Shows the actual unified diff for one file, **read from the index**, paginated
exactly like `/minecicd log <page>` already is (`BaseCommand.java` `log` case,
around lines 378–429): `pages = ceil(lines / LINES_PER_PAGE)`; `page > pages` →
error message; slice the page; header line + body lines + footer line; report
`{page}/{maxPage}`. Reuse `log`'s `messages.yml` conventions (`*-header` with
`{page}`/`{maxPage}`, `*-line`, `*-end`) — do not invent a new pagination style.

`subCommand` stays `"diff"` (it is still `args[0]`), so `args[1]` is one of
`local` | `remote` | `<a path>`.

---

## 2. CRITICAL: read from the INDEX, never the working tree

`git diff --cached` semantics. This is a hard correctness/security requirement, not
a preference.

**Why:** MineCICD's secret system uses git clean/smudge filters
(`GitSecret.configureGitSecretFiltering`). The **clean** filter runs at
`git add` time and writes the *scrubbed* blob (real secret → `{{identifier}}`) into
the index / object store. The **smudge** filter runs on checkout and writes the
*real* secret back into the working-tree file. So:

- The working-tree file on disk **still contains the real secret** at all times
  (smudge restored it). Reading and displaying working-tree content would dump real
  secrets straight into public chat.
- Only the **index blob** is scrubbed. That blob is also exactly what a commit will
  serialise and what `push` will send.

Therefore the viewer must diff **HEAD-tree → index (DirCache)** and read blob
content **from the object database**, never from disk.

Corollary already true elsewhere in the codebase: `getLocalChanges()`,
`getIncludedFiles()`, `add()`, `push()` all run `git.add().addFilepattern(".").call()`
first. The diff viewer must do the same **before** reading the DirCache, so the
clean filter has run and the index reflects "what push will commit". This means a
read-shaped command (`diff`) mutates the index — consistent with `diff local` /
`status` today, and the command handler already refuses to run while `busyLock` is
held (`BaseCommand.java:47`), so it cannot race a push. Flagged as concern (2) below.

**Undeclared secrets are still shown, by design.** If a file holds a sensitive
value that is *not* declared in `secrets.yml`, no filter is configured for it, so
`git add` stages it verbatim and the viewer shows the real value. That is the
feature working — you see the un-scrubbed value in the "what will be pushed" view
*before* pushing. It also motivates the permission split (section 6).

---

## 3. JGit feasibility findings

JGit is **5.13.3.202401111512-r** (`pom.xml`). Everything needed exists in that
line:

| Need | API (present in 5.13.3) |
|---|---|
| `git diff --cached` tree side | `GitUtils.prepareTreeParser(repo, repo.resolve("HEAD"))` — already exists, already returns `EmptyTreeIterator` when HEAD is `null` (fresh repo, no commits → every staged file is an ADD) |
| index side | `new org.eclipse.jgit.dircache.DirCacheIterator(repo.readDirCache())` |
| entry list | `DiffFormatter.scan(oldTreeParser, dirCacheIterator)` → `List<DiffEntry>` |
| unified diff text | `DiffFormatter.format(DiffEntry)` writes hunk text (`@@`, `+`, `-`, ` `) to the formatter's `OutputStream` |
| line-count stat | `DiffFormatter.toFileHeader(entry).toEditList()` → sum `getEndB()-getStartB()` (added) / `getEndA()-getStartA()` (removed) |
| rename handling | `DiffFormatter.setDetectRenames(true)` (matches `log`'s `changesBuilder`) |
| context lines | `DiffFormatter.setContext(int)` — leave at git default 3 |
| binary detect | `org.eclipse.jgit.diff.RawText.isBinary(byte[] raw)` (and `isBinary(byte[], int)`); feed the first `BINARY_SNIFF` bytes. `DiffFormatter.format` *also* refuses to byte-dump — it writes "Binary files differ" — so this is belt-and-suspenders, but we want the explicit "N bytes" message |
| size guard | `ObjectLoader loader = repo.open(id, Constants.OBJ_BLOB); loader.getBytes(BLOB_HARD_CAP)` throws `org.eclipse.jgit.errors.LargeObjectException` when the blob exceeds the cap — free guard against loading a multi-MB blob into memory. `loader.getSize()` gives the byte count for the message |

`getChangesBetween` (`GitUtils.java:272`) already constructs a repo-bound
`DiffFormatter` for tree→tree; the new code is the same machinery with a
`DirCacheIterator` as the new-side parser. Note the existing `getChangesBetween`
calls `diffFormatter.close()` *before* `scan()` — that happens to work for `scan`
(it opens its own walk) but `format()` after `close()` would fail. The new helper
must manage the `DiffFormatter` lifecycle properly: `format()` first, `close()`
last.

**Filters and the index side:** `DirCacheIterator` points at blob object-IDs that
were already written (post-clean-filter) by `git add`. `scan`/`format`/`toFileHeader`
read those blobs from the object DB as-is. The working tree is never opened. No
smudge, no leak. Confirmed this is genuine `git diff --cached` behaviour.

### Proposed placement

- `GitUtils.getStagedChanges(Git git) : List<DiffEntry>` — force-stage, then
  `scan(HEAD-tree, DirCacheIterator)`.
- `GitUtils.getStagedFileDiff(Git git, String path) : StagedFileDiff` — small result
  struct: `changeType`, `boolean binary`, `long newSize`/`oldSize`,
  `List<String> rawLines` (from `format(entry)`), `int added`/`removed`. Path
  normalised `\` → `/` and relativised if absolute, mirroring `add()`.
- `BaseCommand` `diff` case: branch on `local` | `remote` | path; the path branch
  does arg parsing + pagination.

---

## 4. Constants (all easily tunable)

| Constant | Value | Rationale |
|---|---|---|
| `LINES_PER_PAGE` | 20 | `log` uses 10; diff lines are denser but shorter |
| `DISPLAY_LINE_MAX` | **100** | chars shown in chat before the truncation marker — **owner decision: 100, not 160** |
| `HOVER_LINE_MAX` | 8000 | full line delivered via hover; longer → hover shows head + a note |
| `COPY_LINE_MAX` | 100000 | `ClickEvent.copyToClipboard` cap; longer → no copy, explicit "too large" marker |
| `BLOB_HARD_CAP` | 5 MB | refuse to `format()` a staged blob bigger than this ("file too large to diff in-game") |
| `BINARY_SNIFF` | 8192 | bytes fed to `RawText.isBinary` |
| `STAT_FILECOUNT_CAP` | 100 | above this, `diff local` hover omits `+/-` counts |

### Long-line handling (concern 4, detail)

- **Display**: truncate to `DISPLAY_LINE_MAX` with a marker line
  (`diff-file-truncated`).
- **Hover**: `HoverEvent.showText(Component.text(fullLine))`, capped at
  `HOVER_LINE_MAX`. The hover payload rides the chat packet, which on a server this
  new (`api-version 26.1`) is comfortably over 1 MB, so 8 KB is safe to deliver.
  The real limit is the **client tooltip renderer**: it wraps to viewport width and
  cannot scroll, so past a few hundred characters the hover is visually useless even
  though transmitted. So hover is the "quick glance" path only.
- **Copy**: `ClickEvent.copyToClipboard(fullLine)`, capped at `COPY_LINE_MAX`. The
  clipboard string is never rendered, so only packet size matters — this is the
  reliable full-fidelity path for long lines.
- **Beyond `COPY_LINE_MAX`**: show the truncated line + a marker telling the user
  the line exceeds in-game limits and to inspect on the host or split the file. A
  single >100 KB line in a tracked config is itself worth surfacing, so this is an
  acceptable hard stop rather than adding a side channel.

---

## 5. Drafted `messages.yml` keys

MiniMessage, following the `log-*` conventions. Green `+`, red `-`, gray context,
aqua hunk headers.

```yaml
diff-file-header:         "<gray>===== <green>Diff <gray>(<white>{path}<gray>) (<green>{page}<gray>/<green>{maxPage}<gray>) ====="
diff-file-line-hunk:      "<aqua>{content}"
diff-file-line-added:     "<green>+{content}"
diff-file-line-removed:   "<red>-{content}"
diff-file-line-context:   "<gray> {content}"
diff-file-line-nonewline: "<dark_gray>{content}"        # "\ No newline at end of file"
diff-file-end:            "<gray>===== <green>Page {page}<gray>/<green>{maxPage} <gray>====="
diff-file-truncated:      "<dark_gray>  ... line truncated - hover for full text, click to copy"
diff-file-binary:         "<gray>Binary file <white>{path}<gray> - <green>{bytes}<gray> bytes, not shown"
diff-file-too-large:      "<red>'{path}' is too large to diff in-game ({bytes} bytes)."
diff-file-no-changes:     "<green>No staged changes for this file."
diff-file-not-staged:     "<red>No staged changes for '{path}'. Stage it first with /{label} add, or check the path (see /{label} diff local)."
diff-local-hover:         "<gray>{type} <green>+{added} <red>-{removed}"
```

Also update `diff-usage`:

```yaml
diff-usage: "<red>Invalid arguments. Usage: /{label} diff \\<local / remote / \\<file path>> [page]"
```

Existing users whose on-disk `messages.yml` lacks these keys are fine:
`Messages.loadMessages()` (`Messages.java:147`) logs `Missing message key:` at
WARNING and falls back to the bundled value. No crash.

---

## 6. Escaping — reuse the `Messages.java` fix, do not reinvent it

Diff content is arbitrary user text and can contain `< > &`. This is the same bug
class already fixed for `{message}` / `{error}` in `Messages.java` (the
`ESCAPED_PLACEHOLDERS` set, `Messages.java:46`, applied in
`getMessage(String, boolean, Map)`).

**Approach:** route all diff content through templates via exactly two placeholder
names — `{content}` (a diff line's text) and `{path}` (file path in headers/errors)
— and add `"content"` and `"path"` to `Messages.ESCAPED_PLACEHOLDERS`. Neither name
is used by any existing message, so there is zero regression. The mechanism escapes
`<` → `\<`; `>` and `&` are inert in MiniMessage once `<` is escaped (see the
existing comment in `Messages.java` explaining why `>` needs no handling).

**The full-line hover/copy text bypasses templates entirely.** It is built in Java
as `Component.text(fullLine)` — literal text, never parsed by MiniMessage — so
`< > &` in it cannot inject regardless, and it needs no escaping. Colours/format for
displayed lines still come from `messages.yml` via `messageToComponent`; only the
`HoverEvent`/`ClickEvent` wrappers are attached programmatically on the parsed
`Component`. This is why `diff <path>` builds a `Component` tree (header + line
children + footer) and sends **one** `reply()`, rather than `log`'s
concatenate-string-then-parse-once approach — per-line events cannot ride a
pre-joined string. It still stays entirely within the existing `reply(Component)`
plumbing.

**Legacy `messages.yml` caveat:** if a user customised `messages.yml` with `&`
codes, `isLegacyTemplate` returns true for those keys and the `<`-escape is skipped
for `{content}` — identical pre-existing trade-off already accepted for
`{message}`/`{error}`. Not a regression. Concern (6) below.

---

## 7. Permission split — TAKE IT (owner decision)

- Keep `minecicd.diff` gating the subcommand as a whole. It already covers
  `local` / `remote` in both `BaseCommand.java:36` and `BaseCommandTabCompleter`,
  no change needed there.
- **Additionally** check `minecicd.diff.content` for the `<path>` form only.

**Reasoning:**

- Every in-game output today is metadata — paths, counts, commit messages. This is
  the first feature to render **file contents** into chat.
- Staged content includes config values that are not secret-scrubbed (DB hosts,
  ports, internal IPs, admin usernames, API endpoints).
- A server may reasonably want to let trusted-but-not-admin users run
  `diff local` / `diff remote` to see *what* changed without reading *the
  contents*.

**Mechanism:** the plugin registers **no** permissions in `plugin.yml` and relies
on "undefined permission ⇒ op-only". So `minecicd.diff.content` inherits that
default automatically — op-only, explicitly grantable, no `permissions:` block
needed. If a `permissions:` block is ever added, register `minecicd.diff.content`
with `default: op`.

Tab completer: `BaseCommandTabCompleter` `diff` case should still gate on
`minecicd.diff`; optionally add staged paths (from `getLocalChanges()`) as arg-2
suggestions and page numbers as arg-3 (mirrors the `log` completer). These are
suggestions only — the real gate on showing content is the `minecicd.diff.content`
check in `BaseCommand`.

---

## 8. Six flagged concerns (full list)

1. **Pattern divergence from `log`.** `log` builds one string then one
   `messageToComponent`. Hover/click cannot ride a pre-joined string, so
   `diff <path>` builds a `Component` tree (header + line children + footer) and
   sends one `reply()`. Still within the existing `reply(Component)` plumbing and
   `messages.yml` still drives all colour — but it is not a byte-for-byte copy of
   the `log` approach. Judged unavoidable and fine.

2. **`diff <path>` mutates the index.** It runs `git add .` first (like
   `diff local` / `status` / `push` already do) so the clean filter produces the
   scrubbed blobs we read. A "diff" that stages is mildly surprising, but it is the
   existing repo-wide convention and is required for the secret-safety guarantee.
   The command handler refuses to run while `busyLock` is held
   (`BaseCommand.java:47`), so it cannot race a push. Keep it lock-free like
   `getLocalChanges()` is today. Named so it is a conscious choice.

3. **Non-secret config content is shown.** The viewer shows index content = exactly
   what `push` will send. Values not declared in `secrets.yml` appear verbatim.
   That is the feature working as intended (you see an undeclared secret before it
   leaks) — and it is why the permission split exists (section 7).

4. **Hover is unreliable for pathological long lines; `copyToClipboard` is the real
   answer.** See section 4 "Long-line handling". Hover capped 8 KB (delivered fine,
   but the client tooltip renderer makes it visually useless past a few hundred
   chars); `copyToClipboard` capped 100 KB is the reliable path; beyond 100 KB, a
   hard-stop marker.

5. **Arg-parsing ambiguity.** `/minecicd diff <path> [page]`: if the **last** arg
   parses as a positive integer it is the page, otherwise page 1. Add a 3-arg
   `joinPathArg(args, from, to)` overload (the current 2-arg delegates to it), keep
   the quote-stripping. Consequence: a file literally named `3`, or a path with
   trailing spaces, needs quoting — `/minecicd diff "3"`, `/minecicd diff "my file 2"`
   — identical to the rule `add` / `remove` already impose via `joinPathArg`.

6. **Legacy `messages.yml`.** A user who customised `messages.yml` with `&` codes
   gets no `<`-escape on `{content}` for the keys they overrode — same pre-existing
   trade-off already applied to `{message}` / `{error}`. Not a regression, but note
   it.

---

## 9. Decisions recorded

- **Permission split:** take it. `minecicd.diff` for `local`/`remote`;
  `minecicd.diff.content` for `diff <path>`. Op-only by default under the current
  no-`permissions:`-block model.
- **`diff local` consolidation:** take it. Build one `Component` (header + enriched
  per-file lines + footer) and send a single `reply()`, instead of one `reply()`
  per file. Each file line carries its own `runCommand` + `showText`.
- **`DISPLAY_LINE_MAX`:** 100, not 160.

All other constants in section 4 stand as proposed unless revisited.

---

## 10. Related future work

**`/minecicd secrets verify`** — a dedicated command that, for every file declared
in `secrets.yml`, force-stages, reads the index blob, and confirms each declared
real secret value does **not** appear in the staged content and each
`{{identifier}}` placeholder **does**. Reports per-file PASS/FAIL in chat. This is
the "did my scrubbing work" question answered directly, without the user having to
read a diff and eyeball it — complementary to this diff viewer, and it could reuse
`getStagedFileDiff` / the index-blob-reading helper built here. Would want the same
`minecicd.diff.content`-style permission consideration since a FAIL message
necessarily quotes or points at the leaked value's location.