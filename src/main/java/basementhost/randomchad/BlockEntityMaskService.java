package basementhost.randomchad;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

public final class BlockEntityMaskService implements Listener {
    private final Plugin plugin;
    private final AntiPieConfig config;
    private final WorldTargetIndex targetIndex;
    private final AsyncVisibilityEngine asyncVisibilityEngine;
    private final Map<UUID, Set<BlockKey>> maskedByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, ExtraBlockScanCursor> extraBlockCursors = new ConcurrentHashMap<>();
    private final Map<UUID, AtomicInteger> planGenerations = new ConcurrentHashMap<>();

    /**
     * Only one async block-visibility job is allowed per player.
     *
     * The Stage-2 occlusion snapshot can be expensive in dense storage/redstone
     * areas. Without this guard, a new plan can be queued before the previous one
     * is applied; the generation check then drops the older result, wasting CPU and
     * leaving newly loaded targets unmasked until a later successful plan.
     */
    private final Set<UUID> inFlightBlockPlans = ConcurrentHashMap.newKeySet();

    public BlockEntityMaskService(Plugin plugin,
                                  AntiPieConfig config,
                                  WorldTargetIndex targetIndex,
                                  AsyncVisibilityEngine asyncVisibilityEngine) {
        this.plugin = plugin;
        this.config = config;
        this.targetIndex = targetIndex;
        this.asyncVisibilityEngine = asyncVisibilityEngine;
    }

    public boolean shouldAffect(Player player) {
        return player != null
                && player.isOnline()
                && config.enabled()
                && config.blockEntitiesEnabled()
                && config.worldAllowed(player.getWorld())
                && !player.hasPermission(config.bypassPermission());
    }

    public void scan(Player player) {
        if (!shouldAffect(player)) {
            revealAllFor(player);
            return;
        }

        if (config.asyncEnabled() && config.targetIndexEnabled()) {
            scanIndexedAsync(player);
            return;
        }

        scanLegacy(player);
    }

    private void scanLegacy(Player player) {
        int chunkRadius = Math.max(1, (int) Math.ceil(config.maxDistance() / 16.0));
        int centerX = player.getLocation().getBlockX() >> 4;
        int centerZ = player.getLocation().getBlockZ() >> 4;

        for (int dx = -chunkRadius; dx <= chunkRadius; dx++) {
            for (int dz = -chunkRadius; dz <= chunkRadius; dz++) {
                scanChunk(player, centerX + dx, centerZ + dz);
            }
        }

        scanNonTileBlocks(player);

        if (config.remaskWhenLeaving()) {
            pruneMasked(player);
        }
    }

