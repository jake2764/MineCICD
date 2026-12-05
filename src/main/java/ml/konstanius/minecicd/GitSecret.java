package ml.konstanius.minecicd;

import org.apache.commons.io.FileUtils;
import org.eclipse.jgit.attributes.FilterCommand;
import org.eclipse.jgit.attributes.FilterCommandRegistry;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.StoredConfig;
import org.apache.commons.lang3.SystemUtils;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.*;
import java.util.logging.Level;

/**
 * Functionality documentation:
 * - Uses Git native filters, clean and smudge<br>
 * - .gitattributes file is used to specify the filter associated with each file<br>
 * - .git/config file is used to specify the individual "*-replace.exe ..." commands for each filter<br>
 * - the replace executable does a literal string replacement (no regex, no shell involved), so secrets<br>
 *   and identifiers may contain any character, including quotes and newlines<br>
 * - each file can only have one filter, but each filter command may replace multiple placeholders<br>
 * - the name of the filter in the .git/config and .gitattributes files will be the same as the relative file path that it is applied to<br>
 * Each secret has the following:
 * - A unique identifier, which is the same as its {{identifier}} placeholder will be<br>
 * - A file that it is associated with<br>
 * - A secret that it will replace in the file
 */
public class GitSecret {
    public static HashMap<String, ArrayList<GitSecret>> readFromSecretsStore() throws IOException, InvalidConfigurationException {
        File secretsFile = new File(".", "secrets.yml");
        HashMap<String, ArrayList<GitSecret>> secrets = new HashMap<>();
        File templateFile = new File(".", "secrets.template.yml");
        if (!secretsFile.exists() && templateFile.exists()) {
            Files.copy(templateFile.toPath(), secretsFile.toPath());
        } else if (!secretsFile.exists()) {
            Files.write(secretsFile.toPath(), (
                    "1:\n" +
                            "  file: \"plugins/example-plugin-1/config.yml\"\n" +
                            "  database_password: \"password\"\n" +
                            "  database_username: \"username\"\n" +
                            "2:\n" +
                            "  file: \"plugins/example-plugin-2/config.yml\"\n" +
                            "  license_key: \"license_key\""
            ).getBytes());
        }

        // Pull in any secrets the repo's template declares that this server doesn't have yet, as
        // blank entries, so a fresh clone shows exactly what needs filling in.
        HashMap<String, Set<String>> template = readTemplate(templateFile);
        FileConfiguration secretsConfig = new YamlConfiguration();
        secretsConfig.load(secretsFile);
        StringBuilder missing = new StringBuilder();
        int nextIndex = secretsConfig.getKeys(false).size() + 1;
        for (String filePath : template.keySet()) {
            Set<String> have = new HashSet<>();
            for (String index : secretsConfig.getKeys(false)) {
                ConfigurationSection section = secretsConfig.getConfigurationSection(index);
                if (section != null && filePath.equals(section.getString("file"))) {
                    have.addAll(section.getKeys(false));
                }
            }
            StringBuilder block = new StringBuilder();
            for (String id : template.get(filePath)) {
                if (!have.contains(id)) {
                    block.append("  ").append(quote(id)).append(": \"\"\n");
                }
            }
            if (block.length() > 0) {
                while (secretsConfig.contains(String.valueOf(nextIndex))) nextIndex++;
                missing.append("\n").append(nextIndex++).append(":\n  file: ").append(quote(filePath)).append("\n").append(block);
            }
        }
        if (missing.length() > 0) {
            Files.write(secretsFile.toPath(), missing.toString().getBytes(), StandardOpenOption.APPEND);
            secretsConfig = new YamlConfiguration();
            secretsConfig.load(secretsFile);
        }

        for (String index : secretsConfig.getKeys(false)) {
            ArrayList<GitSecret> secretsList = new ArrayList<>();

            HashSet<String> secretsForThisFile = new HashSet<>();

            ConfigurationSection section = secretsConfig.getConfigurationSection(index);
            if (section == null) {
                throw new InvalidConfigurationException("Secrets must be in a configuration section");
            }

            String filePath = section.getString("file");
            if (filePath == null) {
                throw new InvalidConfigurationException("Every secrets block must have a file");
            }

            Set<String> keys = section.getKeys(false);

            for (String secretIdentifier : keys) {
                if (secretIdentifier.equals("file")) {
                    continue;
                }
                String secret = section.getString(secretIdentifier);

                if (secret == null) {
                    throw new InvalidConfigurationException("Every secret must have a value");
                }
                if (secretsForThisFile.contains(secretIdentifier)) {
                    throw new InvalidConfigurationException("Secrets must have unique identifiers");
                }
                secretsForThisFile.add(secretIdentifier);
                if (new File(".", filePath).exists()) {
                    template.computeIfAbsent(filePath, k -> new TreeSet<>()).add(secretIdentifier);
                }

                if (secret.isEmpty()) {
                    MineCICD.log("Secret {{" + secretIdentifier + "}} for " + filePath + " has no value. Fill it in secrets.yml, then /minecicd reload.", Level.WARNING);
                    continue;
                }
                secretsList.add(new GitSecret(secretIdentifier, filePath, secret));
            }
            secrets.computeIfAbsent(filePath, k -> new ArrayList<>()).addAll(secretsList);
        }

        if (!template.isEmpty()) {
            StringBuilder out = new StringBuilder("# Generated by MineCICD: every secret this repo expects, without values.\n" +
                    "# Missing entries are added to secrets.yml automatically; fill in their values there.\n");
            int i = 1;
            for (String filePath : new TreeSet<>(template.keySet())) {
                out.append(i++).append(":\n  file: ").append(quote(filePath)).append("\n");
                for (String id : template.get(filePath)) {
                    out.append("  ").append(quote(id)).append(": \"\"\n");
                }
            }
            Files.write(templateFile.toPath(), out.toString().getBytes());
        }

        return secrets;
    }

