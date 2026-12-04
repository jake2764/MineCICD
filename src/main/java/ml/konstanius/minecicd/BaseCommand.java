package ml.konstanius.minecicd;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.revwalk.RevCommit;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.*;

import static ml.konstanius.minecicd.Messages.*;
import static ml.konstanius.minecicd.MineCICD.busyLock;
import static ml.konstanius.minecicd.MineCICD.plugin;

public class BaseCommand implements CommandExecutor {
    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String subCommand;
        if (args.length == 0) {
            subCommand = "help";
        } else {
            subCommand = args[0].toLowerCase(Locale.getDefault());
        }

        if (!sender.hasPermission("minecicd." + subCommand)) {
            sender.sendMessage(getRichMessage("no-permission", true, new HashMap<String, String>() {{
                put("label", label);
            }}));
            return true;
        }

        if (sender instanceof Player) {
            ((Player) sender).closeInventory();
        }

        // Take the lock here, not just check it: GitUtils/Script calls below then run as nested holders,
        // and a webhook arriving mid-command waits instead of running a second git operation alongside.
        if (!busyLock.compareAndSet(false, true)) {
            sender.sendMessage(getRichMessage("busy", true));
            return true;
        }

        Runnable task = () -> {
            switch (subCommand) {
                case "add": {
                    if (args.length < 2) {
                        reply(sender, getRichMessage("add-usage", true, new HashMap<String, String>() {{
                            put("label", label);
                        }}));
                        return;
                    }

                    String child = joinPathArg(args, 1);
                    File root = new File(new File(".").getAbsolutePath());
                    String[] children = child.split("[/\\\\]");

                    File current = root;
                    for (String c : children) {
                        File next = new File(current, c);
                        if (!next.exists()) {
                            reply(sender, getRichMessage("add-failed", true, new HashMap<String, String>() {{
                                put("error", "Target path does not exist");
                            }}));
                            return;
                        }
                        current = next;
                    }

                    if (child.endsWith("/") || child.endsWith("\\")) {
                        if (!current.isDirectory()) {
                            reply(sender, getRichMessage("add-failed", true, new HashMap<String, String>() {{
                                put("error", "Target path is not a directory");
                            }}));
                            return;
                        }
                    } else {
                        if (current.isDirectory()) {
                            reply(sender, getRichMessage("add-failed", true, new HashMap<String, String>() {{
                                put("error", "Target path is a directory");
                            }}));
                            return;
                        }
                    }

                    int addedAmount;
                    try {
                        String author;
                        if (sender instanceof Player) {
                            author = sender.getName();
                        } else {
                            author = "Server Console";
                        }
                        addedAmount = GitUtils.add(current, author);
                    } catch (Exception e) {
                        MineCICD.logError(e);
                        reply(sender, getRichMessage("add-failed", true, new HashMap<String, String>() {{
                            put("error", e.getMessage());
                        }}));
                        return;
                    }

                    String addKey = Config.getBoolean("auto-commit") ? "add-success" : "add-staged-success";
                    reply(sender, getRichMessage(addKey, true, new HashMap<String, String>() {{
                        put("amount", String.valueOf(addedAmount));
                        put("label", label);
                    }}));
                    break;
                }
                case "remove": {
                    if (args.length < 2) {
                        reply(sender, getRichMessage("remove-usage", true, new HashMap<String, String>() {{
                            put("label", label);
                        }}));
                        return;
                    }

                    String child = joinPathArg(args, 1);
                    File root = new File(".");
                    String[] children = child.split("[/\\\\]");

                    File current = root;
                    for (String c : children) {
                        File next = new File(current, c);
                        if (!next.exists()) {
                            reply(sender, getRichMessage("remove-failed", true, new HashMap<String, String>() {{
                                put("error", "Target path does not exist");
                            }}));
                            return;
                        }
                        current = next;
                    }

                    if (child.endsWith("/") || child.endsWith("\\")) {
                        if (!current.isDirectory()) {
                            reply(sender, getRichMessage("remove-failed", true, new HashMap<String, String>() {{
                                put("error", "Target path is not a directory");
                            }}));
                            return;
                        }
                    } else {
                        if (current.isDirectory()) {
                            reply(sender, getRichMessage("remove-failed", true, new HashMap<String, String>() {{
                                put("error", "Target path is a directory");
                            }}));
                            return;
                        }
                    }

                    int removedAmount;
                    try {
                        String author;
                        if (sender instanceof Player) {
                            author = sender.getName();
                        } else {
                            author = "Server Console";
                        }
                        removedAmount = GitUtils.remove(current, author);
                    } catch (Exception e) {
                        MineCICD.logError(e);
                        reply(sender, getRichMessage("remove-failed", true, new HashMap<String, String>() {{
                            put("error", e.getMessage());
                        }}));
                        return;
                    }

                    String removeKey = Config.getBoolean("auto-commit") ? "remove-success" : "remove-staged-success";
                    reply(sender, getRichMessage(removeKey, true, new HashMap<String, String>() {{
                        put("amount", String.valueOf(removedAmount));
                        put("label", label);
                    }}));
                    break;
                }
                case "pull": {
                    if (args.length != 1 && args.length != 2) {
                        reply(sender, getRichMessage("pull-usage", true, new HashMap<String, String>() {{
                            put("label", label);
                        }}));
                        return;
                    }

                    boolean forceOverwriteChanges = false;
                    if (args.length == 2 && args[1].equalsIgnoreCase("force")) {
                        forceOverwriteChanges = true;
                    } else if (args.length == 2) {
                        reply(sender, getRichMessage("pull-usage", true, new HashMap<String, String>() {{
                            put("label", label);
                        }}));
                        return;
                    }

                    if (!GitUtils.getLocalChanges().isEmpty() && !forceOverwriteChanges) {
                        String bar = MineCICD.addBar(getRichMessage("bossbar-pull-aborted-changes", true), BossBar.Color.YELLOW, BossBar.Overlay.NOTCHED_12);
                        MineCICD.removeBar(bar, Config.getInt("bossbar.duration"));
                        reply(sender, getRichMessage("pull-aborted", true, new HashMap<String, String>() {{
                            put("label", label);
                        }}));
                        for (String change : GitUtils.getLocalChanges()) {
                            reply(sender, getRichMessage("pull-change", false, new HashMap<String, String>() {{
                                put("change", change);
                            }}));
                        }
                        return;
                    }

                    boolean pulled;
                    try {
                        pulled = GitUtils.pull();
                    } catch (Exception e) {
                        MineCICD.logError(e);
                        reply(sender, getRichMessage("pull-failed", true, new HashMap<String, String>() {{
                            put("error", e.getMessage());
                        }}));
                        return;
                    }

                    if (pulled) {
                        reply(sender, getRichMessage("pull-success", true));
                    } else {
                        reply(sender, getRichMessage("pull-no-changes", true));
                    }
                    break;
                }
                case "push": {
                    if (args.length < 2) {
                        reply(sender, getRichMessage("push-usage", true, new HashMap<String, String>() {{
                            put("label", label);
                        }}));
                        return;
                    }

                    String message = String.join(" ", args).substring(args[0].length() + 1);
                    String author;
                    if (sender instanceof Player) {
                        author = sender.getName();
                    } else {
                        author = "Server Console";
                    }

                    try {
                        GitUtils.push(message, author);
                    } catch (Exception e) {
                        MineCICD.logError(e);
                        reply(sender, getRichMessage("push-failed", true, new HashMap<String, String>() {{
                            put("error", e.getMessage());
                        }}));
                        return;
                    }

                    reply(sender, getRichMessage("push-success", true));
                    break;
                }
                case "reset": {
                    if (args.length != 2) {
                        reply(sender, getRichMessage("reset-usage", true, new HashMap<String, String>() {{
                            put("label", label);
                        }}));
                        return;
                    }

                    String commit = args[1];
                    if (commit.startsWith("http")) {
                        // https://github.com/Konstanius/MineCICD-Server/commit/58f873575ff6126fd2270d594882ba0a2b1545b9
                        commit = commit.substring(commit.lastIndexOf('/') + 1);
                    }

                    if (commit.length() != 40) {
                        reply(sender, getRichMessage("reset-invalid-commit", true, new HashMap<String, String>() {{
                            put("label", label);
                        }}));
                        return;
                    }

                    try {
                        GitUtils.reset(commit);
                    } catch (Exception e) {
                        MineCICD.logError(e);
                        reply(sender, getRichMessage("reset-failed", true, new HashMap<String, String>() {{
                            put("error", e.getMessage());
                        }}));
                        return;
                    }

                    reply(sender, getRichMessage("reset-success", true));
                    break;
                }
                case "revert": {
                    if (args.length != 2) {
                        reply(sender, getRichMessage("revert-usage", true, new HashMap<String, String>() {{
                            put("label", label);
                        }}));
                        return;
                    }

                    String commit = args[1];
                    if (commit.startsWith("http")) {
                        // https://github.com/Konstanius/MineCICD-Server/commit/58f873575ff6126fd2270d594882ba0a2b1545b9
                        commit = commit.substring(commit.lastIndexOf('/') + 1);
                    }

                    if (commit.length() != 40) {
                        reply(sender, getRichMessage("revert-invalid-commit", true, new HashMap<String, String>() {{
                            put("label", label);
                        }}));
                        return;
                    }

                    try {
                        GitUtils.revert(commit);
                    } catch (Exception e) {
                        MineCICD.logError(e);
                        reply(sender, getRichMessage("revert-failed", true, new HashMap<String, String>() {{
                            put("error", e.getMessage());
                        }}));
                        return;
                    }

                    reply(sender, getRichMessage("revert-success", true));
                    break;
                }
                case "rollback": {
                    if (args.length != 3) {
                        reply(sender, getRichMessage("rollback-usage", true, new HashMap<String, String>() {{
                            put("label", label);
                        }}));
                        return;
                    }

                    String date = args[1];
                    String time = args[2];
                    String dateTime = date + " " + time;
                    Calendar calendar = Calendar.getInstance();
                    calendar.setLenient(false);
                    try {
                        calendar.setTime(new SimpleDateFormat("dd.MM.yyyy HH:mm:ss").parse(dateTime));
                    } catch (Exception e) {
                        MineCICD.logError(e);
                        reply(sender, getRichMessage("rollback-invalid-date", true, new HashMap<String, String>() {{
                            put("label", label);
                        }}));
                        return;
                    }

                    if (calendar.after(Calendar.getInstance())) {
                        reply(sender, getRichMessage("rollback-future-date", true, new HashMap<String, String>() {{
                            put("label", label);
                        }}));
                        return;
                    }

                    try {
                        GitUtils.rollback(calendar);
                    } catch (Exception e) {
                        MineCICD.logError(e);
                        reply(sender, getRichMessage("rollback-failed", true, new HashMap<String, String>() {{
                            put("error", e.getMessage());
                        }}));
                        return;
                    }

                    reply(sender, getRichMessage("rollback-success", true));
                    break;
                }
                case "log": {
                    if (args.length != 2) {
                        reply(sender, getRichMessage("log-usage", true, new HashMap<String, String>() {{
                            put("label", label);
                        }}));
                        return;
                    }

                    String arg = args[1];
                    int page;
                    try {
                        page = Integer.parseInt(arg);
                        try (Git git = Git.open(new File("."))) {
                            Iterable<RevCommit> allCommits = git.log().call();
                            List<RevCommit> list = new ArrayList<>();
                            for (RevCommit commit : allCommits) {
                                list.add(commit);
                            }

                            int pages = (int) Math.ceil((double) list.size() / 10);
                            if (page > pages) {
                                throw new IllegalArgumentException("Page number is too high");
                            }

                            List<RevCommit> returnable = new ArrayList<>();
                            for (int i = (page - 1) * 10; i < page * 10 && i < list.size(); i++) {
                                returnable.add(list.get(i));
                            }

                            StringBuilder messageBuilder = new StringBuilder();
                            messageBuilder.append(getMessage("log-list-header", false, new HashMap<String, String>() {{
                                put("page", String.valueOf(page));
                                put("maxPage", String.valueOf(pages));
                            }}));
                            messageBuilder.append("\n");

                            for (RevCommit commit : returnable) {
                                PersonIdent authorIdent = commit.getAuthorIdent();
                                String author = authorIdent.getName();
                                Date date = authorIdent.getWhen();
                                String message = commit.getFullMessage();

                                message = message.replaceAll("\n", "  ");

                                if (message.length() > 40) {
                                    message = message.substring(0, 40) + "...";
                                }
                                String finalMessage = message.trim();
                                messageBuilder.append(getMessage("log-list-line", false, new HashMap<String, String>() {{
                                    put("revision", commit.getName().substring(0, 7));
                                    put("author", author);
                                    put("date", new java.text.SimpleDateFormat("dd.MM.yyyy HH:mm:ss").format(date));
                                    put("message", finalMessage);
                                }}));
                                messageBuilder.append("\n");
                            }

                            messageBuilder.append(getMessage("log-list-end", false));
                            boolean legacy = Messages.isLegacyTemplate("log-list-header", false)
                                    || Messages.isLegacyTemplate("log-list-line", false)
                                    || Messages.isLegacyTemplate("log-list-end", false);
                            reply(sender, Messages.messageToComponent(messageBuilder.toString(), legacy));
                        } catch (Exception e) {
                            MineCICD.logError(e);
                            reply(sender, getRichMessage("log-failed", true, new HashMap<String, String>() {{
                                put("error", e.getMessage());
                            }}));
                            return;
                        }
                    } catch (NumberFormatException ignored) {
                        try {
                            if (arg.startsWith("http")) {
                                arg = arg.substring(arg.lastIndexOf('/') + 1);
                            }

                            if (arg.length() != 40) {
                                reply(sender, getRichMessage("log-invalid-commit", true, new HashMap<String, String>() {{
                                    put("label", label);
                                }}));
                                return;
                            }

                            RevCommit commit = GitUtils.getCommit(arg);

                            try (Git git = Git.open(new File("."))) {
                                PersonIdent authorIdent = commit.getAuthorIdent();
                                String author = authorIdent.getName();
                                Date date = authorIdent.getWhen();
                                String message = commit.getFullMessage();
                                // Root commit has no parent: diff against the empty tree so its files show as ADDs.
                                RevCommit parentId = commit.getParentCount() == 0 ? null : commit.getParent(0);
                                List<DiffEntry> diffs = GitUtils.getChangesBetween(git, parentId, commit);

                                StringBuilder changesBuilder = new StringBuilder();
                                for (DiffEntry diff : diffs) {
                                    DiffEntry.ChangeType type = diff.getChangeType();
                                    switch (type) {
                                        case ADD:
                                            changesBuilder.append("<green>+ ").append(Messages.escape(diff.getNewPath())).append("\n");
                                            break;
                                        case DELETE:
                                            changesBuilder.append("<red>- ").append(Messages.escape(diff.getOldPath())).append("\n");
                                            break;
                                        case MODIFY:
                                            changesBuilder.append("<aqua># ").append(Messages.escape(diff.getNewPath())).append("\n");
                                            break;
                                        case COPY:
                                        case RENAME:
                                            changesBuilder.append("<aqua># ").append(Messages.escape(diff.getOldPath())).append(" <gray>→ <aqua>").append(Messages.escape(diff.getNewPath())).append("\n");
                                            break;
                                    }
                                }
                                String changes = changesBuilder.toString();
                                if (changes.isEmpty()) {
                                    changes = "<gray>No changes";
                                } else {
                                    changes = changes.substring(0, changes.length() - 1);
                                }

                                if (message.endsWith("\n")) {
                                    message = message.substring(0, message.length() - 1);
                                }

                                String finalCommitMsg = message;
                                String finalChanges = changes;
                                String rawMsg = Messages.getMessage("log-single-commit", false, new HashMap<String, String>() {{
                                    put("revision", commit.getName());
                                    put("author", author);
                                    put("date", new java.text.SimpleDateFormat("dd.MM.yyyy HH:mm:ss").format(date));
                                    put("message", finalCommitMsg);
                                    put("changes", finalChanges);
                                }});
                                reply(sender, Messages.messageToComponent(rawMsg, Messages.isLegacyTemplate("log-single-commit", false)));
                            }
                        } catch (Exception e) {
                            MineCICD.logError(e);
                            reply(sender, getRichMessage("log-failed", true, new HashMap<String, String>() {{
                                put("error", e.getMessage());
                            }}));
                            return;
                        }
                    }
                    break;
                }
                case "reload": {
                    if (args.length != 1) {
                        reply(sender, getRichMessage("reload-usage", true, new HashMap<String, String>() {{
                            put("label", label);
                        }}));
                        return;
                    }

                    try {
                        MineCICD.reload();
                    } catch (Exception e) {
                        MineCICD.logError(e);
                        reply(sender, getRichMessage("reload-failed", true, new HashMap<String, String>() {{
                            put("error", e.getMessage());
                        }}));
                        return;
                    }
                    reply(sender, getRichMessage("reload-success", true));

                    String bar = MineCICD.addBar(getRichMessage("bossbar-reloaded", true), BossBar.Color.GREEN, BossBar.Overlay.PROGRESS);
                    MineCICD.removeBar(bar, Config.getInt("bossbar.duration"));
                    break;
                }
                case "diff": {
                    if (args.length >= 3 && args.length <= 4
                            && (args[1].equalsIgnoreCase("local") || args[1].equalsIgnoreCase("remote"))) {
                        diffFile(sender, label, args);
                        return;
                    }
                    if (args.length != 2) {
                        reply(sender, getRichMessage("diff-usage", true, new HashMap<String, String>() {{
                            put("label", label);
                        }}));
                        return;
                    }

                    if (!args[1].equalsIgnoreCase("local") && !args[1].equalsIgnoreCase("remote")) {
                        reply(sender, getRichMessage("diff-usage", true, new HashMap<String, String>() {{
                            put("label", label);
                        }}));
                        return;
                    }

                    ArrayList<String> changes;
                    try (Git git = Git.open(new File("."))) {
                        if (args[1].equalsIgnoreCase("local")) {
                            Set<String> localChanges = GitUtils.getLocalChanges();
                            changes = new ArrayList<>(localChanges);
                        } else {
                            List<DiffEntry> remoteChanges = GitUtils.getRemoteChanges(git);
                            changes = new ArrayList<>();
                            for (DiffEntry entry : remoteChanges) {
                                changes.add(entry.getNewPath());
                            }
                        }
                    } catch (Exception e) {
                        MineCICD.logError(e);
                        reply(sender, getRichMessage("diff-failed", true, new HashMap<String, String>() {{
                            put("error", e.getMessage());
                        }}));
                        return;
                    }

                    GitUtils.diffCache.put(args[1].toLowerCase(), changes);

                    if (args[1].equalsIgnoreCase("remote")) {
                        reply(sender, getRichMessage("diff-remote-header", false));
                    } else {
                        reply(sender, getRichMessage("diff-local-header", false));
                    }

                    if (changes.isEmpty()) {
                        reply(sender, getRichMessage("diff-no-changes", false));
                    } else {
                        for (String change : changes) {
                            reply(sender, getRichMessage("diff-line", false, new HashMap<String, String>() {{
                                put("change", change);
                            }}));
                        }
                    }

                    reply(sender, getRichMessage("diff-end", false));

                    break;
                }
                case "status": {
                    if (args.length != 1) {
                        reply(sender, getRichMessage("status-usage", true, new HashMap<String, String>() {{
                            put("label", label);
                        }}));
                        return;
                    }

                    String remote = Config.getString("git.repo");
                    String branch = Config.getString("git.branch");

                    boolean webHookEnabled = Config.getInt("webhooks.port") != 0;
                    String webHookAddress = "http://<server-ip>:" + Config.getInt("webhooks.port") + "/" + Config.getString("webhooks.path");

                    int localChanges = GitUtils.getLocalChanges().size();
                    int remoteChanges;
                    try (Git git = Git.open(new File("."))) {
                        remoteChanges = GitUtils.getRemoteChanges(git).size();
                    } catch (Exception e) {
                        MineCICD.logError(e);
                        remoteChanges = -1;
                    }

                    int finalRemoteChanges = remoteChanges;
                    reply(sender, getRichMessage("status", true, new HashMap<String, String>() {{
                        put("remote", remote);
                        put("branch", branch);
                        put("webhook-status", String.valueOf(webHookEnabled));
                        put("webhook-address", webHookAddress);
                        put("local-changes", String.valueOf(localChanges));
                        put("remote-changes", finalRemoteChanges == -1 ? "N/A" : String.valueOf(finalRemoteChanges));
                    }}));
                    break;
                }
                case "help": {
                    reply(sender, getRichMessage("help", false, new HashMap<String, String>() {{
                        put("label", label);
                    }}));
                    break;
                }
                case "script": {
                    if (args.length < 2) {
                        reply(sender, getRichMessage("script-usage", true, new HashMap<String, String>() {{
                            put("label", label);
                        }}));
                        return;
                    }

                    String script = joinPathArg(args, 1);
                    if (script.endsWith(".sh")) {
                        script = script.substring(0, script.length() - 3);
                    }
                    try {
                        Script.run(script);
                    } catch (Exception e) {
                        MineCICD.logError(e);
                        reply(sender, getRichMessage("script-failed", true, new HashMap<String, String>() {{
                            put("error", e.getMessage());
                        }}));
                        return;
                    }
                    break;
                }
                case "resolve": {
                    if (args.length != 2) {
                        reply(sender, getRichMessage("resolve-usage", true, new HashMap<String, String>() {{
                            put("label", label);
                        }}));
                        return;
                    }

                    switch (args[1]) {
                        case "merge-abort": {
                            try {
                                GitUtils.mergeAbort();
                            } catch (Exception e) {
                                MineCICD.logError(e);
                                reply(sender, getRichMessage("resolve-failed-merge-abort", true, new HashMap<String, String>() {{
                                    put("error", e.getMessage());
                                }}));
                                return;
                            }
                            reply(sender, getRichMessage("resolve-success-merge-abort", true, new HashMap<String, String>() {{
                                put("label", label);
                            }}));
                            break;
                        }
                        case "repo-reset": {
                            try {
                                GitUtils.repoReset();
                            } catch (Exception e) {
                                MineCICD.logError(e);
                                reply(sender, getRichMessage("resolve-failed-repo-reset", true, new HashMap<String, String>() {{
                                    put("error", e.getMessage());
                                }}));
                                return;
                            }
                            reply(sender, getRichMessage("resolve-success-repo-reset", true, new HashMap<String, String>() {{
                                put("label", label);
                            }}));
                            break;
                        }
                        case "reset-local-changes": {
                            try (Git git = Git.open(new File("."))) {
                                RevCommit head = git.log().setMaxCount(1).call().iterator().next();
                                GitUtils.reset(head.getName());

                                reply(sender, getRichMessage("resolve-success-reset-local-changes", true));
                            } catch (Exception e) {
                                MineCICD.logError(e);
                                reply(sender, getRichMessage("resolve-failed-reset-local-changes", true, new HashMap<String, String>() {{
                                    put("error", e.getMessage());
                                }}));
                                return;
                            }
                            break;
                        }
                        default: {
                            reply(sender, getRichMessage("resolve-usage", true, new HashMap<String, String>() {{
                                put("label", label);
                            }}));
                            break;
                        }
                    }
                    break;
                }
                default: {
                    reply(sender, getRichMessage("invalid-subcommand", true, new HashMap<String, String>() {{
                        put("label", label);
                    }}));
                    break;
                }
            }
        };