    private void scanIndexedAsync(Player player) {
        UUID playerId = player.getUniqueId();
        if (!inFlightBlockPlans.add(playerId)) {
            // A previous async result for this player is still pending. Do not
            // queue another job: it will likely become stale and be discarded.
            // Do not run the non-tile budget scanner here either. If the
            // previous job is still pending, this tick is already under pressure.
            return;
        }

        List<WorldTargetIndex.IndexedBlockTarget> targets = targetIndex.collectTargets(player);
        Set<BlockKey> maskedSnapshot = maskedSnapshot(player);
        List<AsyncVisibilityEngine.BlockTargetSnapshot> snapshots = new ArrayList<>(targets.size());
        for (WorldTargetIndex.IndexedBlockTarget target : targets) {
            snapshots.add(new AsyncVisibilityEngine.BlockTargetSnapshot(
                    target.key(),
                    target.centerX(),
                    target.centerY(),
                    target.centerZ(),
                    maskedSnapshot.contains(target.key())
            ));
        }

        Location eye = player.getEyeLocation();
        Vector direction = eye.getDirection();
        AsyncVisibilityEngine.PlayerSnapshot playerSnapshot = new AsyncVisibilityEngine.PlayerSnapshot(
                player.getUniqueId(),
                player.getWorld().getUID(),
                eye.getX(), eye.getY(), eye.getZ(),
                direction.getX(), direction.getY(), direction.getZ()
        );
        AsyncVisibilityEngine.ScanConfig scanConfig = new AsyncVisibilityEngine.ScanConfig(
                config.useLineOfSight(),
                config.lineOfSightMode(),
                config.closeRevealRadius(),
                config.maxDistance(),
                config.fieldOfViewDegrees(),
                config.asyncLosEnabled(),
                config.asyncOcclusionUnknownFallbackSync(),
                config.looseLosSamplesPerAxis(),
                config.looseLosStep()
        );

        // Stage 2: build a bounded occlusion snapshot on the server thread. The
        // async worker will use this immutable snapshot to resolve most LOOSE
        // LOS checks without calling Bukkit world APIs. If the snapshot budget
        // is exhausted, unresolved targets fall back to the normal sync LOS path.
        OcclusionSnapshot occlusionSnapshot = shouldBuildOcclusionSnapshot()
                ? OcclusionSnapshot.build(player, playerSnapshot, snapshots, config)
                : null;
        if (config.debugVerbose() && occlusionSnapshot != null && occlusionSnapshot.budgetExhausted()) {
            plugin.getLogger().info("AntiPie occlusion snapshot budget exhausted for " + player.getName()
                    + " reads=" + occlusionSnapshot.blockReads()
                    + " known=" + occlusionSnapshot.knownBlockCount()
                    + " blockers=" + occlusionSnapshot.blockerBlockCount());
        }

        int generation = nextGeneration(player.getUniqueId());
        boolean accepted = asyncVisibilityEngine.submitBlockPlan(
                playerSnapshot,
                generation,
                snapshots,
                scanConfig,
                occlusionSnapshot,
                config.asyncMaxQueuedJobs(),
                this::applyAsyncPlan
        );

        if (!accepted) {
            inFlightBlockPlans.remove(playerId);
            // Queue full: do not block the server thread with a huge fallback.
            // Keep the current state and perform only the cheaper non-tile budget
            // scanner so redstone/rail targets still gradually enter the index.
            scanNonTileBlocks(player);
            if (config.debugVerbose()) {
                plugin.getLogger().info("AntiPie async visibility queue full; skipped block plan for " + player.getName());
            }
            return;
        }

        // Existing non-tile targets discovered before this update are still
        // found by the old bounded scanner. When it finds a target, it also
        // teaches the WorldTargetIndex, so repeated scans become cheaper.
        scanNonTileBlocks(player);
    }

    private boolean shouldBuildOcclusionSnapshot() {
        return config.asyncLosEnabled()
                && config.asyncOcclusionSnapshotEnabled()
                && config.useLineOfSight()
                && "LOOSE".equalsIgnoreCase(config.lineOfSightMode());
    }

    private int nextGeneration(UUID playerId) {
        return planGenerations.computeIfAbsent(playerId, ignored -> new AtomicInteger()).incrementAndGet();
    }

    private int currentGeneration(UUID playerId) {
        AtomicInteger value = planGenerations.get(playerId);
        return value == null ? 0 : value.get();
    }

    private Set<BlockKey> maskedSnapshot(Player player) {
        Set<BlockKey> masked = maskedByPlayer.get(player.getUniqueId());
        if (masked == null || masked.isEmpty()) return Collections.emptySet();
        return new HashSet<>(masked);
    }