    private static HashMap<String, Set<String>> readTemplate(File templateFile) throws IOException, InvalidConfigurationException {
        HashMap<String, Set<String>> template = new HashMap<>();
        if (!templateFile.exists()) {
            return template;
        }
        FileConfiguration config = new YamlConfiguration();
        config.load(templateFile);
        for (String index : config.getKeys(false)) {
            ConfigurationSection section = config.getConfigurationSection(index);
            if (section == null || section.getString("file") == null) {
                continue;
            }
            Set<String> ids = template.computeIfAbsent(section.getString("file"), k -> new TreeSet<>());
            for (String id : section.getKeys(false)) {
                if (!id.equals("file")) ids.add(id);
            }
        }
        return template;
    }

    private static final Set<String> registeredFilters = new HashSet<>();

    /**
     * Registers jgit://builtin/{filter}: a literal byte-for-byte replace of every secret with its
     * {{placeholder}} (clean) or back (smudge). ISO-8859-1 maps bytes 1:1 to chars, so non-UTF-8
     * files pass through untouched and nothing (like a trailing newline) is added.
     */
    /** The server rewrites this file with the current date on every start; the clean filter drops that line. */
    static final String SERVER_PROPERTIES = "server.properties";
    private static final String SERVER_PROPERTIES_DATE_LINE = "(?m)^#[A-Z][a-z]{2} [A-Z][a-z]{2} \\d{2} \\d{2}:\\d{2}:\\d{2} \\S+ \\d{4}\\r?\\n";

    private static void registerBuiltin(String filter, List<GitSecret> fileSecrets, boolean clean, boolean stripDate) {
        String name = "jgit://builtin/" + filter;
        registeredFilters.add(name);
        FilterCommandRegistry.register(name, (db, in, out) -> new FilterCommand(in, out) {
            @Override
            public int run() throws IOException {
                String content = new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
                for (GitSecret s : fileSecrets) {
                    String secret = new String(s.secret.getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1);
                    String placeholder = "{{" + s.identifier + "}}";
                    content = clean ? content.replace(secret, placeholder) : content.replace(placeholder, secret);
                }
                if (stripDate) {
                    content = content.replaceFirst(SERVER_PROPERTIES_DATE_LINE, "");
                }
                out.write(content.getBytes(StandardCharsets.ISO_8859_1));
                in.close();
                out.close();
                return -1;
            }
        });
    }

    /** Filter names are attribute values, so they can't contain spaces; %-escaping keeps distinct paths distinct. */
    static String filterName(String filePath) {
        return filePath.replace("%", "%25").replace(" ", "%20");
    }

    private static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    public static void configureGitSecretFiltering(HashMap<String, ArrayList<GitSecret>> secrets) throws IOException {
        if (!GitUtils.activeRepoExists()) {
            return;
        }
        try (Git git = Git.open(new File("."))) {
            configureGitSecretFiltering(git.getRepository(), secrets);
        }
    }

