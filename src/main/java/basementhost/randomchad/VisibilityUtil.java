package basementhost.randomchad;

import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;

public final class VisibilityUtil {
    private static final Map<BlockVisibilityCacheKey, CachedVisibility> BLOCK_VISIBILITY_CACHE = new HashMap<>();
    private static long lastCacheCleanupMillis = 0L;

    private VisibilityUtil() {}

    public static void clearCache() {
        BLOCK_VISIBILITY_CACHE.clear();
        lastCacheCleanupMillis = 0L;
    }

    /**
     * BlockEntity visibility check.
     *
     * STRICT mode:
     *   A ray must reach the target block or hit the target block itself.
     *
     * LOOSE mode:
     *   The block only needs to be inside the player's view cone and there must
     *   be no full occluding wall between the player and one sampled point of
     *   the target block. This is intentionally more forgiving than Bukkit's
     *   collision ray trace, because rayTraceBlocks() can be too strict around
     *   chests, barrels, signs, lecterns, partial blocks, and narrow windows.
     */
    public static boolean visibleToBlock(Player player, Block targetBlock, AntiPieConfig config) {
        if (player == null || targetBlock == null) return false;
        if (!player.getWorld().equals(targetBlock.getWorld())) return false;

        Location eye = player.getEyeLocation();
        Location center = targetBlock.getLocation().toCenterLocation();
        double distanceSquared = eye.distanceSquared(center);
        double close = config.closeRevealRadius();
        double max = config.maxDistance();

        if (distanceSquared <= close * close) return true;
        if (distanceSquared > max * max) return false;
        if (!config.useLineOfSight()) return true;

        long ttlMillis = config.blockVisibilityCacheTtlMillis();
        if (ttlMillis > 0L) {
            long now = System.currentTimeMillis();
            BlockVisibilityCacheKey key = BlockVisibilityCacheKey.of(player, targetBlock);
            CachedVisibility cached = BLOCK_VISIBILITY_CACHE.get(key);
            if (cached != null && now - cached.createdAtMillis <= ttlMillis) {
                return cached.visible;
            }

            boolean visible = computeVisibleToBlock(player, targetBlock, config, eye);
            BLOCK_VISIBILITY_CACHE.put(key, new CachedVisibility(visible, now));
            cleanupCacheIfNeeded(now, ttlMillis);
            return visible;
        }

        return computeVisibleToBlock(player, targetBlock, config, eye);
    }

    private static boolean computeVisibleToBlock(Player player, Block targetBlock, AntiPieConfig config, Location eye) {
        String mode = config.lineOfSightMode();
        if ("STRICT".equalsIgnoreCase(mode)) {
            return strictRayCanReachTargetBlock(player, targetBlock);
        }

        // Loose mode: first make sure the target is at least roughly on screen.
        if (!insideViewCone(player, closestPointInBlock(eye, targetBlock), config.fieldOfViewDegrees())) {
            return false;
        }

        // Prefer the manual loose trace. It ignores non-occluding geometry and
        // optionally ignores masked block-entity materials as blockers.
        if (looseCanReachTargetBlock(player, targetBlock, config)) {
            return true;
        }

        // Fallback: some odd collisions are better handled by Bukkit's ray trace.
        return strictRayCanReachTargetBlock(player, targetBlock);
    }

    private static void cleanupCacheIfNeeded(long now, long ttlMillis) {
        if (BLOCK_VISIBILITY_CACHE.size() < 4096 && now - lastCacheCleanupMillis < 5000L) return;
        lastCacheCleanupMillis = now;

        Iterator<Map.Entry<BlockVisibilityCacheKey, CachedVisibility>> it = BLOCK_VISIBILITY_CACHE.entrySet().iterator();
        while (it.hasNext()) {
            CachedVisibility value = it.next().getValue();
            if (now - value.createdAtMillis > ttlMillis) {
                it.remove();
            }
        }

        // Emergency bound for huge storage areas / many players.
        if (BLOCK_VISIBILITY_CACHE.size() > 50000) {
            BLOCK_VISIBILITY_CACHE.clear();
        }
    }