    private void applyAsyncPlan(AsyncVisibilityEngine.BlockVisibilityPlan plan) {
        inFlightBlockPlans.remove(plan.playerId());
        Player player = Bukkit.getPlayer(plan.playerId());
        if (player == null || !player.isOnline()) return;
        if (!shouldAffect(player)) {
            revealAllFor(player);
            return;
        }
        if (plan.generation() != currentGeneration(player.getUniqueId())) return;
        if (System.currentTimeMillis() - plan.createdAtMillis() > config.asyncResultMaxAgeMillis()) return;

        if (config.debugVerbose() && (plan.asyncLosResolved() > 0 || plan.asyncLosUnknown() > 0)) {
            plugin.getLogger().info("AntiPie async LOS plan for " + player.getName()
                    + " resolved=" + plan.asyncLosResolved()
                    + " blocked=" + plan.asyncLosBlocked()
                    + " unknown=" + plan.asyncLosUnknown()
                    + " syncFallback=" + plan.needsSyncLos().size());
        }

        for (BlockKey key : plan.toReveal()) {
            revealByKey(player, key);
        }

        for (BlockKey key : plan.toMask()) {
            maskByKey(player, key);
        }

        int checked = 0;
        int budget = config.asyncMaxSyncLosPerApply();
        for (BlockKey key : plan.needsSyncLos()) {
            if (checked++ >= budget) break;
            applyPreciseLos(player, key);
        }

        if (config.remaskWhenLeaving()) {
            pruneMasked(player);
        }
    }

    private void applyPreciseLos(Player player, BlockKey key) {
        applyPreciseLos(player, key, false);
    }

    private void applyPreciseLos(Player player, BlockKey key, boolean forceResendPlaceholders) {
        World world = Bukkit.getWorld(key.worldId());
        if (world == null || !world.equals(player.getWorld())) return;
        if (!world.isChunkLoaded(key.x() >> 4, key.z() >> 4)) return;

        Block block = key.toLocation(world).getBlock();
        if (!config.isMaskTarget(block.getType())) {
            reveal(player, block, key);
            if (targetIndex != null) targetIndex.removeTarget(block);
            return;
        }

        if (shouldMask(player, block)) {
            mask(player, block, key, block.getType(), forceResendPlaceholders);
        } else {
            reveal(player, block, key);
        }
    }

    private void maskByKey(Player player, BlockKey key) {
        World world = Bukkit.getWorld(key.worldId());
        if (world == null || !world.equals(player.getWorld())) return;
        if (!world.isChunkLoaded(key.x() >> 4, key.z() >> 4)) return;

        Block block = key.toLocation(world).getBlock();
        Material original = block.getType();
        if (!config.isMaskTarget(original)) {
            reveal(player, block, key);
            if (targetIndex != null) targetIndex.removeTarget(block);
            return;
        }
        mask(player, block, key, original, false);
    }

    public void scanChunk(Player player, int chunkX, int chunkZ) {
        scanChunkInternal(player, chunkX, chunkZ, false);
    }

    /**
     * Re-send placeholders for a chunk that the client may have just received.
     *
     * This is intentionally different from a normal scan. A normal scan avoids
     * duplicate sendBlockChange calls when a block is already recorded as masked.
     * That optimization is unsafe after MAP_CHUNK / login / client chunk reload:
     * the client receives the real block state again, while AntiPie still has the
     * old BlockKey in maskedByPlayer. In that case we must force-send the
     * placeholder again or ESP/PieChart can keep seeing the real block.
     */
    public void remaskChunkForClient(Player player, int chunkX, int chunkZ) {
        scanChunkInternal(player, chunkX, chunkZ, true);
    }

    private void scanChunkInternal(Player player, int chunkX, int chunkZ, boolean forceResendPlaceholders) {
        if (!shouldAffect(player)) return;
        World world = player.getWorld();
        if (!world.isChunkLoaded(chunkX, chunkZ)) return;

        if (config.targetIndexEnabled() && targetIndex != null) {
            // MAP_CHUNK / client remask path: do NOT filter by visibility max-distance.
            // If the server sends a chunk while its containers are outside
            // AntiPie's reveal radius, ESP clients can still learn them unless
            // we immediately replace them with placeholders.
            for (WorldTargetIndex.IndexedBlockTarget target : targetIndex.collectChunkTargets(player, chunkX, chunkZ, false)) {
                applyPreciseLos(player, target.key(), forceResendPlaceholders);
            }
            return;
        }

        scanChunkLegacy(player, chunkX, chunkZ, forceResendPlaceholders);
    }

