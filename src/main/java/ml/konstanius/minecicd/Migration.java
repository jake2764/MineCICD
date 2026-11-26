package ml.konstanius.minecicd;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.logging.Level;

public class Migration {
    public static void migrate() throws IOException, InvalidConfigurationException {
        int fileConfigVersion = MineCICD.config.getInt("version");

        YamlConfiguration pluginConfig = new YamlConfiguration();
        pluginConfig.load(new InputStreamReader(Objects.requireNonNull(MineCICD.plugin.getResource("config.yml")), StandardCharsets.UTF_8));
        int pluginConfigVersion = pluginConfig.getInt("version");

        if (fileConfigVersion < pluginConfigVersion) {
            if (fileConfigVersion < 20200) {
                MineCICD.log("MineCICD cannot self migrate from PRE-2.2.0 Versions.", Level.SEVERE);
                MineCICD.log("Please change or regenerate your .gitignore file (See https://github.com/Konstanius/MineCICD/blob/master/src/main/resources/.gitignore)", Level.SEVERE);
                MineCICD.log("Then delete the config.yml and restart the server.", Level.SEVERE);
                MineCICD.log("MineCICD will now disable itself.", Level.SEVERE);
                MineCICD.plugin.getPluginLoader().disablePlugin(MineCICD.plugin);
                return;
            }

            if (fileConfigVersion < 20201) {
                // no migration changes needed, just update the version
                MineCICD.config.set("version", 20201);
                MineCICD.plugin.saveConfig();
            }

            if (fileConfigVersion < 20202) {
                // New "auto-commit" option. Write it into the existing file (ignoreDefault = true, so a
                // value already set by the user is left alone) and default it to the historical behaviour
                // (add/remove commit and push immediately).
                if (!MineCICD.config.contains("auto-commit", true)) {
                    MineCICD.config.set("auto-commit", true);
                }
                MineCICD.config.set("version", 20202);
                MineCICD.plugin.saveConfig();
            }

            if (fileConfigVersion < 20203) {
                // New "webhooks.secret" (3.2.1). Written empty so admins see the option; empty = no signature
                // check, the old behaviour.
                if (!MineCICD.config.contains("webhooks.secret", true)) {
                    MineCICD.config.set("webhooks.secret", "");
                    MineCICD.config.setComments("webhooks.secret", List.of(
                            "Shared secret: put the same value in the webhook's \"Secret\" field on GitHub. Requests without a",
                            "valid X-Hub-Signature-256 are then rejected. Empty = no check (anyone who can reach the port can trigger a pull)."));
                }
                MineCICD.config.set("version", 20203);
                MineCICD.plugin.saveConfig();
            }
        }
    }
}
