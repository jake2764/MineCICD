package ml.konstanius.minecicd;

import net.kyori.adventure.bossbar.BossBar;
import org.apache.commons.io.FileUtils;
import org.bukkit.configuration.InvalidConfigurationException;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.ResetCommand;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.api.errors.NoHeadException;
import org.eclipse.jgit.api.errors.RefAlreadyExistsException;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.merge.ContentMergeStrategy;
import org.eclipse.jgit.merge.MergeStrategy;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevTree;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.transport.CredentialsProvider;
import org.eclipse.jgit.transport.PushResult;
import org.eclipse.jgit.transport.RemoteRefUpdate;
import org.eclipse.jgit.transport.URIish;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;
import org.eclipse.jgit.treewalk.AbstractTreeIterator;
import org.eclipse.jgit.treewalk.CanonicalTreeParser;
import org.eclipse.jgit.treewalk.EmptyTreeIterator;
import org.eclipse.jgit.treewalk.TreeWalk;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

import static ml.konstanius.minecicd.Messages.getRichMessage;
import static ml.konstanius.minecicd.MineCICD.busyLock;

public abstract class GitUtils {
    public static CredentialsProvider getCredentials() {
        String user = Config.getString("git.user");
        if (user.isEmpty()) {
            throw new IllegalStateException("Git user is not set");
        }

        String pass = Config.getString("git.pass");
        if (pass.isEmpty()) {
            throw new IllegalStateException("Git password is not set");
        }
        return new UsernamePasswordCredentialsProvider(user, pass);
    }

    public static void loadGitIgnore() {
        File gitIgnoreFile = new File(new File("."), ".gitignore");
        if (gitIgnoreFile.exists()) return;

        InputStreamReader reader = new InputStreamReader(Objects.requireNonNull(MineCICD.plugin.getResource(".gitignore")), StandardCharsets.UTF_8);

        Scanner scanner = new Scanner(reader);
        try {
            Files.write(gitIgnoreFile.toPath(), scanner.useDelimiter("\\A").next().getBytes());
        } catch (IOException e) {
            MineCICD.log("Failed to write .gitignore", Level.SEVERE);
            MineCICD.logError(e);
        }
    }