    private void scanChunkLegacy(Player player, int chunkX, int chunkZ, boolean forceResendPlaceholders) {
        World world = player.getWorld();
        if (!world.isChunkLoaded(chunkX, chunkZ)) return;

        Chunk chunk = world.getChunkAt(chunkX, chunkZ);
        for (BlockState state : chunk.getTileEntities(false)) {
            Block block = state.getBlock();
            Material original = block.getType();
            if (!config.maskMaterials().contains(original)) continue;
            if (!forceResendPlaceholders && block.getLocation().distance(player.getLocation()) > config.maxDistance()) continue;

            BlockKey key = BlockKey.of(block);
            if (shouldMask(player, block)) {
                mask(player, block, key, original, forceResendPlaceholders);
            } else {
                reveal(player, block, key);
            }
        }
    }

    private void scanNonTileBlocks(Player player) {
        if (!config.scanNonTileBlocks()) return;
        if (config.nonTileMaskMaterials().isEmpty()) return;
        if (config.nonTileMaxBlocksPerScan() <= 0) return;

        World world = player.getWorld();
        Location origin = player.getLocation();
        int radius = Math.max(1, (int) Math.ceil(config.nonTileScanRadius()));
        int yRadius = Math.max(1, config.nonTileVerticalRadius());
        int minY = Math.max(world.getMinHeight(), origin.getBlockY() - yRadius);
        int maxY = Math.min(world.getMaxHeight() - 1, origin.getBlockY() + yRadius);
        int width = radius * 2 + 1;
        int height = Math.max(1, maxY - minY + 1);
        int total = width * width * height;
        if (total <= 0) return;

        ExtraBlockScanCursor cursor = extraBlockCursors.computeIfAbsent(player.getUniqueId(), ignored -> new ExtraBlockScanCursor());
        if (!cursor.matches(world.getUID(), radius, minY, maxY)) {
            cursor.reset(world.getUID(), radius, minY, maxY);
        }

        int budget = Math.min(config.nonTileMaxBlocksPerScan(), total);
        int scanned = 0;
        int attempts = 0;
        int maxAttempts = Math.min(total, Math.max(budget * 4, budget));

        while (scanned < budget && attempts < maxAttempts) {
            int index = cursor.next(total);
            attempts++;

            int yIndex = index % height;
            int horizontal = index / height;
            int xOffset = (horizontal % width) - radius;
            int zOffset = (horizontal / width) - radius;

            int x = origin.getBlockX() + xOffset;
            int y = minY + yIndex;
            int z = origin.getBlockZ() + zOffset;

            if ((xOffset * xOffset) + (zOffset * zOffset) > radius * radius) continue;
            if (!world.isChunkLoaded(x >> 4, z >> 4)) continue;

            scanned++;
            Block block = world.getBlockAt(x, y, z);
            Material original = block.getType();
            if (!config.nonTileMaskMaterials().contains(original)) continue;
            if (block.getLocation().distance(origin) > config.maxDistance()) continue;

            if (targetIndex != null) targetIndex.addTarget(block);

            BlockKey key = BlockKey.of(block);
            if (shouldMask(player, block)) {
                mask(player, block, key, original);
            } else {
                reveal(player, block, key);
            }
        }
    }

    private void pruneMasked(Player player) {
        Set<BlockKey> masked = maskedByPlayer.get(player.getUniqueId());
        if (masked == null || masked.isEmpty()) return;

        World world = player.getWorld();
        UUID worldId = world.getUID();
        Location playerLocation = player.getLocation();

        for (BlockKey key : new HashSet<>(masked)) {
            if (!worldId.equals(key.worldId())) {
                masked.remove(key);
                continue;
            }

            if (!world.isChunkLoaded(key.x() >> 4, key.z() >> 4)) continue;

            Block block = key.toLocation(world).getBlock();
            double distance = block.getLocation().distance(playerLocation);
            if (distance > config.maxDistance() + 4.0D) {
                // Anti-ESP safety: do not send the real block merely because the
                // player moved outside the active scan range. The client may still
                // keep that chunk in memory, and revealing here makes storage ESP
                // able to rediscover it. Keep the placeholder until the target is
                // actually visible/close, or until the player changes world/leaves.
                continue;
            }

            if (!config.isMaskTarget(block.getType())) {
                reveal(player, block, key);
                if (targetIndex != null) targetIndex.removeTarget(block);
                continue;
            }

            if (!shouldMask(player, block)) {
                reveal(player, block, key);
            }
        }
    }