    /**
     * Writes .gitattributes and the [filter] sections. Goes through the Repository's own StoredConfig,
     * because a raw write to .git/config can be lost when JGit later saves its cached copy.
     */
    public static void configureGitSecretFiltering(Repository repo, HashMap<String, ArrayList<GitSecret>> secrets) throws IOException {
        secrets = new HashMap<>(secrets);
        if (new File(".", SERVER_PROPERTIES).exists()) {
            secrets.putIfAbsent(SERVER_PROPERTIES, new ArrayList<>());
        }
        File gitAttributesFile = new File(".", ".gitattributes");
        if (gitAttributesFile.exists()) {
            FileUtils.deleteQuietly(gitAttributesFile);
        }

        StringBuilder gitAttributesContent = new StringBuilder();
        for (String filePath : secrets.keySet()) {
            // .gitattributes splits on whitespace: '?' matches the space in the pattern, and the filter name has none.
            gitAttributesContent.append(filePath.replace(" ", "?")).append(" filter=").append(filterName(filePath)).append("\n");
        }
        Files.write(gitAttributesFile.toPath(), gitAttributesContent.toString().getBytes());
        // JGit's checkout/reset ignores the untracked .gitattributes (it's never committed) and wrote raw {{placeholders}};
        // .git/info/attributes is read for every operation, by JGit and plain git alike.
        File infoAttributes = new File(repo.getDirectory(), "info/attributes");
        infoAttributes.getParentFile().mkdirs();
        Files.write(infoAttributes.toPath(), gitAttributesContent.toString().getBytes());

        StoredConfig config = repo.getConfig();
        for (String name : new ArrayList<>(config.getSubsections("filter"))) {
            config.unsetSection("filter", name);
        }

        if (!secrets.isEmpty()) {
            ensureReplaceExecutableInstalled();
        }

        for (String name : registeredFilters) {
            FilterCommandRegistry.unregister(name);
        }
        registeredFilters.clear();

        for (String filePath : secrets.keySet()) {
            String name = filterName(filePath);
            List<GitSecret> fileSecrets = secrets.get(filePath);
            boolean stripDate = filePath.equals(SERVER_PROPERTIES);
            if (fileSecrets.isEmpty()) {
                if (stripDate) {
                    // JGit-only: plain `git` has no clean command here and passes the file through unchanged.
                    config.setBoolean("filter", name, "useJGitBuiltin", true);
                    registerBuiltin(name + "/clean", fileSecrets, true, true);
                }
                continue;
            }
            // Longest first: replacing "mc" before "mc2024!" would leave "{{user}}2024!" in the repo.
            secrets.get(filePath).sort(Comparator.comparingInt((GitSecret s) -> s.secret.length()).reversed());

            String exe = SystemUtils.IS_OS_WINDOWS ? ".\\plugins\\MineCICD\\tools\\windows-replace.exe" : "./plugins/MineCICD/tools/linux-replace.exe";
            StringBuilder cleanCommand = new StringBuilder(exe);
            StringBuilder smudgeCommand = new StringBuilder(exe);
            for (GitSecret secret : secrets.get(filePath)) {
                String base64Secret = Base64.getEncoder().encodeToString(secret.secret.getBytes());
                String base64Identifier = Base64.getEncoder().encodeToString(("{{" + secret.identifier + "}}").getBytes());

                cleanCommand.append(" ").append(base64Secret).append(" ").append(base64Identifier);
                smudgeCommand.append(" ").append(base64Identifier).append(" ").append(base64Secret);
            }

            config.setString("filter", name, "clean", cleanCommand.toString());
            config.setString("filter", name, "smudge", smudgeCommand.toString());
            // Without this, a native `git` invocation against this repo (outside the plugin) would
            // silently fall back to unfiltered content if the replace binary is missing or fails.
            config.setBoolean("filter", name, "required", true);
            // JGit (i.e. the plugin) runs the replacement in-process instead of the native binary,
            // so filtering works on every OS/CPU. The native command above is only for plain `git`.
            config.setBoolean("filter", name, "useJGitBuiltin", true);
            registerBuiltin(name + "/clean", fileSecrets, true, stripDate);
            registerBuiltin(name + "/smudge", fileSecrets, false, false);
        }

        config.save();
    }

    /**
     * Copies the platform's replace executable out of the plugin jar into plugins/MineCICD/tools
     * if it isn't already there, and (re-)asserts the executable bit on non-Windows platforms.
     * The bit is checked unconditionally, not just on first copy, so upgrades from older plugin
     * versions that copied the binary without it get repaired.
     */
    private static void ensureReplaceExecutableInstalled() throws IOException {
        File dataDir = MineCICD.plugin.getDataFolder();
        File toolsDir = new File(dataDir, "tools");
        if (!toolsDir.exists()) {
            toolsDir.mkdirs();
        }

        String resourceName = SystemUtils.IS_OS_WINDOWS ? "windows-replace.exe" : "linux-replace.exe";
        File replaceExecutable = new File(toolsDir, resourceName);

        if (!replaceExecutable.exists()) {
            InputStream is = MineCICD.plugin.getResource(resourceName);
            if (is == null) {
                throw new IOException("Could not load the MineCICD replace executable");
            }
            Files.copy(is, replaceExecutable.toPath());
        }

        if (!SystemUtils.IS_OS_WINDOWS) {
            if (!replaceExecutable.setExecutable(true, false)) {
                throw new IOException("Could not mark " + replaceExecutable.getAbsolutePath() + " as executable. " +
                        "Secret filtering will fail until this file has the executable bit set.");
            }
        }
    }

    public GitSecret(String identifier, String file, String secret) {
        this.identifier = identifier;
        this.file = file;
        this.secret = secret;
    }

    public String identifier;
    public String file;
    public String secret;
}