        FoliaScheduler.runAsync(() -> {
            try {
                task.run();
            } finally {
                busyLock.set(false);
            }
        });
        return true;
    }

    /**
     * Replies to a command sender with a {@link Component}. Once Group 6 moved the switch body onto the async
     * scheduler worker, replies to a {@link Player} sender need to hop back onto that player's entity scheduler
     * (they may be owned by a different region than whatever thread is currently running); console is unbound
     * and safe to message directly from any thread.
     */
    private static final int DIFF_PAGE_SIZE = 15;
    private static final int DIFF_MAX_LINE = 200;
    // {{placeholder}} = a secret masked by the secret filter; shown in light purple.
    private static final net.kyori.adventure.text.TextReplacementConfig SECRET_HIGHLIGHT =
            net.kyori.adventure.text.TextReplacementConfig.builder()
                    .match("\\{\\{[^{}]+}}")
                    .replacement((match, text) -> text.color(net.kyori.adventure.text.format.NamedTextColor.LIGHT_PURPLE))
                    .build();

    /** /minecicd diff <local|remote> <file> [page]: paginated, colored, secret-masked unified diff of one file. */
    private static void diffFile(CommandSender sender, String label, String[] args) {
        String side = args[1].toLowerCase();
        String file = args[2].replace("\\", "/");
        if (file.startsWith("./")) file = file.substring(2);
        int page;
        try {
            page = args.length == 4 ? Integer.parseInt(args[3]) : 1;
        } catch (NumberFormatException e) {
            page = 0;
        }

        List<String> lines;
        try {
            lines = GitUtils.getFileDiff(side.equals("local"), file);
        } catch (Exception e) {
            MineCICD.logError(e);
            reply(sender, getRichMessage("diff-failed", true, new HashMap<String, String>() {{
                put("error", e.getMessage());
            }}));
            return;
        }
        if (lines.isEmpty()) {
            reply(sender, getRichMessage("diff-no-changes", false));
            return;
        }

        int pages = (lines.size() + DIFF_PAGE_SIZE - 1) / DIFF_PAGE_SIZE;
        if (page < 1 || page > pages) {
            int maxPage = pages;
            reply(sender, getRichMessage("diff-file-invalid-page", true, new HashMap<String, String>() {{
                put("maxPage", String.valueOf(maxPage));
            }}));
            return;
        }

        String finalFile = file;
        int finalPage = page;
        HashMap<String, String> nav = new HashMap<String, String>() {{
            put("label", label);
            put("side", side);
            put("file", finalFile);
            put("page", String.valueOf(finalPage));
            put("maxPage", String.valueOf(pages));
            put("prev", String.valueOf(Math.max(1, finalPage - 1)));
            put("next", String.valueOf(Math.min(pages, finalPage + 1)));
        }};
        reply(sender, getRichMessage("diff-file-header", false, nav));
        for (int i = (page - 1) * DIFF_PAGE_SIZE; i < page * DIFF_PAGE_SIZE && i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.length() > DIFF_MAX_LINE) line = line.substring(0, DIFF_MAX_LINE) + "...";
            String key = line.startsWith("@@") ? "diff-file-hunk"
                    : line.startsWith("+") ? "diff-file-added"
                    : line.startsWith("-") ? "diff-file-removed"
                    : "diff-file-context";
            String finalLine = line;
            reply(sender, getRichMessage(key, false, new HashMap<String, String>() {{
                put("line", finalLine);
            }}).replaceText(SECRET_HIGHLIGHT));
        }
        reply(sender, getRichMessage("diff-file-footer", false, nav));
    }

    private static void reply(CommandSender sender, Component message) {
        if (sender instanceof Player) {
            FoliaScheduler.runForPlayer((Player) sender, p -> p.sendMessage(message));
        } else {
            sender.sendMessage(message);
        }
    }

    /**
     * Reconstructs a single path/name argument from {@code args[from..]}.
     * <p>
     * Bukkit splits command input on spaces, so a path containing spaces arrives as several separate args.
     * Rejoin them with single spaces. If the result is wrapped in a matching pair of
     * double quotes, strip that one layer (Bukkit does not parse quotes itself) and take the content
     * verbatim - quoting is how a caller preserves deliberate leading/trailing spaces. Otherwise trim, so a
     * stray double space between tokens does not leak into the path.
     */
    private static String joinPathArg(String[] args, int from) {
        String joined = String.join(" ", Arrays.copyOfRange(args, from, args.length));
        if (joined.length() >= 2 && joined.charAt(0) == '"' && joined.charAt(joined.length() - 1) == '"') {
            return joined.substring(1, joined.length() - 1);
        }
        return joined.trim();
    }
}