    public boolean shouldMask(Player player, Location blockCenter) {
        if (blockCenter == null || blockCenter.getWorld() == null) return false;
        return shouldMask(player, blockCenter.getBlock());
    }

    public boolean shouldMask(Player player, Block block) {
        if (!shouldAffect(player)) return false;
        if (block == null || !player.getWorld().equals(block.getWorld())) return false;
        if (!config.isMaskTarget(block.getType())) return false;
        return !VisibilityUtil.visibleToBlock(player, block, config);
    }

    public boolean isMaskedFor(Player player, Location blockLocation) {
        if (player == null || blockLocation == null || blockLocation.getWorld() == null) return false;
        Set<BlockKey> masked = maskedByPlayer.get(player.getUniqueId());
        if (masked == null) return false;
        return masked.contains(BlockKey.of(blockLocation.getBlock()));
    }

    public void mask(Player player, Block block) {
        mask(player, block, BlockKey.of(block), block.getType(), false);
    }

    private void mask(Player player, Block block, BlockKey key, Material original) {
        mask(player, block, key, original, false);
    }

    private void mask(Player player, Block block, BlockKey key, Material original, boolean forceResendPlaceholder) {
        Set<BlockKey> masked = maskedByPlayer.computeIfAbsent(player.getUniqueId(), ignored -> ConcurrentHashMap.newKeySet());
        if (!forceResendPlaceholder && masked.contains(key)) return;
        Material placeholder = config.placeholderFor(block, original);
        player.sendBlockChange(block.getLocation(), placeholder.createBlockData());
        masked.add(key);
    }

    public void reveal(Player player, Block block) {
        reveal(player, block, BlockKey.of(block));
    }

    private void reveal(Player player, Block block, BlockKey key) {
        Set<BlockKey> masked = maskedByPlayer.get(player.getUniqueId());
        if (masked == null || !masked.remove(key)) return;
        player.sendBlockChange(block.getLocation(), block.getBlockData());
    }

    private void revealByKey(Player player, BlockKey key) {
        World world = Bukkit.getWorld(key.worldId());
        if (world == null || !world.equals(player.getWorld())) return;
        if (!world.isChunkLoaded(key.x() >> 4, key.z() >> 4)) return;
        Set<BlockKey> masked = maskedByPlayer.get(player.getUniqueId());
        if (masked == null || !masked.remove(key)) return;
        Block block = key.toLocation(world).getBlock();
        player.sendBlockChange(block.getLocation(), block.getBlockData());
    }

    public void revealAllFor(Player player) {
        Set<BlockKey> keys = maskedByPlayer.remove(player.getUniqueId());
        extraBlockCursors.remove(player.getUniqueId());
        planGenerations.remove(player.getUniqueId());
        inFlightBlockPlans.remove(player.getUniqueId());
        if (keys == null) return;
        for (BlockKey key : keys) {
            World world = Bukkit.getWorld(key.worldId());
            if (world == null || !world.equals(player.getWorld())) continue;
            if (!world.isChunkLoaded(key.x() >> 4, key.z() >> 4)) continue;
            Block block = key.toLocation(world).getBlock();
            player.sendBlockChange(block.getLocation(), block.getBlockData());
        }
    }

    public void revealAll() {
        for (Player player : Bukkit.getOnlinePlayers()) revealAllFor(player);
        maskedByPlayer.clear();
        extraBlockCursors.clear();
        planGenerations.clear();
        inFlightBlockPlans.clear();
    }


