package basementhost.randomchad;

import org.bukkit.Material;
import org.bukkit.plugin.Plugin;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Async visibility planner.
 *
 * Stage 1 moved geometry/diff work off the server thread.
 * Stage 2 additionally supports OcclusionSnapshot-based LOOSE LOS. The snapshot
 * itself is built on the server thread using Bukkit block reads; the worker only
 * ray-marches over immutable BlockKey sets.
 */
public final class AsyncVisibilityEngine implements AutoCloseable {
    private final Plugin plugin;
    private final ExecutorService executor;
    private final AtomicInteger queuedJobs = new AtomicInteger(0);
    private volatile boolean closed = false;

    public AsyncVisibilityEngine(Plugin plugin, int workerThreads) {
        this.plugin = plugin;
        int threads = Math.max(1, workerThreads);
        this.executor = Executors.newFixedThreadPool(threads, new NamedThreadFactory());
    }

    public boolean submitBlockPlan(PlayerSnapshot player,
                                   int generation,
                                   List<BlockTargetSnapshot> targets,
                                   ScanConfig config,
                                   OcclusionSnapshot occlusionSnapshot,
                                   int maxQueuedJobs,
                                   Consumer<BlockVisibilityPlan> syncCallback) {
        if (closed) return false;
        if (targets == null || targets.isEmpty()) {
            syncCallback.accept(new BlockVisibilityPlan(
                    player.playerId(), generation, System.currentTimeMillis(),
                    Collections.emptySet(), Collections.emptySet(), Collections.emptySet(), 0, 0, 0
            ));
            return true;
        }

        int queued = queuedJobs.incrementAndGet();
        if (queued > maxQueuedJobs) {
            queuedJobs.decrementAndGet();
            return false;
        }

        executor.execute(() -> {
            try {
                BlockVisibilityPlan plan = computeBlockPlan(player, generation, targets, config, occlusionSnapshot);
                if (!closed) {
                    plugin.getServer().getScheduler().runTask(plugin, () -> syncCallback.accept(plan));
                }
            } catch (Throwable t) {
                plugin.getLogger().warning("AntiPie async visibility job failed: " + t.getMessage());
                if (!closed) {
                    BlockVisibilityPlan empty = new BlockVisibilityPlan(
                            player.playerId(), generation, System.currentTimeMillis(),
                            Collections.emptySet(), Collections.emptySet(), Collections.emptySet(), 0, 0, 0
                    );
                    plugin.getServer().getScheduler().runTask(plugin, () -> syncCallback.accept(empty));
                }
            } finally {
                queuedJobs.decrementAndGet();
            }
        });
        return true;
    }

    private BlockVisibilityPlan computeBlockPlan(PlayerSnapshot player,
                                                 int generation,
                                                 List<BlockTargetSnapshot> targets,
                                                 ScanConfig config,
                                                 OcclusionSnapshot occlusionSnapshot) {
        Set<BlockKey> toMask = new HashSet<>();
        Set<BlockKey> toReveal = new HashSet<>();
        Set<BlockKey> needsSyncLos = new HashSet<>();

        double closeSq = config.closeRevealRadius() * config.closeRevealRadius();
        double maxSq = config.maxDistance() * config.maxDistance();
        int asyncLosResolved = 0;
        int asyncLosUnknown = 0;
        int asyncLosBlocked = 0;

        for (BlockTargetSnapshot target : targets) {
            double dx = target.centerX() - player.eyeX();
            double dy = target.centerY() - player.eyeY();
            double dz = target.centerZ() - player.eyeZ();
            double distSq = dx * dx + dy * dy + dz * dz;

            if (distSq <= closeSq) {
                if (target.currentlyMasked()) toReveal.add(target.key());
                continue;
            }

            if (target.nonTileTarget() && "DISTANCE_ONLY".equalsIgnoreCase(config.nonTileVisibilityMode())) {
                if (nonTileDistanceVisible(player, target, config)) {
                    if (target.currentlyMasked()) toReveal.add(target.key());
                } else if (!target.currentlyMasked()) {
                    toMask.add(target.key());
                }
                continue;
            }

            if (distSq > maxSq) {
                // Anti-ESP safety: out-of-range does not mean visible. Do not
                // reveal real block states just because the player stepped outside
                // the active scan range; the client may still keep the chunk loaded.
                continue;
            }

            if (!config.useLineOfSight()) {
                if (target.currentlyMasked()) toReveal.add(target.key());
                continue;
            }

            if (!insideViewCone(player, dx, dy, dz, config.fieldOfViewDegrees())) {
                if (!target.currentlyMasked()) toMask.add(target.key());
                continue;
            }

            if (canUseAsyncLos(player, config, occlusionSnapshot)) {
                OcclusionSnapshot.Result result = occlusionSnapshot.looseVisibleToBlock(player, target, config);
                if (result == OcclusionSnapshot.Result.VISIBLE) {
                    asyncLosResolved++;
                    if (target.currentlyMasked()) toReveal.add(target.key());
                    continue;
                }
                if (result == OcclusionSnapshot.Result.BLOCKED) {
                    asyncLosResolved++;
                    asyncLosBlocked++;
                    if (!target.currentlyMasked()) toMask.add(target.key());
                    continue;
                }

                asyncLosUnknown++;
                if (config.occlusionUnknownFallbackSync()) {
                    needsSyncLos.add(target.key());
                } else if (!target.currentlyMasked()) {
                    // Safe anti-ESP fallback: when the snapshot is incomplete and
                    // sync fallback is disabled, prefer hiding over revealing.
                    toMask.add(target.key());
                }
                continue;
            }

            // Strict mode or no snapshot available: precise blocker checks still
            // need the sync Bukkit path. To reduce main-thread cost, AntiPie can
            // conservatively mask previously-unmasked in-view targets first and
            // reserve expensive sync LOS for targets that are already masked and
            // may need to be revealed. This favors anti-ESP safety and prevents
            // newly loaded real blocks from staying visible while waiting for a
            // LOS budget slot.
            if (config.conservativeInitialMask() && !target.currentlyMasked()) {
                toMask.add(target.key());
            } else {
                needsSyncLos.add(target.key());
            }
        }

        return new BlockVisibilityPlan(
                player.playerId(),
                generation,
                System.currentTimeMillis(),
                toMask,
                toReveal,
                needsSyncLos,
                asyncLosResolved,
                asyncLosUnknown,
                asyncLosBlocked
        );
    }

