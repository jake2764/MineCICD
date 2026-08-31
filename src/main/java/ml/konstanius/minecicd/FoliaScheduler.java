package ml.konstanius.minecicd;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import static ml.konstanius.minecicd.MineCICD.plugin;

/**
 * Thin wrappers around Paper/Folia's regionized scheduler APIs (GlobalRegionScheduler, AsyncScheduler,
 * Entity#getScheduler()), which replace org.bukkit.scheduler.BukkitScheduler (Bukkit.getScheduler()) -
 * unusable on Folia since there is no single main/server thread. See FOLIA-PORT.md Group 3.
 * <p>
 * On regular Paper these run near-immediately via Paper's own shim, so behavior there is unchanged;
 * on Folia/CanvasMC they land on the correct scheduler bucket for the kind of work being done.
 */
public abstract class FoliaScheduler {
    /** Genuinely async work (I/O, git) with no thread-affinity requirement. */
    public static void runAsync(Runnable task) {
        Bukkit.getAsyncScheduler().runNow(plugin, scheduledTask -> task.run());
    }

    /** Non-location-bound global actions (console commands, shutdown, reload). */
    public static void runGlobal(Runnable task) {
        Bukkit.getGlobalRegionScheduler().run(plugin, scheduledTask -> task.run());
    }

    /**
     * Replaces the old {@code callSyncMethod(...).get()} pattern - Folia has no direct equivalent, since
     * there is no single main thread to hop onto. Runs the callable on the global scheduler and completes
     * the returned future with its result (or exception).
     * <p>
     * Only block on the returned future's {@code .get()} from a thread that is <b>not</b> itself a
     * region/global thread - blocking from inside a scheduler thread while waiting on a task queued to
     * that same scheduler can self-deadlock.
     */
    public static <T> CompletableFuture<T> callGlobal(Callable<T> task) {
        CompletableFuture<T> future = new CompletableFuture<>();
        Bukkit.getGlobalRegionScheduler().run(plugin, scheduledTask -> {
            try {
                future.complete(task.call());
            } catch (Throwable t) {
                future.completeExceptionally(t);
            }
        });
        return future;
    }

    /** Per-player work (messages, boss-bar attach) - each player may be owned by a different region. */
    public static void runForPlayer(Player player, Consumer<Player> task) {
        player.getScheduler().run(plugin, scheduledTask -> task.accept(player), null);
    }
}