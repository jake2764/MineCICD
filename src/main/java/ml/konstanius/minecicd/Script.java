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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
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

            final AtomicInteger result = new AtomicInteger(-1);
            final AtomicReference<String> output = new AtomicReference<>("");
            FoliaScheduler.runGlobal(() -> {
                try {
                    for (int i = 0; i < lines.size(); i++) {
                        String line = lines.get(i);
                        if (line.startsWith("#")) {
                            continue;
                        }

                        if (line.startsWith("! ")) {
                            try {
                                ProcessBuilder b = new ProcessBuilder(line.substring(2).split(" "));
                                b.inheritIO();
                                Process p = b.start();
                                result.set(p.waitFor());
                            } catch (Exception e) {
                                int finalI = i;
                                output.set(getMessage(
                                        "script-error-console",
                                        true,
                                        new HashMap<String, String>() {{
                                            put("script", script);
                                            put("line", String.valueOf(finalI + 1));
                                            put("command", line);
                                            put("error", e.getMessage());
                                        }}
                                ));
                                result.set(1);
                                break;
                            }
                        } else {
                            try {
                                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), line);
                                result.set(0);
                            } catch (Exception e) {
                                int finalI = i;
                                output.set(getMessage(
                                        "script-error-console",
                                        true,
                                        new HashMap<String, String>() {{
                                            put("script", script);
                                            put("line", String.valueOf(finalI + 1));
                                            put("command", line);
                                            put("error", e.getMessage());
                                        }}
                                ));
                                result.set(1);
                            }
                            if (result.get() == 1) {
                                break;
                            }
                        }

                        if (result.get() != 0) {
                            int finalI = i;
                            output.set(getMessage(
                                    "script-error-console",
                                    true,
                                    new HashMap<String, String>() {{
                                        put("script", script);
                                        put("line", String.valueOf(finalI + 1));
                                        put("command", line);
                                        put("error", "Exited with exit code " + result.get());
                                    }}
                            ));
                            break;
                        }
                    }
                } catch (Exception e) {
                    MineCICD.logError(e);
                    output.set(e.getMessage());
                    result.set(1);
                } finally {
                    // a script with no runnable lines never sets result; without this the wait below spins forever
                    result.compareAndSet(-1, 0);
                }
            });

            while (result.get() == -1) {
                Thread.sleep(100);
            }

            if (result.get() != 0) {
                throw new Exception(output.get());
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