    /**
     * Re-apply masking around a player for chunks that may already be present
     * on the client, for example after /antipie reload or when the player joins
     * into an already-loaded storage area. Work is spread over ticks to avoid a
     * join/reload spike.
     */
    public void scheduleClientChunkRemask(Player player) {
        if (player == null || !player.isOnline() || !shouldAffect(player)) return;
        World world = player.getWorld();
        int radius = config.protocolInitialRemaskRadiusChunks();
        if (radius < 0) {
            int revealRadiusChunks = Math.max(1, (int) Math.ceil(config.maxDistance() / 16.0D));
            int viewDistanceChunks = Math.max(1, plugin.getServer().getViewDistance() + 1);
            radius = Math.max(revealRadiusChunks, viewDistanceChunks);
        }
        radius = Math.max(1, Math.min(24, radius));

        int centerX = player.getLocation().getBlockX() >> 4;
        int centerZ = player.getLocation().getBlockZ() >> 4;
        List<long[]> chunks = new ArrayList<>();
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                int chunkX = centerX + dx;
                int chunkZ = centerZ + dz;
                if (world.isChunkLoaded(chunkX, chunkZ)) {
                    chunks.add(new long[] { chunkX, chunkZ });
                }
            }
        }
        if (chunks.isEmpty()) return;

        UUID playerId = player.getUniqueId();
        int perTick = Math.max(1, config.protocolInitialRemaskChunksPerTick());
        new BukkitRunnable() {
            @Override
            public void run() {
                Player current = Bukkit.getPlayer(playerId);
                if (current == null || !current.isOnline() || !shouldAffect(current)) {
                    cancel();
                    return;
                }
                for (int i = 0; i < perTick && !chunks.isEmpty(); i++) {
                    long[] pair = chunks.remove(chunks.size() - 1);
                    remaskChunkForClient(current, (int) pair[0], (int) pair[1]);
                }
                if (chunks.isEmpty()) cancel();
            }
        }.runTaskTimer(plugin, 1L, 1L);
    }

    public void scheduleClientChunkRemaskForAll() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            scheduleClientChunkRemask(player);
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        // Chunks can arrive at the client over multiple ticks during login.
        // Run a few forced remask passes so already-recorded masked blocks are
        // resent after late MAP_CHUNK packets overwrite them with real states.
        scheduleJoinRemask(event.getPlayer().getUniqueId(), 5L);
        scheduleJoinRemask(event.getPlayer().getUniqueId(), 30L);
        scheduleJoinRemask(event.getPlayer().getUniqueId(), 80L);
    }

    private void scheduleJoinRemask(UUID playerId, long delayTicks) {
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline()) return;
            scan(player);
            scheduleClientChunkRemask(player);
        }, delayTicks);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        maskedByPlayer.remove(event.getPlayer().getUniqueId());
        extraBlockCursors.remove(event.getPlayer().getUniqueId());
        planGenerations.remove(event.getPlayer().getUniqueId());
        inFlightBlockPlans.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent event) {
        revealAllFor(event.getPlayer());
        scheduleJoinRemask(event.getPlayer().getUniqueId(), 5L);
        scheduleJoinRemask(event.getPlayer().getUniqueId(), 30L);
    }

    private static final class ExtraBlockScanCursor {
        private UUID worldId;
        private int radius;
        private int minY;
        private int maxY;
        private int cursor;

        private boolean matches(UUID worldId, int radius, int minY, int maxY) {
            return Objects.equals(this.worldId, worldId)
                    && this.radius == radius
                    && this.minY == minY
                    && this.maxY == maxY;
        }

        private void reset(UUID worldId, int radius, int minY, int maxY) {
            this.worldId = worldId;
            this.radius = radius;
            this.minY = minY;
            this.maxY = maxY;
            this.cursor = 0;
        }

        private int next(int total) {
            if (total <= 0) return 0;
            int value = cursor;
            cursor = (cursor + 1) % total;
            return value;
        }
    }
}
