package ml.konstanius.minecicd;

import org.apache.commons.io.FileUtils;
import org.apache.commons.lang3.SystemUtils;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.*;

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
        if (!secretsFile.exists()) {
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

        FileConfiguration secretsConfig = new YamlConfiguration();
        secretsConfig.load(secretsFile);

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

                secretsList.add(new GitSecret(secretIdentifier, filePath, secret));
            }
            secrets.put(filePath, secretsList);
        }

        return secrets;
    }

    public static void configureGitSecretFiltering(HashMap<String, ArrayList<GitSecret>> secrets) throws IOException {
        File gitConfigFile = new File(new File(".", ".git"), "config");
        if (!GitUtils.activeRepoExists()) {
            return;
        }

        File gitAttributesFile = new File(".", ".gitattributes");
        if (gitAttributesFile.exists()) {
            FileUtils.deleteQuietly(gitAttributesFile);
        }

        StringBuilder gitAttributesContent = new StringBuilder();
        for (String filePath : secrets.keySet()) {
            gitAttributesContent.append(filePath).append(" filter=").append(filePath).append("\n");
        }
        Files.write(gitAttributesFile.toPath(), gitAttributesContent.toString().getBytes());

        ArrayList<String> gitConfigLines = new ArrayList<>(Files.readAllLines(gitConfigFile.toPath()));
        boolean inFilterSection = false;
        for (int i = 0; i < gitConfigLines.size(); i++) {
            String line = gitConfigLines.get(i);
            if (line.contains("[filter")) {
                inFilterSection = true;
            } else if (inFilterSection && line.contains("[")) {
                inFilterSection = false;
            }
            if (inFilterSection) {
                gitConfigLines.remove(i);
                i--;
            }
        }

        if (!secrets.isEmpty()) {
            ensureReplaceExecutableInstalled();
        }

        for (String filePath : secrets.keySet()) {
            if (secrets.get(filePath).isEmpty()) {
                continue;
            }

            gitConfigLines.add("[filter \"" + filePath + "\"]");

            StringBuilder cleanCommand = new StringBuilder("\tclean = ");
            StringBuilder smudgeCommand = new StringBuilder("\tsmudge = ");
            if (SystemUtils.IS_OS_WINDOWS) {
                cleanCommand.append(".\\\\plugins\\\\MineCICD\\\\tools\\\\windows-replace.exe");
                smudgeCommand.append(".\\\\plugins\\\\MineCICD\\\\tools\\\\windows-replace.exe");
            } else {
                cleanCommand.append("./plugins/MineCICD/tools/linux-replace.exe");
                smudgeCommand.append("./plugins/MineCICD/tools/linux-replace.exe");
            }

            for (GitSecret secret : secrets.get(filePath)) {
                String base64Secret = Base64.getEncoder().encodeToString(secret.secret.getBytes());
                String base64Identifier = Base64.getEncoder().encodeToString(("{{" + secret.identifier + "}}").getBytes());

                cleanCommand.append(" ").append(base64Secret).append(" ").append(base64Identifier);
                smudgeCommand.append(" ").append(base64Identifier).append(" ").append(base64Secret);
            }

            gitConfigLines.add(cleanCommand.toString());
            gitConfigLines.add(smudgeCommand.toString());
            // Without this, a native `git` invocation against this repo (outside the plugin) would
            // silently fall back to unfiltered content if the replace binary is missing or fails.
            gitConfigLines.add("\trequired = true");
        }

        gitConfigLines.add("");

        Files.write(gitConfigFile.toPath(), gitConfigLines);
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