package ml.konstanius.minecicd;

import net.kyori.adventure.bossbar.BossBar;
import org.bukkit.Bukkit;

import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.Scanner;
import java.util.logging.Level;

import static ml.konstanius.minecicd.Messages.getMessage;
import static ml.konstanius.minecicd.MineCICD.plugin;

public abstract class Script {
    public static void loadDefaultScript() {
        File scriptsDir = new File(plugin.getDataFolder(), "scripts");
        File exampleScriptFile = new File(scriptsDir, "example_script.sh");
        if (exampleScriptFile.exists()) return;
        exampleScriptFile.getParentFile().mkdirs();

        InputStreamReader reader = new InputStreamReader(Objects.requireNonNull(MineCICD.plugin.getResource("example_script.sh")), StandardCharsets.UTF_8);

        Scanner scanner = new Scanner(reader);
        try {
            Files.write(exampleScriptFile.toPath(), scanner.useDelimiter("\\A").next().getBytes());
        } catch (IOException e) {
            MineCICD.log("Failed to write example_script.txt", Level.SEVERE);
            MineCICD.logError(e);
        }
    }

    public static void run(String script) throws Exception {
        boolean ownsBusy = MineCICD.busyLock.compareAndSet(false, true);

        String bar = MineCICD.addBar(Messages.getRichMessage("bossbar-script", true), BossBar.Color.BLUE, BossBar.Overlay.PROGRESS);
        try {
            File scriptsFolder = new File(plugin.getDataFolder(), "scripts");
            File scriptFile = new File(scriptsFolder, script + ".sh");

            List<String> lines = Files.readAllLines(scriptFile.toPath().toAbsolutePath());

            // Runs on the caller's async thread: "! " programs block only this thread, never a tick
            // thread (a slow one used to freeze the server and could trip the watchdog). Console lines
            // still hop to the global scheduler, since dispatchCommand must run there.
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                if (line.startsWith("#")) {
                    continue;
                }

                String error = null;
                try {
                    if (line.startsWith("! ")) {
                        ProcessBuilder b = new ProcessBuilder(line.substring(2).split(" "));
                        b.inheritIO();
                        int code = b.start().waitFor();
                        if (code != 0) error = "Exited with exit code " + code;
                    } else {
                        FoliaScheduler.callGlobal(() -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), line)).get();
                    }
                } catch (Exception e) {
                    error = String.valueOf(e.getMessage());
                }

                if (error != null) {
                    int lineNo = i + 1;
                    String finalError = error;
                    throw new Exception(getMessage("script-error-console", true, new HashMap<String, String>() {{
                        put("script", script);
                        put("line", String.valueOf(lineNo));
                        put("command", line);
                        put("error", finalError);
                    }}));
                }
            }

            MineCICD.changeBar(bar, Messages.getRichMessage("bossbar-script-success", true), BossBar.Color.GREEN, BossBar.Overlay.PROGRESS);
            MineCICD.removeBar(bar, Config.getInt("bossbar.duration"));
        } catch (Exception e) {
            MineCICD.changeBar(bar, Messages.getRichMessage("bossbar-script-failed", true), BossBar.Color.RED, BossBar.Overlay.NOTCHED_12);
            MineCICD.removeBar(bar, Config.getInt("bossbar.duration"));
            throw e;
        } finally {
            if (ownsBusy) {
                MineCICD.busyLock.set(false);
            }
        }
    }
}
