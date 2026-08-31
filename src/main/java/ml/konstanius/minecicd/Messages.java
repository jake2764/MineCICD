package ml.konstanius.minecicd;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.logging.Level;
import java.util.regex.Pattern;

public abstract class Messages {
    public static HashMap<String, String> messages = new HashMap<>();

    /** Legacy '&'-code marker: if a message still contains these it is a pre-MiniMessage custom file. */
    private static final Pattern LEGACY_CODE = Pattern.compile("&[0-9a-fk-or]");

    public static String getMessage(String message, boolean prefixed) {
        String msg = messages.getOrDefault(message, message);
        if (prefixed) {
            String prefix = messages.getOrDefault("prefix", "");
            msg = prefix + msg;

            msg = msg.replace("{prefix}", prefix);
        }

        return msg;
    }

    public static String getMessage(String message, boolean prefixed, Map<String, String> variables) {
        String msg = getMessage(message, prefixed);

        for (String key : variables.keySet()) {
            msg = msg.replace("{" + key + "}", variables.get(key));
        }

        return msg;
    }

    public static String getCleanMessage(String message, boolean prefixed) {
        String msg = getMessage(message, prefixed);
        msg = msg.replaceAll("(&[0-9a-fk-or])", "");
        return msg;
    }

    public static String getCleanMessage(String message,boolean prefixed,  Map<String, String> variables) {
        String msg = getMessage(message, prefixed, variables);
        msg = msg.replaceAll("(&[0-9a-fk-or])", "");
        return msg;
    }

    public static Component getRichMessage(String message, boolean prefixed) {
        String fullMsg = getMessage(message, prefixed);
        return messageToComponent(fullMsg);
    }

    public static Component getRichMessage(String message, boolean prefixed, Map<String, String> variables) {
        String fullMsg = getMessage(message, prefixed, variables);
        return messageToComponent(fullMsg);
    }

    /**
     * Parses a raw message string into an Adventure {@link Component}.
     * <p>
     * The bundled {@code messages.yml} is authored in MiniMessage tags. Users who customised their
     * on-disk {@code messages.yml} before the migration still have '&'-coded strings; those are
     * detected here and routed through the legacy serializer so their colours keep rendering.
     */
    public static Component messageToComponent(String message) {
        if (LEGACY_CODE.matcher(message).find()) {
            return LegacyComponentSerializer.legacyAmpersand().deserialize(message);
        }
        return MiniMessage.miniMessage().deserialize(message);
    }

    public static void loadMessages() {
        try {
            messages.clear();
            YamlConfiguration pluginMessagesResource = new YamlConfiguration();
            pluginMessagesResource.load(new InputStreamReader(Objects.requireNonNull(MineCICD.plugin.getResource("messages.yml")), StandardCharsets.UTF_8));

            File pluginMessagesFile = new File(MineCICD.plugin.getDataFolder().getAbsolutePath(), "messages.yml");
            if (!pluginMessagesFile.exists()) {
                MineCICD.plugin.saveResource("messages.yml", false);
            }

            FileConfiguration messagesConfig = new YamlConfiguration();
            messagesConfig.load(pluginMessagesFile);

            for (String key : messagesConfig.getKeys(false)) {
                Object value = messagesConfig.get(key);
                if (value instanceof String) {
                    messages.put(key, (String) value);
                } else if (value instanceof ArrayList) {
                    ArrayList<String> list = (ArrayList<String>) value;
                    StringBuilder builder = new StringBuilder();
                    for (int i = 0; i < list.size(); i++) {
                        builder.append(list.get(i));
                        if (i < list.size() - 1) {
                            builder.append("\n");
                        }
                    }
                    messages.put(key, builder.toString());
                } else {
                    MineCICD.log("Invalid message format at key: " + key, Level.WARNING);
                }
            }

            // check if any keys are missing
            for (String key : pluginMessagesResource.getKeys(false)) {
                if (!messages.containsKey(key)) {
                    MineCICD.log("Missing message key: " + key, Level.WARNING);
                    messages.put(key, pluginMessagesResource.getString(key));
                }
            }
        } catch (IOException | InvalidConfigurationException e) {
            MineCICD.log("Failed to load messages", Level.SEVERE);
            MineCICD.logError(e);
        }
    }
}
