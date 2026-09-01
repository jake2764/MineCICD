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
     * there is no single main thread to hop onto. Runs the callable on the global region scheduler and
     * completes the returned future with its result (or exception).
     * <p>
     * <b>Invariant: every caller must already be running on an async-scheduler worker</b> - i.e. inside a
     * {@link #runAsync(Runnable)} body - and never on a region thread, the global thread, or (on regular
     * Paper) the main server thread. Only such a caller may safely block on the returned future's
     * {@code .get()}: blocking from a region/global tick thread while waiting on a task queued to the
     * global scheduler deadlocks that tick loop forever, with no exception thrown - the task can never
     * run because the thread that would run it is parked in {@code .get()}. This is a convention each
     * call site must uphold; it is <b>not enforced by the compiler</b>.
     * <p>
     * As a defensive backstop, this method checks the calling thread on entry and throws
     * {@link IllegalStateException} rather than handing back a future that could only ever deadlock. A
     * loud, immediate crash is strictly better than a silently hung thread.
     *
     * @throws IllegalStateException if called from a region thread, the global thread, or the main
     *                               server thread (i.e. anything other than an async-scheduler worker)
     */
    public static <T> CompletableFuture<T> callGlobal(Callable<T> task) {
        if (Bukkit.isPrimaryThread() || Bukkit.isGlobalTickThread()) {
            throw new IllegalStateException(
                    "FoliaScheduler.callGlobal() was called from tick thread '" + Thread.currentThread().getName()
                            + "'. Blocking on its result would deadlock that region/global tick loop forever "
                            + "(no exception, just a stopped thread). callGlobal() must only be called from an "
                            + "async-scheduler worker - i.e. from inside a FoliaScheduler.runAsync(...) body.");
        }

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