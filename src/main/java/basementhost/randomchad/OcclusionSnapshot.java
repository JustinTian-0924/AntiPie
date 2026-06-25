package basementhost.randomchad;

import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Immutable blocker snapshot for async LOOSE LOS.
 *
 * Bukkit block reads are performed only while building this snapshot on the
 * server thread. Async workers then use plain sets of BlockKey values for ray
 * marching. Unknown coordinates are not guessed as passable; they return
 * UNKNOWN and are handled by the normal sync LOS fallback.
 */
public final class OcclusionSnapshot {
    private final UUID worldId;
    private final Set<BlockKey> knownBlocks;
    private final Set<BlockKey> blockerBlocks;
    private final long createdAtMillis;
    private final boolean budgetExhausted;
    private final int blockReads;
    private final int targetPathsPrepared;

    private OcclusionSnapshot(UUID worldId,
                              Set<BlockKey> knownBlocks,
                              Set<BlockKey> blockerBlocks,
                              long createdAtMillis,
                              boolean budgetExhausted,
                              int blockReads,
                              int targetPathsPrepared) {
        this.worldId = worldId;
        this.knownBlocks = Set.copyOf(knownBlocks);
        this.blockerBlocks = Set.copyOf(blockerBlocks);
        this.createdAtMillis = createdAtMillis;
        this.budgetExhausted = budgetExhausted;
        this.blockReads = blockReads;
        this.targetPathsPrepared = targetPathsPrepared;
    }

    public static OcclusionSnapshot build(Player player,
                                          AsyncVisibilityEngine.PlayerSnapshot playerSnapshot,
                                          List<AsyncVisibilityEngine.BlockTargetSnapshot> targets,
                                          AntiPieConfig config) {
        if (player == null || player.getWorld() == null || targets == null || targets.isEmpty()) {
            return null;
        }
        if (!config.asyncLosEnabled()) return null;
        if (!config.asyncOcclusionSnapshotEnabled()) return null;
        if (!config.useLineOfSight()) return null;
        if (!"LOOSE".equalsIgnoreCase(config.lineOfSightMode())) return null;

        SnapshotBuilder builder = new SnapshotBuilder(player.getWorld(), playerSnapshot, config);
        builder.prepare(targets);
        return builder.build();
    }

    public Result looseVisibleToBlock(AsyncVisibilityEngine.PlayerSnapshot player,
                                      AsyncVisibilityEngine.BlockTargetSnapshot target,
                                      AsyncVisibilityEngine.ScanConfig config) {
        if (player == null || target == null || config == null) return Result.UNKNOWN;
        if (!worldId.equals(player.worldId()) || !worldId.equals(target.key().worldId())) return Result.UNKNOWN;

        double[] offsets = sampleOffsets(config.looseLosSamplesPerAxis());
        boolean anyUnknown = false;

        for (double x : offsets) {
            for (double y : offsets) {
                for (double z : offsets) {
                    double targetX = target.key().x() + x;
                    double targetY = target.key().y() + y;
                    double targetZ = target.key().z() + z;
                    Result result = pathResult(player, target.key(), targetX, targetY, targetZ, config.looseLosStep());
                    if (result == Result.VISIBLE) return Result.VISIBLE;
                    if (result == Result.UNKNOWN) anyUnknown = true;
                }
            }
        }

        return anyUnknown ? Result.UNKNOWN : Result.BLOCKED;
    }

    private Result pathResult(AsyncVisibilityEngine.PlayerSnapshot player,
                              BlockKey targetKey,
                              double targetX,
                              double targetY,
                              double targetZ,
                              double stepSize) {
        double dx = targetX - player.eyeX();
        double dy = targetY - player.eyeY();
        double dz = targetZ - player.eyeZ();
        double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (distance <= 0.0001D) return Result.VISIBLE;

        double inv = 1.0D / distance;
        double dirX = dx * inv;
        double dirY = dy * inv;
        double dirZ = dz * inv;
        double step = Math.max(0.10D, stepSize);
        int iterations = Math.max(1, (int) Math.ceil(distance / step));

        for (int i = 1; i <= iterations; i++) {
            double travelled = Math.min(distance, i * step);
            int x = floorToBlock(player.eyeX() + dirX * travelled);
            int y = floorToBlock(player.eyeY() + dirY * travelled);
            int z = floorToBlock(player.eyeZ() + dirZ * travelled);
            BlockKey sampleKey = BlockKey.of(worldId, x, y, z);

            if (sampleKey.equals(targetKey)) return Result.VISIBLE;
            if (!knownBlocks.contains(sampleKey)) return Result.UNKNOWN;
            if (blockerBlocks.contains(sampleKey)) return Result.BLOCKED;
        }

        return Result.VISIBLE;
    }

    public UUID worldId() { return worldId; }
    public long createdAtMillis() { return createdAtMillis; }
    public boolean budgetExhausted() { return budgetExhausted; }
    public int blockReads() { return blockReads; }
    public int targetPathsPrepared() { return targetPathsPrepared; }
    public int knownBlockCount() { return knownBlocks.size(); }
    public int blockerBlockCount() { return blockerBlocks.size(); }

    public enum Result {
        VISIBLE,
        BLOCKED,
        UNKNOWN
    }

    private static final class SnapshotBuilder {
        private final World world;
        private final UUID worldId;
        private final AsyncVisibilityEngine.PlayerSnapshot player;
        private final AntiPieConfig config;
        private final Set<BlockKey> known = new HashSet<>();
        private final Set<BlockKey> blockers = new HashSet<>();
        private final int maxTargets;
        private final int maxReads;
        private int reads = 0;
        private int preparedTargets = 0;
        private boolean exhausted = false;

