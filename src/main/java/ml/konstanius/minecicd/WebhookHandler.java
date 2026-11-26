package ml.konstanius.minecicd;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.revwalk.RevCommit;
import org.json.JSONObject;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

import static ml.konstanius.minecicd.MineCICD.log;

public class WebhookHandler implements HttpHandler {
    @Override
    public void handle(HttpExchange t) throws IOException {
        try (final Git git = Git.open(new File("."))) {
            log("Received webhook trigger", Level.INFO);
            byte[] body = t.getRequestBody().readNBytes(512001);
            if (body.length > 512000) {
                t.sendResponseHeaders(400, -1);
                t.close();
                log("Webhook failed to run due to invalid contents", Level.SEVERE);
                return;
            }

            String secret = Config.getString("webhooks.secret");
            if (secret != null && !secret.isEmpty() && !signatureValid(body, t.getRequestHeaders().getFirst("X-Hub-Signature-256"), secret)) {
                t.sendResponseHeaders(401, -1);
                t.close();
                log("Webhook rejected: missing or wrong X-Hub-Signature-256 (check webhooks.secret)", Level.WARNING);
                return;
            }

            String response = "Response";
            t.sendResponseHeaders(200, response.length());
            OutputStream os = t.getResponseBody();
            os.write(response.getBytes());
            os.close();

            JSONObject json = new JSONObject(new String(body, StandardCharsets.UTF_8));

            String branch = git.getRepository().getBranch();
            if (!json.getString("ref").equals("refs/heads/" + branch)) {
                log("Webhook received for branch " + json.getString("ref") + " but expected refs/heads/" + branch, Level.INFO);
                return;
            }

            FoliaScheduler.runAsync(() -> {
                while (!MineCICD.busyLock.compareAndSet(false, true)) {
                    try {
                        Thread.sleep(100);
                    } catch (InterruptedException e) {
                        MineCICD.logError(e);
                    }
                }

                String bar = MineCICD.addBar(Messages.getRichMessage("bossbar-webhook-trigger", true), BossBar.Color.BLUE, BossBar.Overlay.PROGRESS);
                try {
                    String oldHead = GitUtils.getCurrentRevision();
                    boolean updated = GitUtils.pull();
                    if (!updated) {
                        MineCICD.changeBar(bar, Messages.getRichMessage("bossbar-webhook-no-changes", true), BossBar.Color.GREEN, BossBar.Overlay.PROGRESS);
                        MineCICD.removeBar(bar, Config.getInt("bossbar.duration"));
                        return;
                    }
                    String newHead = GitUtils.getCurrentRevision();

                    boolean allowIndividualReload = Config.getBoolean("webhooks.allow-individual-reload");
                    boolean allowGlobalReload = Config.getBoolean("webhooks.allow-global-reload");
                    boolean allowRestart = Config.getBoolean("webhooks.allow-restart");
                    boolean allowScripts = Config.getBoolean("webhooks.allow-scripts");

                    ObjectId oldHeadId = git.getRepository().resolve(oldHead);
                    ObjectId newHeadId = git.getRepository().resolve(newHead);

                    // Every commit this pull brought in, oldest first - not just the newest (or a merge commit).
                    ArrayList<String> lines = new ArrayList<>();
                    Iterable<RevCommit> newCommits = oldHeadId == null
                            ? git.log().setMaxCount(1).call()
                            : git.log().addRange(oldHeadId, newHeadId).call();
                    for (RevCommit c : newCommits) {
                        lines.addAll(0, Arrays.asList(c.getFullMessage().split("\n")));
                    }
                    ArrayList<String> individualReload = new ArrayList<>();
                    ArrayList<String> commands = new ArrayList<>();
                    ArrayList<String> scripts = new ArrayList<>();
                    boolean globalReload = false;
                    boolean restart = false;
                    for (String line : lines) {
                        if (line.startsWith("CICD")) {
                            String command = line.substring(4).trim();
                            if (command.startsWith("reload") && allowIndividualReload) {
                                String plugin = command.substring(7).trim();
                                individualReload.add(plugin);
                            } else if (command.equals("global-reload")) {
                                globalReload = allowGlobalReload;
                            } else if (command.equals("restart")) {
                                restart = allowRestart;
                            } else if (command.startsWith("run")) {
                                String cmd = command.substring(4).trim();
                                commands.add(cmd);
                            } else if (command.startsWith("script")) {
                                String script = command.substring(7).trim();
                                scripts.add(script);
                            } else {
                                log("Unknown command in CICD commit message " + command, Level.WARNING);
                            }
                        }
                    }

                    RevCommit latest = git.log().setMaxCount(1).call().iterator().next();
                    PersonIdent author = latest.getAuthorIdent();
                    String name = author.getName();
                    Date cal = author.getWhen();

                    List<DiffEntry> diffs = GitUtils.getChangesBetween(git, oldHeadId, newHeadId);

                    StringBuilder changesBuilder = new StringBuilder();
                    for (DiffEntry diff : diffs) {
                        DiffEntry.ChangeType type = diff.getChangeType();
                        switch (type) {
                            case ADD:
                                changesBuilder.append("<green>+ ").append(diff.getNewPath()).append("\n");
                                break;
                            case DELETE:
                                changesBuilder.append("<red>- ").append(diff.getOldPath()).append("\n");
                                break;
                            case MODIFY:
                                changesBuilder.append("<aqua># ").append(diff.getNewPath()).append("\n");
                                break;
                            case COPY:
                            case RENAME:
                                changesBuilder.append("<aqua># ").append(diff.getOldPath()).append(" <gray>→ <aqua>").append(diff.getNewPath()).append("\n");
                                break;
                        }
                    }
                    String changes = changesBuilder.toString();
                    if (changes.isEmpty()) {
                        changes = "<gray>No changes";
                    } else {
                        changes = changes.substring(0, changes.length() - 1);
                    }

                    String commitMsg = latest.getFullMessage().trim();
                    if (commitMsg.endsWith("\n")) {
                        commitMsg = commitMsg.substring(0, commitMsg.length() - 1);
                    }

                    String finalCommitMsg = commitMsg;
                    String finalChanges = changes;
                    String rawMsg = Messages.getMessage("webhook-event", false, new HashMap<String, String>() {{
                        put("author", name);
                        put("date", new java.text.SimpleDateFormat("dd.MM.yyyy HH:mm:ss").format(cal));
                        put("message", finalCommitMsg);
                        put("changes", finalChanges);
                    }});

                    Component component = Messages.messageToComponent(rawMsg, Messages.isLegacyTemplate("webhook-event", false));

                    for (Player p : Bukkit.getOnlinePlayers()) {
                        if (p.hasPermission("minecicd.notify")) {
                            FoliaScheduler.runForPlayer(p, player -> {
                                try {
                                    player.sendMessage(component);
                                } catch (Exception e) {
                                    MineCICD.logError(e);
                                }
                            });
                        }
                    }

                    if (Config.getBoolean("webhooks.allow-commands")) {
                        for (String cmd : commands) {
                            try {
                                FoliaScheduler.runGlobal(() -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd));
                            } catch (Exception e) {
                                MineCICD.logError(e);
                            }
                        }
                    }

                    if (allowScripts) {
                        for (String script : scripts) {
                            try {
                            Script.run(script);
                            } catch (Exception e) {
                                MineCICD.logError(e);
                            }
                        }
                    }

                    if (!individualReload.isEmpty()) {
                        for (String plugin : individualReload) {
                            Plugin pl = null;

                            for (Plugin p : Bukkit.getPluginManager().getPlugins()) {
                                if (p.getName().equalsIgnoreCase(plugin)) {
                                    pl = p;
                                    break;
                                }
                            }

                            if (pl == null) {
                                for (Plugin p : Bukkit.getPluginManager().getPlugins()) {
                                    if (p.getName().toLowerCase().startsWith(plugin.toLowerCase())) {
                                        pl = p;
                                        break;
                                    }
                                }

                                if (pl == null) {
                                    log("Could not find plugin " + plugin + " to reload", Level.SEVERE);
                                    continue;
                                }
                            }

                            try {
                                FoliaScheduler.callGlobal(() -> {
                                    String pluginStripped = plugin;
                                    // up until first "-" or " " or "." or "_"
                                    int index = pluginStripped.indexOf("-");
                                    if (index == -1) index = pluginStripped.indexOf(" ");
                                    if (index == -1) index = pluginStripped.indexOf("_");
                                    if (index == -1) index = pluginStripped.indexOf(".");
                                    if (index != -1) {
                                        pluginStripped = pluginStripped.substring(0, index);
                                    }

                                    String command = "plugman unload " + pluginStripped;
                                    try {
                                        MineCICD.plugin.getServer().dispatchCommand(MineCICD.plugin.getServer().getConsoleSender(), command);
                                    } catch (Exception e) {
                                        MineCICD.log("Failed to unload plugin " + pluginStripped, Level.SEVERE);
                                        MineCICD.logError(e);
                                    }

                                    try {
                                        Thread.sleep(50);
                                    } catch (InterruptedException e) {
                                        MineCICD.logError(e);
                                    }

                                    command = "plugman load " + pluginStripped;
                                    try {
                                        MineCICD.plugin.getServer().dispatchCommand(MineCICD.plugin.getServer().getConsoleSender(), command);
                                    } catch (Exception e) {
                                        MineCICD.log("Failed to load plugin " + pluginStripped, Level.SEVERE);
                                        MineCICD.logError(e);
                                    }
                                    return null;
                                }).get(30, TimeUnit.SECONDS);
                            } catch (Exception e) {
                                MineCICD.logError(e);
                            }
                        }
                    }

                    if (restart) {
                        FoliaScheduler.runGlobal(Bukkit::shutdown);
                    } else if (globalReload) {
                        FoliaScheduler.runGlobal(Bukkit::reload);
                    }

                    MineCICD.changeBar(bar, Messages.getRichMessage("bossbar-webhook-success", true), BossBar.Color.GREEN, BossBar.Overlay.PROGRESS);
                    MineCICD.removeBar(bar, Config.getInt("bossbar.duration"));
                } catch (Exception e) {
                    MineCICD.logError(e);
                    MineCICD.changeBar(bar, Messages.getRichMessage("bossbar-webhook-failed", true), BossBar.Color.RED, BossBar.Overlay.NOTCHED_12);
                    MineCICD.removeBar(bar, Config.getInt("bossbar.duration"));
                } finally {
                    MineCICD.busyLock.set(false);
                }
            });
        }
    }

    /** GitHub-style check: header must be "sha256=" + hex HMAC-SHA256 of the raw body, keyed with the secret. */
    static boolean signatureValid(byte[] body, String header, String secret) {
        if (header == null) return false;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String expected = "sha256=" + HexFormat.of().formatHex(mac.doFinal(body));
            return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), header.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
