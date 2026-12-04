# MineCICD

**Version control and CI/CD for Minecraft servers and networks.** Track your
server's configuration in Git, review and roll back changes, and have commits
applied to the running server automatically.

> This is a fork of [**Konstanius/MineCICD**](https://github.com/Konstanius/MineCICD)
> by Konstantin Dubnack. It ports the plugin to modern Paper and the Folia-family
> threading model. It fixes major bugs and adds new features. See [CHANGELOG.md](CHANGELOG.md)
> and [Credits](#credits).

---

## What it is, and who it's for

MineCICD makes your Git repository the source of truth for a Minecraft server's
setup — plugin configs, `server.properties`, permissions files, scripts, whatever
you choose to track. The Git repository root *is* the server root.

- **Server owners / admins** get versioned config: every change is a commit, so you
  can see what changed, when, and by whom, and revert or roll back to any point in
  time.
- **Plugin developers** can edit files in their own IDE on their own machine, push,
  and have the server pull and apply the change — optionally running commands,
  reloads, restarts, or scripts defined in the commit message.
- **Networks** can point many servers at one repository (or a branch per server
  role) and keep plugins and configuration in sync across all of them at once.

**Do not track** world data, player data, or anything the server rewrites at
runtime — that will cause constant conflicts. Track setup and configuration only.

---

## Requirements

| | |
|---|---|
| **Java** | 25 or newer |
| **Server** | Paper **26.1.2+**, or a Folia-family server (Folia 26.1.2+, CanvasMC). Spigot is **not** supported. |
| **Git** | A remote repository and credentials. For GitHub, a [Personal Access Token](https://github.com/settings/tokens) with full `repo` scope, used as both username and password. |
| **Optional** | [PlugManX](https://www.spigotmc.org/resources/plugmanx.88135/), only if you enable experimental jar tracking. |

---

## Installation

1. Download the latest release jar and drop it in `plugins/`.
2. Start (or restart) the server once so MineCICD generates its files.
3. Fill in `plugins/MineCICD/config.yml` — at minimum `git.repo`, `git.user`,
   `git.pass`, and `git.branch` (see [Configuration reference](#configuration-reference)).
4. `/minecicd reload`
5. `/minecicd pull` — this initialises the local repository against your remote.

---

## Getting started

### 1. Create the repository

Create an empty Git repository with your provider (e.g.
<https://github.com/new>). For GitHub, generate a Personal Access Token with full
`repo` permissions and set **both** `git.user` and `git.pass` to that token in
`config.yml`. Other providers may accept a real username/password pair.

Pick a branch in `git.branch` (default `master`). Use different branches for
production / staging / test servers — branch selection drives pushing, pulling, and
webhook handling.

### 2. First pull

```
/minecicd reload
/minecicd pull
```

On the first run against an empty or fresh remote, MineCICD initialises the
repository in your server root, writes a `.gitignore` (everything is ignored by
default — you opt files in), makes an initial commit, and pushes it.

### 3. Add files to tracking

```
/minecicd add plugins/MyPlugin/config.yml
/minecicd add "plugins/Some Plugin/"          # trailing slash = directory; quote paths with spaces
```

`add` un-ignores the path in `.gitignore` and — by default — commits and pushes it
immediately. To stage many files as **one** commit instead, set
`auto-commit: false` first (see [Reviewing changes before pushing](#reviewing-changes-before-pushing-auto-commit)).

**What to track:** plugin folders, server configuration files, permission files,
scripts — anything that defines how the server is set up.
**What never to track:** `world*/`, player data, logs, caches, databases. Tracking
dynamic data guarantees merge conflicts.

### 4. The day-to-day loop

```
/minecicd pull                      # apply changes from the remote
/minecicd push <commit message>     # send local changes to the remote
/minecicd status                    # branch, webhook, and pending-change summary
/minecicd log <page>                # browse history
/minecicd diff local | remote       # list local (uncommitted) or incoming (unpulled) changes
/minecicd diff local <file> [page]  # line-by-line diff of one file (secrets masked)
```

### 5. Instant sync (webhooks)

Have the remote notify the server on every push so you don't need to run
`/minecicd pull` by hand:

1. Repo settings → Webhooks → Add webhook.
   - Payload URL: `http://<your server ip>:8080/minecicd`
     (port and path are configurable under `webhooks` in `config.yml`).
   - Content type: `application/json`.
   - Secret: a long random string; put the same value in `webhooks.secret` in
     `config.yml`. Requests without a valid signature are then rejected.
   - Trigger: **push events** only.
2. Done. Commits now apply automatically, and you can use commit actions.

#### Commit actions

Lines in a commit message can instruct the server what to do after the commit is
applied. Order is top to bottom for commands and scripts; only one of
restart / global-reload / plugin-reload runs.

```
<your normal commit message>
CICD restart                       # stops the server (start relies on your host's restart script)
CICD global-reload                 # reload the whole server
CICD reload <plugin-name>          # reload one plugin (repeatable; requires PlugManX)
CICD run <command>                 # run a console command (repeatable)
CICD script <script-name>          # run a script from plugins/MineCICD/scripts (repeatable)
```

Each capability can be disabled in `config.yml` under `webhooks`; disabling the
risky ones is recommended on production servers.

---

## Commands

All are subcommands of `/minecicd` (aliases: `/mcicd`, `/cicd`, `/git`, `/minegit`).

| Command | Description |
|---|---|
| `/minecicd pull [force]` | Pull the latest changes from the remote, or set up the local repository on first run. `force` overwrites local changes. |
| `/minecicd push <commit message>` | Commit all pending local changes and push them. |
| `/minecicd add <file / 'directory/'>` | Start tracking a file or directory. Trailing slash = directory. |
| `/minecicd remove <file / 'directory/'>` | Stop tracking a file or directory. |
| `/minecicd diff <local / remote> [file] [page]` | List local uncommitted changes, or changes on the remote branch not yet pulled. With a file, shows its line-by-line diff, 15 lines per page, with clickable page buttons and secrets shown as their placeholders, highlighted in light purple. The file tab-completes after running the listing once. |
| `/minecicd log <page / commit hash / link>` | Browse commit history, or show one commit's details and changed files. |
| `/minecicd status` | Show branch, remote, webhook listener status and address, and local/remote pending-change counts. |
| `/minecicd reset <commit hash / link>` | Restore every tracked file to how it was at a commit, as a new commit that is pushed. History is kept. |
| `/minecicd revert <commit hash / link>` | Create a commit that undoes a specific commit's changes. |
| `/minecicd rollback <dd.MM.yyyy HH:mm:ss>` | Same as `reset`, using the last commit before the given time. |
| `/minecicd script <script name>` | Run a script from `plugins/MineCICD/scripts`. |
| `/minecicd resolve <merge-abort / repo-reset / reset-local-changes>` | Recover from a bad state: abort an in-progress merge, wipe and re-clone the repo, or discard local changes. |
| `/minecicd reload` | Reload `config.yml`, `messages.yml`, the secrets filter config, and the webhook listener. |
| `/minecicd help` | Command list. |

---

## Permissions

| Node | Grants |
|---|---|
| `minecicd.<subcommand>` | Use that subcommand, e.g. `minecicd.pull`, `minecicd.push`, `minecicd.add`, `minecicd.diff`. |
| `minecicd.notify` | Receive the boss bar and chat notifications MineCICD emits when actions run (also used to decide who a webhook notifies). |

No `permissions:` block is registered, so every node defaults to operators only
until you grant it explicitly through your permissions plugin.

---

## Configuration reference

`plugins/MineCICD/config.yml`:

```yaml
git:
  user: ""            # username or token
  pass: ""            # password or token (for a token, set user and pass to the same value)
  repo: ""            # repository URL
  branch: "master"    # branch this server tracks; drives push, pull, and webhooks

# Experimental: unload/reload plugin jars when their files change.
# Requires PlugManX. Will break library/core plugins. Also remove "*.jar" from
# the server-root .gitignore to actually track jars.
experimental-jar-loading: true

# true  (default): /minecicd add and /minecicd remove edit .gitignore, then commit
#                  and push in one step (historical behaviour).
# false          : those commands only stage the change (edit .gitignore + update
#                  the Git index) and stop. Nothing is committed or pushed until
#                  you run /minecicd push. Lets you import a whole server as one
#                  clean commit and inspect exactly what will be pushed first.
auto-commit: true

bossbar:
  enabled: true       # show a boss bar for in-progress actions
  duration: 100       # how long the result stays visible, in ticks (20 = 1s)

webhooks:
  port: 8080          # listener port; 0 disables the webhook listener
  path: "minecicd"    # listener path -> http://<ip>:<port>/<path>
  secret: ""          # same value as the GitHub webhook "Secret"; empty = no signature check

  # What a webhook commit is allowed to trigger. Tighten these on production.
  allow-commands: true
  allow-scripts: true
  allow-individual-reload: true
  allow-global-reload: false
  allow-restart: true

version: 20203         # config schema version - do not edit
```

An existing `config.yml` from an older build that lacks `auto-commit` keeps the
default (`true`); the value is written into the file on the next start. The same
goes for `webhooks.secret` (written empty, meaning no signature check).

### File filtering

Filtering is done entirely through the `.gitignore` in your server root, not the
config. MineCICD's default `.gitignore` ignores everything and opts specific paths
back in as you `add` them. Edit it directly for bulk rules — see
<https://git-scm.com/docs/gitignore>.

---

## Secrets

Secrets keep sensitive values (passwords, API keys, licence keys) **out of the
repository** while leaving the real values in place on the server. They work
through Git clean/smudge filters: the value stored in Git is a placeholder, and the
real value is substituted back into the file on disk.

### 1. Declare them in `secrets.yml`

`secrets.yml` lives in the server root and is itself never tracked. MineCICD also writes
`secrets.template.yml` next to it: the same blocks with every value blank. The template
*is* tracked, so a fresh clone knows which secrets it needs. Any secret in the template
that is missing from `secrets.yml` is added there with an empty value and a warning in
the log; fill it in and `/minecicd reload`. Existing repos need `!/secrets.template.yml`
added to their `.gitignore` once.

```yaml
# One numbered block per file. The number is just a unique label.
1:
  file: "plugins/example-plugin-1/config.yml"
  # key  = the placeholder that appears in the repo, written as {{key}} in the file
  # value = the real secret, present only on disk
  database_password: "password123"
  database_username: "John.Doe"
2:
  file: "plugins/example-plugin-2/config.yml"
  license_key: "K7NPQ-2RXHM-9CWD4-YT6LB"
```

Secrets and identifiers may contain any character, including quotes, slashes, and
newlines.

### 2. Reload **before** staging

```
/minecicd reload
```

`reload` regenerates the filter configuration (`.gitattributes` and
`.git/config`). Do this **before** you `add` or stage any file the secret applies
to — otherwise the file is staged with its real value.

### 3. Verify before you push

The scrubbing happens when a file is **staged** (`git add`), not when it is
committed. The scrubbed content lives only in the Git index; check it there before
pushing:

```
git show :plugins/example-plugin-1/config.yml     # shows the STAGED blob
```

This should show `{{database_password}}`, not the real password. Also useful:

```
git diff --cached -- plugins/example-plugin-1/config.yml
git check-attr filter -- plugins/example-plugin-1/config.yml   # expect: filter: <path>
```

> **The working-tree file still contains the real secret.** That is correct — the
> smudge filter restores it so the plugin keeps working. Never judge scrubbing by
> opening the file on disk; only the staged/committed blob is scrubbed. If your
> host gives you no shell, use `auto-commit: false` and the workflow below so you
> can stage and inspect before anything is pushed.

### 4. Re-stage after changing `secrets.yml`

`/minecicd reload` updates the filter config but does **not** re-run the filter over
files already in the Git index. After editing `secrets.yml`:

```
git add --renormalize .        # or re-run /minecicd add <path> for the affected files
```

Skipping this leaves the stale, unscrubbed blob staged — **this is the most common
way a secret leaks.**

### How the filter works

MineCICD does a literal, non-regex string substitution inside the plugin (through
JGit's built-in filter hook), so it works on any OS and CPU, and no character in a
secret can break it. For running plain `git` against the server directory, x86-64
Linux and Windows binaries are also copied to `plugins/MineCICD/tools/`; on other
platforms, plain `git` add/checkout of secret files fails rather than leak, so use the
MineCICD commands.

---

## Reviewing changes before pushing (`auto-commit`)

By default `/minecicd add` and `/minecicd remove` commit and push in one step. Set
`auto-commit: false` to make them **stage only**, so you can bundle a large import
into a single commit and verify secret scrubbing first.

Recommended bulk-import workflow:

1. Declare every secret-bearing file in `secrets.yml`, then `/minecicd reload`
   **before** adding anything.
2. Set `auto-commit: false`, then `/minecicd reload`.
3. `/minecicd add <path>` for each file or directory. Each command stages (and
   scrubs) but does not commit or push.
4. `/minecicd diff local` — lists every path that will be committed.
5. For each secret-bearing file, confirm the staged blob is scrubbed:
   `git show :<path>` shows `{{placeholder}}`, not the real value.
6. If something is wrong: fix `secrets.yml`, `/minecicd reload`, then re-stage with
   `git add --renormalize .` (or re-run `/minecicd add <path>`).
7. `/minecicd push <commit message>` — one commit, one push.

---

## Scripts

Scripts are ordered sequences of Minecraft commands and shell commands, stored as
`plugins/MineCICD/scripts/<name>.sh`. Run them with `/minecicd script <name>` or a
`CICD script <name>` line in a commit message. See the generated
`example_script.sh` for the syntax.

---

## Experimental: tracking plugin jars

Disabled by default and prone to file-lock issues. To try it:

1. Remove the `*.jar` line from the server-root `.gitignore`.
2. Install [PlugManX](https://www.spigotmc.org/resources/plugmanx.88135/).
3. Set `experimental-jar-loading: true` and `/minecicd reload`.

MineCICD will then unload/load plugins whose jars are added, changed, or removed by
a pull. Expect problems with library and core plugins.

---

## `messages.yml` authoring format

`messages.yml` is authored in [MiniMessage](https://docs.advntr.dev/minimessage/format.html)
tags (`<gray>`, `<green>`, …). `{placeholder}` tokens are substituted before
parsing — leave them as written. An existing `messages.yml` that still uses legacy
`&` colour codes keeps working unchanged through an automatic fallback; you do not
need to migrate it.

---

## Upgrading

- **From this fork's earlier internal builds:** just replace the jar. The config
  migrates itself (schema `20202` adds `auto-commit`).
- **From upstream MineCICD 1.x:** upstream's 1.x → 2.0 upgrade reset the plugin
  config (no server files affected). Push your server's changes first, save your
  token, install, re-enter `git.*` settings, and `/minecicd pull`.

---

## Credits

MineCICD was created by **Konstantin Dubnack (Konstanius)** —
<https://github.com/Konstanius/MineCICD>. All original design and the entire 1.x /
2.x implementation are his. This fork keeps his authorship and licence; see
[LICENSE](LICENSE) and [CHANGELOG.md](CHANGELOG.md).