    private static boolean nonTileDistanceVisible(PlayerSnapshot player, BlockTargetSnapshot target, ScanConfig config) {
        double dx = target.centerX() - player.eyeX();
        double dz = target.centerZ() - player.eyeZ();
        double horizontal = config.nonTileRevealHorizontalRadius();
        if ((dx * dx + dz * dz) > horizontal * horizontal) return false;

        double vertical = Math.abs(target.centerY() - player.eyeY());
        return vertical <= config.nonTileRevealVerticalRadius();
    }

    private static boolean canUseAsyncLos(PlayerSnapshot player, ScanConfig config, OcclusionSnapshot snapshot) {
        return config.asyncLosEnabled()
                && snapshot != null
                && snapshot.worldId().equals(player.worldId())
                && "LOOSE".equalsIgnoreCase(config.lineOfSightMode());
    }

    private static boolean insideViewCone(PlayerSnapshot player, double dx, double dy, double dz, double fovDegrees) {
        if (fovDegrees >= 360.0D) return true;
        double lenSq = dx * dx + dy * dy + dz * dz;
        if (lenSq <= 0.000001D) return true;

        double invLen = 1.0D / Math.sqrt(lenSq);
        double dot = (dx * invLen * player.dirX())
                + (dy * invLen * player.dirY())
                + (dz * invLen * player.dirZ());
        double threshold = Math.cos(Math.toRadians(Math.max(1.0D, fovDegrees) * 0.5D));
        return dot >= threshold;
    }

    public int queuedJobs() {
        return queuedJobs.get();
    }

    @Override
    public void close() {
        closed = true;
        executor.shutdownNow();
        try {
            executor.awaitTermination(2L, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        queuedJobs.set(0);
    }

    private static final class NamedThreadFactory implements ThreadFactory {
        private final AtomicInteger counter = new AtomicInteger(1);

        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, "AntiPie-Visibility-" + counter.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        }
    }

    public record PlayerSnapshot(UUID playerId, UUID worldId,
                                 double eyeX, double eyeY, double eyeZ,
                                 double dirX, double dirY, double dirZ) {}

    public record BlockTargetSnapshot(BlockKey key,
                                      double centerX, double centerY, double centerZ,
                                      Material material,
                                      boolean nonTileTarget,
                                      boolean currentlyMasked) {}

    public record ScanConfig(boolean useLineOfSight,
                             String lineOfSightMode,
                             double closeRevealRadius,
                             double maxDistance,
                             double fieldOfViewDegrees,
                             boolean asyncLosEnabled,
                             boolean occlusionUnknownFallbackSync,
                             boolean conservativeInitialMask,
                             int looseLosSamplesPerAxis,
                             double looseLosStep,
                             String nonTileVisibilityMode,
                             double nonTileRevealHorizontalRadius,
                             int nonTileRevealVerticalRadius) {}

    public record BlockVisibilityPlan(UUID playerId,
                                      int generation,
                                      long createdAtMillis,
                                      Set<BlockKey> toMask,
                                      Set<BlockKey> toReveal,
                                      Set<BlockKey> needsSyncLos,
                                      int asyncLosResolved,
                                      int asyncLosUnknown,
                                      int asyncLosBlocked) {}
}
