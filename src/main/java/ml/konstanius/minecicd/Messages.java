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

    /**
     * Placeholder names that carry genuinely arbitrary, untrusted freeform text - git commit messages and
     * exception text - as opposed to placeholders like {@code changes}, which the plugin itself builds using
     * intentional MiniMessage tags (mixed with untrusted fragments already handled at the point they're built
     * in, e.g. diff paths). Escaping every substituted value indiscriminately would neutralise those
     * intentional tags along with it, so only placeholders that carry untrusted text are listed.
     */
    private static final java.util.Set<String> ESCAPED_PLACEHOLDERS = java.util.Set.of("message", "error", "author", "change", "line", "file");

    public static String getMessage(String message, boolean prefixed, Map<String, String> variables) {
        String msg = getMessage(message, prefixed);
        boolean legacy = isLegacyTemplate(message, prefixed);

        for (String key : variables.keySet()) {
            String value = variables.get(key);
            // {message}/{error} carry arbitrary commit-message/exception text. If the destination is
            // MiniMessage, escape '<' in the substituted VALUE so it can't be read as tag-open syntax -
            // '\<' renders as a literal '<'. '>' needs no escaping: MiniMessage only treats it specially
            // while closing an already-open tag, so with '<' escaped a lone '>' is inert and passes through
            // literally on its own (escaping it anyway would leave a stray, unconsumed backslash - MiniMessage
            // has no '\>' escape). The legacy '&'-code format has no equivalent escape convention, so this
            // only applies on the MiniMessage side; see isLegacyTemplate.
            if (!legacy && value != null && ESCAPED_PLACEHOLDERS.contains(key)) {
                value = escape(value);
            }
            msg = msg.replace("{" + key + "}", value);
        }

        return msg;
    }

    /** Makes untrusted text (commit messages, author names, file paths) literal inside a MiniMessage template. */
    public static String escape(String text) {
        return text.replace("<", "\\<");
    }

    public static Component getRichMessage(String message, boolean prefixed) {
        String fullMsg = getMessage(message, prefixed);
        return messageToComponent(fullMsg, isLegacyTemplate(message, prefixed));
    }

    public static Component getRichMessage(String message, boolean prefixed, Map<String, String> variables) {
        String fullMsg = getMessage(message, prefixed, variables);
        return messageToComponent(fullMsg, isLegacyTemplate(message, prefixed));
    }

    /**
     * Whether the raw, unsubstituted template stored for {@code key} (and the {@code prefix} template too,
     * if {@code prefixed}) is legacy '&'-coded.
     * <p>
     * Decided from authored template content only - the on-disk {@code messages.yml}, before any
     * {@code {placeholder}} substitution - never from the assembled/substituted string. Substituted values
     * (commit messages, exception text) can legitimately contain a literal '&'-code; deciding from the
     * template instead of the final string keeps that content from being able to flip which serializer runs,
     * which is what let a stray '&' silently reroute an otherwise-MiniMessage message through the legacy
     * serializer (raw {@code <tag>} text shown to players) before this was hardened.
     */
    public static boolean isLegacyTemplate(String key, boolean prefixed) {
        if (LEGACY_CODE.matcher(messages.getOrDefault(key, key)).find()) {
            return true;
        }
        return prefixed && LEGACY_CODE.matcher(messages.getOrDefault("prefix", "")).find();
    }

    /**
     * Parses a message string into an Adventure {@link Component}, using the already-decided {@code legacy}
     * format (see {@link #isLegacyTemplate}) rather than re-detecting from {@code message}'s content.
     * <p>
     * The bundled {@code messages.yml} is authored in MiniMessage tags. Users who customised their on-disk
     * {@code messages.yml} before the migration still have '&'-coded strings; those are routed through the
     * legacy serializer so their colours keep rendering.
     */
    public static Component messageToComponent(String message, boolean legacy) {
        if (legacy) {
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