    /**
     * Generic location visibility check, used mostly for entities.
     */
    public static boolean visibleTo(Player player, Location target, AntiPieConfig config) {
        if (player == null || target == null || target.getWorld() == null) return false;
        if (!player.getWorld().equals(target.getWorld())) return false;

        Location eye = player.getEyeLocation();
        double distance = eye.distance(target);
        if (distance <= config.closeRevealRadius()) return true;
        if (distance > config.maxDistance()) return false;
        if (!config.useLineOfSight()) return true;

        if ("STRICT".equalsIgnoreCase(config.lineOfSightMode())) {
            RayTraceResult hit = trace(player.getWorld(), eye, target, distance);
            return hit == null;
        }

        if (!insideViewCone(player, target, config.fieldOfViewDegrees())) {
            return false;
        }

        return loosePathToLocation(player, target, config);
    }

    public static boolean visibleTo(Player player, Entity entity, AntiPieConfig config) {
        if (entity == null) return false;
        return visibleTo(player, entity.getLocation().add(0, entity.getHeight() * 0.5, 0), config);
    }

    private static boolean strictRayCanReachTargetBlock(Player player, Block targetBlock) {
        Location base = targetBlock.getLocation();

        // 3x3x3 sample points. This is deliberately more forgiving than only
        // checking the center point.
        double[] offsets = {0.20D, 0.50D, 0.80D};
        for (double x : offsets) {
            for (double y : offsets) {
                for (double z : offsets) {
                    if (strictRayCanReachPointInTargetBlock(player, targetBlock, base.clone().add(x, y, z))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean strictRayCanReachPointInTargetBlock(Player player, Block targetBlock, Location targetPoint) {
        Location eye = player.getEyeLocation();
        double distance = eye.distance(targetPoint);
        if (distance <= 0.0001D) return true;

        RayTraceResult hit = trace(player.getWorld(), eye, targetPoint, distance + 0.05D);
        if (hit == null) {
            // This can happen for blocks with no/odd collision shape.
            return true;
        }

        Block hitBlock = hit.getHitBlock();
        return sameBlock(hitBlock, targetBlock);
    }

    private static boolean looseCanReachTargetBlock(Player player, Block targetBlock, AntiPieConfig config) {
        Location base = targetBlock.getLocation();

        // Configurable sample density. 3 = 27 samples, 5 = 125 samples.
        // 27 is usually enough after LOOSE blocker rules and is much cheaper.
        double[] offsets = looseSampleOffsets(config.looseLosSamplesPerAxis());
        for (double x : offsets) {
            for (double y : offsets) {
                for (double z : offsets) {
                    if (loosePathToTargetBlock(player, targetBlock, base.clone().add(x, y, z), config)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean loosePathToTargetBlock(Player player, Block targetBlock, Location targetPoint, AntiPieConfig config) {
        Location eye = player.getEyeLocation();
        Vector delta = targetPoint.toVector().subtract(eye.toVector());
        double distance = delta.length();
        if (distance <= 0.0001D) return true;

        Vector direction = delta.normalize();
        double step = Math.max(0.10D, config.looseLosStep());
        int iterations = Math.max(1, (int) Math.ceil(distance / step));

        for (int i = 1; i <= iterations; i++) {
            double travelled = Math.min(distance, i * step);
            Location sample = eye.clone().add(direction.clone().multiply(travelled));
            Block block = sample.getBlock();

            if (sameBlock(block, targetBlock)) {
                return true;
            }

            if (isLooseBlocker(block, targetBlock, config)) {
                return false;
            }
        }
        return true;
    }

    private static boolean loosePathToLocation(Player player, Location target, AntiPieConfig config) {
        Location eye = player.getEyeLocation();
        Vector delta = target.toVector().subtract(eye.toVector());
        double distance = delta.length();
        if (distance <= 0.0001D) return true;

        Vector direction = delta.normalize();
        double step = Math.max(0.10D, config.looseLosStep());
        int iterations = Math.max(1, (int) Math.ceil(distance / step));

        for (int i = 1; i <= iterations; i++) {
            double travelled = Math.min(distance, i * step);
            Location sample = eye.clone().add(direction.clone().multiply(travelled));
            Block block = sample.getBlock();

            if (isLooseBlocker(block, null, config)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isLooseBlocker(Block block, Block targetBlock, AntiPieConfig config) {
        if (block == null) return false;
        if (targetBlock != null && sameBlock(block, targetBlock)) return false;

        Material type = block.getType();
        if (type.isAir()) return false;

        // Do not let a visible storage block next to another storage block make
        // all neighboring storage look hidden. This is useful in shop/storage
        // rooms with many chests/barrels close together.
        if (config.looseLosIgnoreMaskMaterialsAsBlockers() && config.maskMaterials().contains(type)) {
            return false;
        }

        // This is the main loosening: only full occluding blocks count as real
        // blockers. Signs, glass panes, iron bars, buttons, carpets, trapdoors,
        // open fences, and many partial blocks won't falsely block sight.
        if (!type.isOccluding()) return false;

        // Bukkit's passable check catches a few special cases more accurately
        // than Material#isOccluding alone.
        return !block.isPassable();
    }

    private static boolean insideViewCone(Player player, Location target, double fovDegrees) {
        Location eye = player.getEyeLocation();
        Vector toTarget = target.toVector().subtract(eye.toVector());
        if (toTarget.lengthSquared() <= 0.000001D) return true;

        Vector view = eye.getDirection();
        if (view.lengthSquared() <= 0.000001D) return true;

        double clampedFov = Math.max(10.0D, Math.min(180.0D, fovDegrees));
        double halfRadians = Math.toRadians(clampedFov / 2.0D);
        double minDot = Math.cos(halfRadians);

        return view.normalize().dot(toTarget.normalize()) >= minDot;
    }

    private static Location closestPointInBlock(Location from, Block block) {
        double x = clamp(from.getX(), block.getX(), block.getX() + 1.0D);
        double y = clamp(from.getY(), block.getY(), block.getY() + 1.0D);
        double z = clamp(from.getZ(), block.getZ(), block.getZ() + 1.0D);
        return new Location(block.getWorld(), x, y, z);
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    private static RayTraceResult trace(World world, Location eye, Location target, double maxDistance) {
        Vector direction = target.toVector().subtract(eye.toVector());
        if (direction.lengthSquared() <= 0.000001D) return null;

        return world.rayTraceBlocks(
                eye,
                direction.normalize(),
                maxDistance,
                FluidCollisionMode.NEVER,
                true
        );
    }

    private static double[] looseSampleOffsets(int samplesPerAxis) {
        int count = Math.max(1, Math.min(5, samplesPerAxis));
        if (count == 1) return new double[] {0.50D};
        if (count == 2) return new double[] {0.25D, 0.75D};
        if (count == 3) return new double[] {0.20D, 0.50D, 0.80D};
        if (count == 4) return new double[] {0.15D, 0.38D, 0.62D, 0.85D};
        return new double[] {0.10D, 0.30D, 0.50D, 0.70D, 0.90D};
    }

    private static boolean sameBlock(Block a, Block b) {
        if (a == null || b == null) return false;
        return a.getWorld().equals(b.getWorld())
                && a.getX() == b.getX()
                && a.getY() == b.getY()
                && a.getZ() == b.getZ();
    }

    private record CachedVisibility(boolean visible, long createdAtMillis) {}

    private record BlockVisibilityCacheKey(UUID playerId, UUID worldId, int x, int y, int z) {
        static BlockVisibilityCacheKey of(Player player, Block block) {
            return new BlockVisibilityCacheKey(
                    player.getUniqueId(),
                    block.getWorld().getUID(),
                    block.getX(),
                    block.getY(),
                    block.getZ()
            );
        }
    }
}