    public static int getIndex(List<String> list, String value) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).equals(value)) {
                return i;
            }
        }
        return 0;
    }

    public static void allowInGitIgnore(String path, boolean isDirectory) throws IOException {
        String gitString = path.replace("\\", "/");
        if (isDirectory) {
            gitString = gitString.replaceAll("/\\*$", "") + "/*";
        }

        File gitIgnoreFile = new File(new File("."), ".gitignore");
        if (!gitIgnoreFile.exists()) {
            throw new IllegalStateException(".gitignore does not exist");
        }

        List<String> lines = Files.readAllLines(gitIgnoreFile.toPath());

        int endIndex = getIndex(lines, "# MineCICD GITIGNORE PART END MARKER");
        int startIndex = getIndex(lines, "# MineCICD GITIGNORE PART BEGIN MARKER");
        if (endIndex == 0 || startIndex == 0) {
            throw new IllegalStateException("MineCICD PART markers not found in .gitignore");
        }

        // remove whatever excludes within the path
        String trimStart = gitString;
        if (isDirectory) {
            trimStart = trimStart.substring(0, trimStart.length() - 2);
        }
        for (int i = startIndex; i < endIndex + 1; i++) {
            if (lines.get(i).startsWith("!/" + trimStart) || lines.get(i).startsWith("/" + trimStart)) {
                lines.remove(i);
                i--;
                endIndex--;
            }
        }

        // allow this exact path
        String inclusionRule = "!/" + gitString + "*";
        lines.add(startIndex + 1, inclusionRule);

        fixAndSaveGitIgnore(lines, gitIgnoreFile);
    }

    public static void removeFromGitIgnore(String path, boolean isDirectory) throws IOException {
        String gitString = path.replace("\\", "/");
        if (isDirectory) {
            gitString = gitString.replaceAll("/\\*$", "") + "/*";
        }

        File gitIgnoreFile = new File(new File("."), ".gitignore");
        if (!gitIgnoreFile.exists()) {
            throw new IllegalStateException(".gitignore does not exist");
        }

        List<String> lines = Files.readAllLines(gitIgnoreFile.toPath());

        int endIndex = getIndex(lines, "# MineCICD GITIGNORE PART END MARKER");
        int startIndex = getIndex(lines, "# MineCICD GITIGNORE PART BEGIN MARKER");
        if (endIndex == 0 || startIndex == 0) {
            throw new IllegalStateException("MineCICD PART markers not found in .gitignore");
        }

        // remove whatever else includes within this path
        String trimStart = gitString;
        if (isDirectory) {
            trimStart = trimStart.substring(0, trimStart.length() - 2);
        }

        for (int i = startIndex; i < endIndex; i++) {
            if (lines.get(i).startsWith("!/" + trimStart) || lines.get(i).startsWith("/" + trimStart)) {
                lines.remove(i);
                i--;
                endIndex--;
            }
        }

        lines.add(endIndex, "/" + gitString);
        if (isDirectory) {
            lines.add(endIndex, "!/" + gitString + "/");
        }

        fixAndSaveGitIgnore(lines, gitIgnoreFile);
    }

    public static void fixAndSaveGitIgnore(List<String> fileLines, File gitIgnoreFile) throws IOException {
        // remove duplicates
        Set<String> set = new HashSet<>();
        ArrayList<String> newLines = new ArrayList<>();
        for (String line : fileLines) {
            if (line.isEmpty() || set.add(line)) {
                newLines.add(line);
            }
        }

        int endIndex = getIndex(newLines, "# MineCICD GITIGNORE PART END MARKER");
        int startIndex = getIndex(newLines, "# MineCICD GITIGNORE PART BEGIN MARKER");

        // sort the sublist between markers
        List<String> subListParted = newLines.subList(startIndex + 1, endIndex);
        subListParted.sort((o1, o2) -> {
            // sort, so that "a" is before "!a", but "b" is after "!a"
            boolean o1Ex = o1.startsWith("!");
            boolean o2Ex = o2.startsWith("!");

            String o1Sub = o1Ex ? o1.substring(1) : o1;
            String o2Sub = o2Ex ? o2.substring(1) : o2;

            // remove trailing *
            if (o1Sub.endsWith("*")) {
                o1Sub = o1Sub.substring(0, o1Sub.length() - 1);
            }
            if (o2Sub.endsWith("*")) {
                o2Sub = o2Sub.substring(0, o2Sub.length() - 1);
            }

            int compare = o1Sub.compareTo(o2Sub);
            if (compare == 0) {
                return Boolean.compare(o1Ex, o2Ex);
            }
            return compare;
        });

        Files.write(gitIgnoreFile.toPath(), newLines);
    }

    public static boolean activeRepoExists() {
        File repoFolder = new File(".");
        return repoFolder.exists() && new File(repoFolder, ".git").exists() && new File(repoFolder, ".gitignore").exists();
    }

    public static String getCurrentRevision() {
        if (!activeRepoExists()) {
            return "";
        }

        try (Git git = Git.open(new File("."))) {
            return git.log().setMaxCount(1).call().iterator().next().getName();
        } catch (NoHeadException ignored) {
            return "";
        } catch (Exception e) {
            MineCICD.log("Failed to get current revision", Level.SEVERE);
            MineCICD.logError(e);
            return "";
        }
    }

    public static String getLatestRemoteRevision() {
        if (!activeRepoExists()) {
            return "";
        }

        try (Git git = Git.open(new File("."))) {
            git.fetch().setCredentialsProvider(getCredentials()).call();
            return git.log().setMaxCount(1).add(git.getRepository().resolve("origin/" + Config.getString("git.branch"))).call().iterator().next().getName();
        } catch (Exception e) {
            MineCICD.log("Failed to get latest remote revision", Level.SEVERE);
            MineCICD.logError(e);
            return "";
        }
    }

    public static Set<String> getLocalChanges() {
        if (!activeRepoExists()) {
            return new HashSet<>();
        }

        try (Git git = Git.open(new File("."))) {
            git.add().addFilepattern(".").call();
            return git.status().call().getUncommittedChanges();
        } catch (Exception e) {
            MineCICD.log("Failed to check for changes", Level.SEVERE);
            MineCICD.logError(e);
            throw new IllegalStateException("Failed to check for changes");
        }
    }

    public static List<DiffEntry> getRemoteChanges(Git git) throws GitAPIException, IOException {
        boolean ownsBusy = busyLock.compareAndSet(false, true);
        try {
            git.fetch().setCredentialsProvider(getCredentials()).call();

            ObjectId oldRevId = git.getRepository().resolve("HEAD");
            ObjectId newRevId = git.getRepository().resolve("origin/" + Config.getString("git.branch"));
            return getChangesBetween(git, oldRevId, newRevId);
        } finally {
            if (ownsBusy) busyLock.set(false);
        }
    }

    /**
     * Lists the changes going from {@code oldRevId} to {@code newRevId} (i.e. what {@code newRevId}
     * added/removed/changed relative to {@code oldRevId}).
     *
     * @param oldRevId the base revision, or {@code null} to diff against git's empty tree - use this
     *                 for a root commit, so every file it introduced is reported as an ADD.
     */
    public static List<DiffEntry> getChangesBetween(Git git, ObjectId oldRevId, ObjectId newRevId) throws IOException {
        AbstractTreeIterator oldTreeParser = prepareTreeParser(git.getRepository(), oldRevId);
        AbstractTreeIterator newTreeParser = prepareTreeParser(git.getRepository(), newRevId);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        DiffFormatter diffFormatter = new DiffFormatter(out);
        diffFormatter.setRepository(git.getRepository());

        diffFormatter.close();
        return diffFormatter.scan(oldTreeParser, newTreeParser);
    }

    public static boolean pull() throws GitAPIException, URISyntaxException, IOException, InvalidConfigurationException, InterruptedException {
        boolean ownsBusy = busyLock.compareAndSet(false, true);

        String bar = MineCICD.addBar(getRichMessage("bossbar-pulling", true), BossBar.Color.BLUE, BossBar.Overlay.PROGRESS);

        try {
            String repo = Config.getString("git.repo");
            if (repo.isEmpty()) {
                throw new IllegalStateException("Git repository is not set");
            }

            String branch = Config.getString("git.branch");
            if (branch.isEmpty()) {
                throw new IllegalStateException("Git branch is not set");
            }

            boolean changes;
            String oldCommit = getCurrentRevision();
            if (!activeRepoExists()) {
                try (Git git = Git.init().setDirectory(new File(".")).call()) {
                    GitSecret.configureGitSecretFiltering(GitSecret.readFromSecretsStore());
                    git.remoteAdd().setName("origin").setUri(new URIish(repo)).call();
                    git.fetch().setCredentialsProvider(getCredentials()).call();

                    boolean newRepo = true;
                    if (git.branchList().call().stream().anyMatch(ref -> ref.getName().equals("refs/remotes/origin/" + branch))) {
                        git.reset().setMode(ResetCommand.ResetType.HARD).setRef("origin/" + branch).call();
                        git.checkout().setName(branch).call();
                        newRepo = false;
                        GitSecret.configureGitSecretFiltering(GitSecret.readFromSecretsStore());
                    }

                    git.add().addFilepattern(".gitignore").call();
                    if (!getLocalChanges().isEmpty() || newRepo) {
                        git.commit().setAuthor("MineCICD", "MineCICD").setMessage("MineCICD initial setup commit").call();
                        checkPushed(git.push().setCredentialsProvider(getCredentials()).call());
                        try {
                            git.branchCreate().setName(branch).call();
                        } catch (RefAlreadyExistsException ignored) {
                        }
                        git.checkout().setName(branch).call();

                        if (Config.getBoolean("experimental-jar-loading")) {
                            File pluginsFolder = new File(new File("."), "plugins");
                            if (pluginsFolder.exists()) {
                                File[] files = pluginsFolder.listFiles();
                                if (files != null) {
                                    for (File file : files) {
                                        if (file.getName().endsWith(".jar") && !file.getName().contains("MineCICD") && !file.getName().contains("PlugMan")) {
                                            String pluginStripped = file.getName();
                                            // up until first "-" or " " or "." or "_"
                                            int index = pluginStripped.indexOf("-");
                                            if (index == -1) index = pluginStripped.indexOf(" ");
                                            if (index == -1) index = pluginStripped.indexOf("_");
                                            if (index == -1) index = pluginStripped.indexOf(".");
                                            if (index != -1) {
                                                pluginStripped = pluginStripped.substring(0, index);
                                            }

                                            // run "plugman unload <plugin>"
                                            String command = "plugman unload " + pluginStripped;
                                            try {
                                                String finalPluginStripped = pluginStripped;
                                                FoliaScheduler.callGlobal(() -> {
                                                    try {
                                                        MineCICD.plugin.getServer().dispatchCommand(MineCICD.plugin.getServer().getConsoleSender(), command);
                                                    } catch (Exception e) {
                                                        MineCICD.log("Failed to unload plugin " + finalPluginStripped, Level.SEVERE);
                                                        MineCICD.logError(e);
                                                    }
                                                    return null;
                                                }).get(30, TimeUnit.SECONDS);
                                            } catch (Exception e) {
                                                MineCICD.log("Failed to unload plugin " + pluginStripped, Level.SEVERE);
                                                MineCICD.logError(e);
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        git.pull().setStrategy(MergeStrategy.THEIRS).setCredentialsProvider(getCredentials()).setContentMergeStrategy(ContentMergeStrategy.THEIRS).call();

                        if (Config.getBoolean("experimental-jar-loading")) {
                            File pluginsFolder = new File(new File("."), "plugins");
                            if (pluginsFolder.exists()) {
                                File[] files = pluginsFolder.listFiles();
                                if (files != null) {
                                    for (File file : files) {
                                        if (file.getName().endsWith(".jar") && !file.getName().contains("MineCICD") && !file.getName().contains("PlugMan")) {
                                            String pluginStripped = file.getName();
                                            // up until first "-" or " " or "." or "_"
                                            int index = pluginStripped.indexOf("-");
                                            if (index == -1) index = pluginStripped.indexOf(" ");
                                            if (index == -1) index = pluginStripped.indexOf("_");
                                            if (index == -1) index = pluginStripped.indexOf(".");
                                            if (index != -1) {
                                                pluginStripped = pluginStripped.substring(0, index);
                                            }

                                            // run "plugman unload <plugin>"
                                            String command = "plugman load " + pluginStripped;
                                            try {
                                                String finalPluginStripped = pluginStripped;
                                                FoliaScheduler.callGlobal(() -> {
                                                    try {
                                                        MineCICD.plugin.getServer().dispatchCommand(MineCICD.plugin.getServer().getConsoleSender(), command);
                                                    } catch (Exception e) {
                                                        MineCICD.log("Failed to load plugin " + finalPluginStripped, Level.SEVERE);
                                                        MineCICD.logError(e);
                                                    }
                                                    return null;
                                                }).get(30, TimeUnit.SECONDS);
                                            } catch (Exception e) {
                                                MineCICD.log("Failed to load plugin " + pluginStripped, Level.SEVERE);
                                                MineCICD.logError(e);
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    String newCommit = git.log().setMaxCount(1).call().iterator().next().getName();
                    changes = !newCommit.equals(oldCommit);
                }
            } else {
                try (Git git = Git.open(new File("."))) {
                    // fetch which files are going to be changed by pulling (where remote is ahead of local)
                    String current = getCurrentRevision();
                    String latestRemote = getLatestRemoteRevision();
                    ArrayList<String> toDisable = new ArrayList<>();
                    ArrayList<String> toEnable = new ArrayList<>();
                    if (Config.getBoolean("experimental-jar-loading")) {
                        if (!current.equals(latestRemote)) {
                            List<DiffEntry> diffs = getRemoteChanges(git);

                            for (DiffEntry diff : diffs) {
                                String path = diff.getNewPath();
                                if (!path.startsWith("plugins/")) continue;
                                if (!path.endsWith(".jar")) continue;

                                File file = new File(path);

                                if (diff.getChangeType() == DiffEntry.ChangeType.ADD || diff.getChangeType() == DiffEntry.ChangeType.MODIFY || diff.getChangeType() == DiffEntry.ChangeType.RENAME) {
                                    toEnable.add(file.getName());
                                }

                                if (diff.getChangeType() == DiffEntry.ChangeType.DELETE || diff.getChangeType() == DiffEntry.ChangeType.MODIFY || diff.getChangeType() == DiffEntry.ChangeType.RENAME) {
                                    toDisable.add(file.getName());
                                }
                            }

                            if (!toDisable.isEmpty()) {
                                // Disable these plugins
                                for (String plugin : toDisable) {
                                    String pluginStripped = plugin;
                                    // up until first "-" or " " or "." or "_"
                                    int index = pluginStripped.indexOf("-");
                                    if (index == -1) index = pluginStripped.indexOf(" ");
                                    if (index == -1) index = pluginStripped.indexOf("_");
                                    if (index == -1) index = pluginStripped.indexOf(".");
                                    if (index != -1) {
                                        pluginStripped = pluginStripped.substring(0, index);
                                    } else {
                                        pluginStripped = plugin;
                                    }
                                    // run "plugman unload <plugin>"
                                    String command = "plugman unload " + pluginStripped;
                                    try {
                                        String finalPluginStripped = pluginStripped;
                                        FoliaScheduler.callGlobal(() -> {
                                            try {
                                                MineCICD.plugin.getServer().dispatchCommand(MineCICD.plugin.getServer().getConsoleSender(), command);
                                            } catch (Exception e) {
                                                MineCICD.log("Failed to unload plugin " + finalPluginStripped, Level.SEVERE);
                                                MineCICD.logError(e);
                                            }
                                            return null;
                                        }).get(30, TimeUnit.SECONDS);
                                    } catch (Exception e) {
                                        MineCICD.log("Failed to unload plugin " + pluginStripped, Level.SEVERE);
                                        MineCICD.logError(e);
                                    }
                                }
                            }
                        }
                    }

                    git.pull().setStrategy(MergeStrategy.THEIRS).setCredentialsProvider(getCredentials()).setContentMergeStrategy(ContentMergeStrategy.THEIRS).call();
                    String newCommit = git.log().setMaxCount(1).call().iterator().next().getName();
                    changes = !newCommit.equals(oldCommit);

                    if (Config.getBoolean("experimental-jar-loading")) {
                        if (!toEnable.isEmpty()) {
                            // Enable these plugins
                            for (String plugin : toEnable) {
                                String pluginStripped = plugin;
                                // up until first "-" or " " or "." or "_"
                                int index = pluginStripped.indexOf("-");
                                if (index == -1) index = pluginStripped.indexOf(" ");
                                if (index == -1) index = pluginStripped.indexOf("_");
                                if (index == -1) index = pluginStripped.indexOf(".");
                                if (index != -1) {
                                    pluginStripped = pluginStripped.substring(0, index);
                                } else {
                                    pluginStripped = plugin;
                                }
                                // run "plugman load <plugin>"
                                String command = "plugman load " + pluginStripped;
                                try {
                                    String finalPluginStripped = pluginStripped;
                                    FoliaScheduler.callGlobal(() -> {
                                        try {
                                            MineCICD.plugin.getServer().dispatchCommand(MineCICD.plugin.getServer().getConsoleSender(), command);
                                        } catch (Exception e) {
                                            MineCICD.log("Failed to load plugin " + finalPluginStripped, Level.SEVERE);
                                            MineCICD.logError(e);
                                        }
                                        return null;
                                    }).get(30, TimeUnit.SECONDS);
                                } catch (Exception e) {
                                    MineCICD.log("Failed to load plugin " + pluginStripped, Level.SEVERE);
                                    MineCICD.logError(e);
                                }
                            }
                        }
                    }
                }
            }

            if (changes) {
                MineCICD.changeBar(bar, getRichMessage("bossbar-pulled-changes", true), BossBar.Color.GREEN, BossBar.Overlay.PROGRESS);
            } else {
                MineCICD.changeBar(bar, getRichMessage("bossbar-pulled-no-changes", true), BossBar.Color.GREEN, BossBar.Overlay.PROGRESS);
            }
            MineCICD.removeBar(bar, Config.getInt("bossbar.duration"));
            return changes;
        } catch (Exception e) {
            if (!(e instanceof IllegalStateException)) {
                MineCICD.log("Failed to pull changes", Level.SEVERE);
                MineCICD.logError(e);
                MineCICD.changeBar(bar, getRichMessage("bossbar-pull-failed", true), BossBar.Color.RED, BossBar.Overlay.NOTCHED_12);
                MineCICD.removeBar(bar, Config.getInt("bossbar.duration"));
            } else {
                MineCICD.removeBar(bar, 0);
            }
            throw e;
        } finally {
            if (ownsBusy) busyLock.set(false);
        }
    }

    private static AbstractTreeIterator prepareTreeParser(Repository repository, ObjectId objectId) throws IOException {
        // A null revision means "git's empty tree" - used to diff a root commit (no parent).
        if (objectId == null) {
            return new EmptyTreeIterator();
        }

        // Prepare the tree parser
        CanonicalTreeParser treeParser = new CanonicalTreeParser();
        try (org.eclipse.jgit.revwalk.RevWalk walk = new org.eclipse.jgit.revwalk.RevWalk(repository)) {
            org.eclipse.jgit.revwalk.RevCommit commit = walk.parseCommit(objectId);
            org.eclipse.jgit.revwalk.RevTree tree = walk.parseTree(commit.getTree().getId());
            try (org.eclipse.jgit.treewalk.TreeWalk treeWalk = new org.eclipse.jgit.treewalk.TreeWalk(repository)) {
                treeWalk.addTree(tree);
                treeParser.reset(treeWalk.getObjectReader(), tree);
            }
        }
        return treeParser;
    }

    /** JGit reports a rejected push in the result, not as an exception - surface it. */
    private static void checkPushed(Iterable<PushResult> results) throws IOException {
        for (PushResult result : results) {
            for (RemoteRefUpdate update : result.getRemoteUpdates()) {
                RemoteRefUpdate.Status status = update.getStatus();
                if (status != RemoteRefUpdate.Status.OK && status != RemoteRefUpdate.Status.UP_TO_DATE) {
                    throw new IOException("Push rejected (" + status + "). The remote has commits this server has not pulled: "
                            + "run /minecicd pull. The commit is kept locally and goes out with the next push.");
                }
            }
        }
    }

    public static void push(String message, String author) throws Exception {
        if (!activeRepoExists()) {
            throw new IllegalStateException("Repository has to be pulled (cloned) before changes can be pushed.");
        }

        boolean ownsBusy = busyLock.compareAndSet(false, true);

        String bar = MineCICD.addBar(getRichMessage("bossbar-pushing", true), BossBar.Color.BLUE, BossBar.Overlay.PROGRESS);

        try {
            // TODO check if all remote commits have been pulled first

            try (Git git = Git.open(new File("."))) {
                git.add().addFilepattern(".").call();

                boolean changes = !getLocalChanges().isEmpty();
                if (!changes) {
                    MineCICD.changeBar(bar, getRichMessage("bossbar-push-no-changes", true), BossBar.Color.GREEN, BossBar.Overlay.PROGRESS);
                    MineCICD.removeBar(bar, Config.getInt("bossbar.duration"));
                    throw new IllegalStateException("No changes to push");
                }

                RevCommit commit = git.commit().setAll(true).setAuthor(author, author).setMessage(message).call();
                checkPushed(git.push().add(commit.getName()).setCredentialsProvider(getCredentials()).call());
            }

            MineCICD.changeBar(bar, getRichMessage("bossbar-pushed", true), BossBar.Color.GREEN, BossBar.Overlay.PROGRESS);
            MineCICD.removeBar(bar, Config.getInt("bossbar.duration"));
        } catch (Exception e) {
            if (!(e instanceof IllegalStateException)) {
                MineCICD.log("Failed to push changes", Level.SEVERE);
                MineCICD.logError(e);
                MineCICD.changeBar(bar, getRichMessage("bossbar-push-failed", true), BossBar.Color.RED, BossBar.Overlay.NOTCHED_12);
                MineCICD.removeBar(bar, Config.getInt("bossbar.duration"));
            }
            throw e;
        } finally {
            if (ownsBusy) busyLock.set(false);
        }
    }

    public static List<String> getIncludedFiles() throws IOException, GitAPIException {
        List<String> paths = new ArrayList<>();
        try (Git git = Git.open(new File("."))) {
            git.add().addFilepattern(".").call();
            ObjectId headId = git.getRepository().resolve("HEAD");
            if (headId == null) {
                // No commits yet - nothing is tracked via a commit tree.
                return paths;
            }
            RevWalk walk = new RevWalk(git.getRepository());
            RevCommit commit = walk.parseCommit(headId);
            RevTree tree = commit.getTree();

            TreeWalk treeWalk = new TreeWalk(git.getRepository());
            treeWalk.addTree(tree);
            treeWalk.setRecursive(true);
            while (treeWalk.next()) {
                String path = treeWalk.getPathString();
                if (File.separator.equals("\\")) {
                    path = path.replace("/", "\\");
                } else {
                    path = path.replace("\\", "/");
                }
                paths.add(path);
            }
        }
        return paths;
    }

    public static int add(File file, String author) throws GitAPIException, IOException {
        boolean ownsBusy = busyLock.compareAndSet(false, true);

        String bar = MineCICD.addBar(getRichMessage("bossbar-adding", true), BossBar.Color.BLUE, BossBar.Overlay.PROGRESS);

        try {
            if (!activeRepoExists()) {
                throw new IllegalStateException("Repository has to be pulled (cloned) before files can be added.");
            }

            File root = new File(".");

            boolean autoCommit = Config.getBoolean("auto-commit");

            int before = getIncludedFiles().size();

            String relativePath = root.toPath().toAbsolutePath().relativize(file.toPath().toAbsolutePath()).toString();
            relativePath = relativePath.replace("\\", "/");
            allowInGitIgnore(relativePath, file.isDirectory());

            int added;
            try (Git git = Git.open(new File("."))) {
                if (autoCommit) {
                    // Unstage everything, then stage only this path and .gitignore, so other pending
                    // edits stay out of this commit. (git add applies the secret filters; setOnly would not.)
                    git.reset().call();
                    git.add().addFilepattern(relativePath).addFilepattern(".gitignore").call();
                    RevCommit commit = git.commit().setAuthor(author, author).setMessage("MineCICD added \"" + relativePath + "\"").call();
                    checkPushed(git.push().add(commit.getName()).setCredentialsProvider(getCredentials()).call());
                    added = getIncludedFiles().size() - before;
                } else {
                    git.add().addFilepattern(".").call();
                    // auto-commit disabled: nothing is committed, so HEAD has not moved and an
                    // included-files (commit tree) diff would always report 0. Count what is now staged
                    // for addition instead - that is what "/minecicd push" will commit.
                    added = git.status().call().getAdded().size();
                }
            }

            String barKey = autoCommit ? "bossbar-added" : "bossbar-added-staged";
            int finalAdded = added;
            MineCICD.changeBar(bar, getRichMessage(barKey, true, new HashMap<String, String>() {{
                put("amount", String.valueOf(finalAdded));
            }}), BossBar.Color.GREEN, BossBar.Overlay.PROGRESS);
            MineCICD.removeBar(bar, Config.getInt("bossbar.duration"));
            return added;
        } catch (Exception e) {
            if (!(e instanceof IllegalStateException)) {
                MineCICD.log("Failed to add file(s)", Level.SEVERE);
                MineCICD.logError(e);
                MineCICD.changeBar(bar, getRichMessage("bossbar-adding-failed", true), BossBar.Color.RED, BossBar.Overlay.NOTCHED_12);
                MineCICD.removeBar(bar, Config.getInt("bossbar.duration"));
            } else {
                MineCICD.removeBar(bar, 0);
            }
            throw e;
        } finally {
            if (ownsBusy) busyLock.set(false);
        }
    }

    public static int remove(File file, String author) throws GitAPIException, IOException {
        boolean ownsBusy = busyLock.compareAndSet(false, true);

        String bar = MineCICD.addBar(getRichMessage("bossbar-removing", true), BossBar.Color.BLUE, BossBar.Overlay.PROGRESS);

        try {
            if (!activeRepoExists()) {
                throw new IllegalStateException("Repository has to be pulled (cloned) before files can be removed.");
            }

            File root = new File(".");

            boolean autoCommit = Config.getBoolean("auto-commit");

            int amountBefore = getIncludedFiles().size();

            String relativePath = root.toPath().toAbsolutePath().relativize(file.toPath().toAbsolutePath()).toString();
            relativePath = relativePath.replace("\\", "/");

            int amountRemoved;
            try (Git git = Git.open(new File("."))) {
                if (autoCommit) {
                    git.reset().call(); // commit only this removal and .gitignore, not other pending edits
                }
                git.rm().setCached(true).addFilepattern(relativePath).call();
                removeFromGitIgnore(relativePath, file.isDirectory());

                if (autoCommit) {
                    git.add().addFilepattern(".gitignore").call();
                    RevCommit commit = git.commit().setAuthor(author, author).setMessage("MineCICD removed \"" + relativePath + "\"").call();
                    checkPushed(git.push().add(commit.getName()).setCredentialsProvider(getCredentials()).call());
                    amountRemoved = amountBefore - getIncludedFiles().size();
                } else {
                    // auto-commit disabled: nothing is committed, so compare against what "git rm --cached"
                    // just staged for removal - that is what "/minecicd push" will commit.
                    amountRemoved = git.status().call().getRemoved().size();
                }
            }

            String barKey = autoCommit ? "bossbar-removed" : "bossbar-removed-staged";
            int finalAmountRemoved = amountRemoved;
            MineCICD.changeBar(bar, getRichMessage(barKey, true, new HashMap<String, String>() {{
                put("amount", String.valueOf(finalAmountRemoved));
            }}), BossBar.Color.GREEN, BossBar.Overlay.PROGRESS);
            MineCICD.removeBar(bar, Config.getInt("bossbar.duration"));
            return amountRemoved;
        } catch (Exception e) {
            if (!(e instanceof IllegalStateException)) {
                MineCICD.log("Failed to remove file(s)", Level.SEVERE);
                MineCICD.logError(e);
                MineCICD.changeBar(bar, getRichMessage("bossbar-removing-failed", true), BossBar.Color.RED, BossBar.Overlay.NOTCHED_12);
                MineCICD.removeBar(bar, Config.getInt("bossbar.duration"));
            } else {
                MineCICD.removeBar(bar, 0);
            }
            throw e;
        } finally {
            if (ownsBusy) busyLock.set(false);
        }
    }

    public static void reset(String commit) throws GitAPIException, IOException {
        if (!activeRepoExists()) {
            throw new IllegalStateException("Repository has to be pulled (cloned) before it can be reset.");
        }

        boolean ownsBusy = busyLock.compareAndSet(false, true);

        String bar = MineCICD.addBar(getRichMessage("bossbar-resetting", true), BossBar.Color.BLUE, BossBar.Overlay.PROGRESS);

        try (Git git = Git.open(new File("."))) {
            ObjectId head = git.getRepository().resolve("HEAD");
            git.reset().setMode(ResetCommand.ResetType.HARD).setRef(commit).call();
            if (!head.equals(git.getRepository().resolve("HEAD"))) {
                // Record the old tree as a new commit on top of HEAD and push it; a bare hard reset only
                // moved this server back, and the next pull fast-forwarded it to the remote again.
                git.reset().setMode(ResetCommand.ResetType.SOFT).setRef(head.getName()).call();
                RevCommit resetCommit = git.commit().setAuthor("MineCICD", "MineCICD").setMessage("MineCICD reset to " + commit).call();
                checkPushed(git.push().add(resetCommit.getName()).setCredentialsProvider(getCredentials()).call());
            }
            MineCICD.changeBar(bar, getRichMessage("bossbar-reset", true), BossBar.Color.GREEN, BossBar.Overlay.PROGRESS);
            MineCICD.removeBar(bar, Config.getInt("bossbar.duration"));
        } catch (Exception e) {
            if (!(e instanceof IllegalStateException)) {
                MineCICD.log("Failed to reset repository", Level.SEVERE);
                MineCICD.logError(e);
                MineCICD.changeBar(bar, getRichMessage("bossbar-reset-failed", true), BossBar.Color.RED, BossBar.Overlay.NOTCHED_12);
                MineCICD.removeBar(bar, Config.getInt("bossbar.duration"));
            } else {
                MineCICD.removeBar(bar, 0);
            }
            throw e;
        } finally {
            if (ownsBusy) busyLock.set(false);
        }
    }

    public static void revert(String commit) throws GitAPIException, IOException {
        if (!activeRepoExists()) {
            throw new IllegalStateException("Repository has to be pulled (cloned) before it can be reverted.");
        }

        boolean ownsBusy = busyLock.compareAndSet(false, true);

        String bar = MineCICD.addBar(getRichMessage("bossbar-reverting", true), BossBar.Color.BLUE, BossBar.Overlay.PROGRESS);

        try (Git git = Git.open(new File("."))) {
            ObjectId commitId = git.getRepository().resolve(commit);
            RevCommit revCommit = git.revert().include(commitId).call();
            checkPushed(git.push().add(revCommit.getName()).setCredentialsProvider(getCredentials()).call());
            MineCICD.changeBar(bar, getRichMessage("bossbar-reverted", true), BossBar.Color.GREEN, BossBar.Overlay.PROGRESS);
            MineCICD.removeBar(bar, Config.getInt("bossbar.duration"));
        } catch (Exception e) {
            if (!(e instanceof IllegalStateException)) {
                MineCICD.log("Failed to revert repository", Level.SEVERE);
                MineCICD.logError(e);
                MineCICD.changeBar(bar, getRichMessage("bossbar-revert-failed", true), BossBar.Color.RED, BossBar.Overlay.NOTCHED_12);
                MineCICD.removeBar(bar, Config.getInt("bossbar.duration"));
            } else {
                MineCICD.removeBar(bar, 0);
            }
            throw e;
        } finally {
            if (ownsBusy) busyLock.set(false);
        }
    }

    public static void rollback(Calendar calendar) throws GitAPIException, IOException {
        if (!activeRepoExists()) {
            throw new IllegalStateException("Repository has to be pulled (cloned) before it can be rolled back.");
        }

        String lastCommit = null;
        long rollbackTime = calendar.getTimeInMillis();
        // git.log() fully parses every commit it yields; walking getParent() by hand does not (NPE 2+ back).
        try (Git git = Git.open(new File("."))) {
            for (RevCommit commit : git.log().call()) {
                if (commit.getAuthorIdent().getWhen().getTime() <= rollbackTime) {
                    lastCommit = commit.getName();
                    break;
                }
            }
        }

        if (lastCommit == null) {
            throw new IllegalStateException("No commits found before the specified time");
        }

        reset(lastCommit);
    }

    public static void mergeAbort() throws IOException, GitAPIException {
        try (Git git = Git.open(new File("."))) {
            Repository repository = git.getRepository();
            repository.writeMergeCommitMsg(null);
            repository.writeMergeHeads(null);
            git.reset().setMode(ResetCommand.ResetType.HARD).call();
        }
    }

    public static void repoReset() {
        FileUtils.deleteQuietly(new File(new File("."), ".git"));
        FileUtils.deleteQuietly(new File(new File("."), ".gitignore"));
    }

    public static RevCommit getCommit(String commit) throws IOException {
        try (Git git = Git.open(new File("."))) {
            ObjectId commitId = git.getRepository().resolve(commit);
            if (commitId == null) {
                throw new IllegalArgumentException("Commit not found");
            }

            RevWalk walk = new RevWalk(git.getRepository());
            return walk.parseCommit(commitId);
        }
    }

    public static void setBranchIfInited() throws IOException, GitAPIException {
        if (!activeRepoExists()) {
            return;
        }

        try (Git git = Git.open(new File("."))) {
            if (git.branchList().call().stream().noneMatch(ref -> ref.getName().equals("refs/heads/" + Config.getString("git.branch")))) {
                try {
                    git.branchCreate().setName(Config.getString("git.branch")).call();
                } catch (RefAlreadyExistsException ignored) {
                }
            }

            git.checkout().setName(Config.getString("git.branch")).call();
        }
    }
}