        private SnapshotBuilder(World world, AsyncVisibilityEngine.PlayerSnapshot player, AntiPieConfig config) {
            this.world = world;
            this.worldId = world.getUID();
            this.player = player;
            this.config = config;
            this.maxTargets = Math.max(1, config.asyncOcclusionMaxTargetsPerSnapshot());
            this.maxReads = Math.max(256, config.asyncOcclusionMaxBlockReadsPerSnapshot());
        }

        private void prepare(List<AsyncVisibilityEngine.BlockTargetSnapshot> targets) {
            double closeSq = config.closeRevealRadius() * config.closeRevealRadius();
            double maxSq = config.maxDistance() * config.maxDistance();

            for (AsyncVisibilityEngine.BlockTargetSnapshot target : targets) {
                if (preparedTargets >= maxTargets) {
                    exhausted = true;
                    return;
                }
                if (reads >= maxReads) {
                    exhausted = true;
                    return;
                }
                if (!worldId.equals(target.key().worldId())) continue;

                double dx = target.centerX() - player.eyeX();
                double dy = target.centerY() - player.eyeY();
                double dz = target.centerZ() - player.eyeZ();
                double distSq = dx * dx + dy * dy + dz * dz;
                if (distSq <= closeSq || distSq > maxSq) continue;
                if (!insideViewCone(player, dx, dy, dz, config.fieldOfViewDegrees())) continue;

                preparedTargets++;
                prepareTarget(target);
                if (exhausted) return;
            }
        }

        private void prepareTarget(AsyncVisibilityEngine.BlockTargetSnapshot target) {
            double[] offsets = sampleOffsets(config.looseLosSamplesPerAxis());
            for (double x : offsets) {
                for (double y : offsets) {
                    for (double z : offsets) {
                        double targetX = target.key().x() + x;
                        double targetY = target.key().y() + y;
                        double targetZ = target.key().z() + z;
                        preparePath(target.key(), targetX, targetY, targetZ);
                        if (exhausted) return;
                    }
                }
            }
        }

        private void preparePath(BlockKey targetKey, double targetX, double targetY, double targetZ) {
            double dx = targetX - player.eyeX();
            double dy = targetY - player.eyeY();
            double dz = targetZ - player.eyeZ();
            double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (distance <= 0.0001D) return;

            double inv = 1.0D / distance;
            double dirX = dx * inv;
            double dirY = dy * inv;
            double dirZ = dz * inv;
            double step = Math.max(0.10D, config.looseLosStep());
            int iterations = Math.max(1, (int) Math.ceil(distance / step));

            for (int i = 1; i <= iterations; i++) {
                double travelled = Math.min(distance, i * step);
                int x = floorToBlock(player.eyeX() + dirX * travelled);
                int y = floorToBlock(player.eyeY() + dirY * travelled);
                int z = floorToBlock(player.eyeZ() + dirZ * travelled);
                BlockKey sampleKey = BlockKey.of(worldId, x, y, z);

                if (sampleKey.equals(targetKey)) return;
                if (!readBlock(sampleKey, targetKey)) {
                    exhausted = true;
                    return;
                }
            }
        }

        private boolean readBlock(BlockKey sampleKey, BlockKey targetKey) {
            if (known.contains(sampleKey)) return true;
            if (reads >= maxReads) return false;

            known.add(sampleKey);
            reads++;

            if (sampleKey.y() < world.getMinHeight() || sampleKey.y() >= world.getMaxHeight()) {
                return true;
            }
            if (!world.isChunkLoaded(sampleKey.x() >> 4, sampleKey.z() >> 4)) {
                // Loaded chunks are a hard requirement for safe visibility. Leave
                // this coordinate unknown by removing it again so async LOS falls
                // back to the sync path instead of revealing through unloaded data.
                known.remove(sampleKey);
                reads--;
                return false;
            }

            Block block = world.getBlockAt(sampleKey.x(), sampleKey.y(), sampleKey.z());
            if (isLooseBlocker(block.getType(), sampleKey, targetKey, config)) {
                blockers.add(sampleKey);
            }
            return true;
        }

        private OcclusionSnapshot build() {
            return new OcclusionSnapshot(worldId, known, blockers, System.currentTimeMillis(), exhausted, reads, preparedTargets);
        }
    }

    private static boolean isLooseBlocker(Material type, BlockKey sampleKey, BlockKey targetKey, AntiPieConfig config) {
        if (type == null || type.isAir()) return false;
        if (sampleKey.equals(targetKey)) return false;
        if (config.looseLosIgnoreMaskMaterialsAsBlockers() && config.isMaskTarget(type)) return false;
        return type.isOccluding();
    }

    private static boolean insideViewCone(AsyncVisibilityEngine.PlayerSnapshot player, double dx, double dy, double dz, double fovDegrees) {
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

    private static double[] sampleOffsets(int samplesPerAxis) {
        int count = Math.max(1, Math.min(5, samplesPerAxis));
        if (count == 1) return new double[] {0.50D};
        if (count == 2) return new double[] {0.25D, 0.75D};
        if (count == 3) return new double[] {0.20D, 0.50D, 0.80D};
        if (count == 4) return new double[] {0.15D, 0.38D, 0.62D, 0.85D};
        return new double[] {0.10D, 0.30D, 0.50D, 0.70D, 0.90D};
    }

    private static int floorToBlock(double value) {
        int i = (int) value;
        return value < i ? i - 1 : i;
    }
}
