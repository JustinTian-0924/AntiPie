package basementhost.randomchad;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class BlockEntityMaskService implements Listener {
    private final Plugin plugin;
    private final AntiPieConfig config;
    private final Map<UUID, Set<BlockKey>> maskedByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, ExtraBlockScanCursor> extraBlockCursors = new ConcurrentHashMap<>();

    /**
     * Global per-chunk non-tile target index.
     *
     * Expensive part = scanning all block states in a chunk to find sparse rails/redstone.
     * Old version repeated that per player and sometimes per MAP_CHUNK packet. This cache
     * scans a chunk once, then every player only iterates the few known target positions.
     */
    private final Map<ChunkIndexKey, Set<BlockKey>> nonTileTargetsByChunk = new ConcurrentHashMap<>();
    private final Set<ChunkIndexKey> indexedNonTileChunks = ConcurrentHashMap.newKeySet();
    private final Set<ChunkIndexKey> indexingNonTileChunks = ConcurrentHashMap.newKeySet();

    public BlockEntityMaskService(Plugin plugin, AntiPieConfig config) {
        this.plugin = plugin;
        this.config = config;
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

        int chunkRadius = Math.max(1, (int) Math.ceil(config.maxDistance() / 16.0));
        int centerX = player.getLocation().getBlockX() >> 4;
        int centerZ = player.getLocation().getBlockZ() >> 4;

        for (int dx = -chunkRadius; dx <= chunkRadius; dx++) {
            for (int dz = -chunkRadius; dz <= chunkRadius; dz++) {
                scanChunk(player, centerX + dx, centerZ + dz);
            }
        }

        if (config.remaskWhenLeaving()) {
            pruneMasked(player);
        }
    }

    public void scanChunk(Player player, int chunkX, int chunkZ) {
        if (!shouldAffect(player)) return;
        World world = player.getWorld();
        if (!world.isChunkLoaded(chunkX, chunkZ)) return;

        Chunk chunk = world.getChunkAt(chunkX, chunkZ);
        for (BlockState state : chunk.getTileEntities(false)) {
            Block block = state.getBlock();
            Material original = block.getType();
            if (!config.maskMaterials().contains(original)) continue;
            if (block.getLocation().distance(player.getLocation()) > config.maxDistance()) continue;

            BlockKey key = BlockKey.of(block);
            if (shouldMask(player, block)) {
                mask(player, block, key, original);
            } else {
                reveal(player, block, key);
            }
        }
    }

    /**
     * Scheduled non-tile pass. This now indexes a small number of chunks globally
     * and applies known targets for the player. It no longer brute-force scans
     * one complete chunk per player every pass after the chunk is indexed.
     */
    public void scanNonTileBlocks(Player player) {
        if (!shouldAffect(player)) return;
        if (!config.scanNonTileBlocks()) return;
        if (config.nonTileMaskMaterials().isEmpty()) return;

        World world = player.getWorld();
        Location origin = player.getLocation();
        int radiusChunks = Math.max(0, (int) Math.ceil(config.nonTileScanRadius() / 16.0D));
        int totalChunks = (radiusChunks * 2 + 1) * (radiusChunks * 2 + 1);
        if (totalChunks <= 0) return;

        int centerChunkX = origin.getBlockX() >> 4;
        int centerChunkZ = origin.getBlockZ() >> 4;
        ExtraBlockScanCursor cursor = extraBlockCursors.computeIfAbsent(player.getUniqueId(), ignored -> new ExtraBlockScanCursor());
        if (!cursor.matches(world.getUID(), centerChunkX, centerChunkZ, radiusChunks)) {
            cursor.reset(world.getUID(), centerChunkX, centerChunkZ, radiusChunks);
        }

        int chunksRemaining = Math.max(1, config.nonTileChunksPerScan());
        int chunkAttempts = 0;
        int maxChunkAttempts = Math.min(totalChunks, Math.max(chunksRemaining * 8, chunksRemaining));

        while (chunksRemaining > 0 && chunkAttempts < maxChunkAttempts) {
            int index = cursor.next(totalChunks);
            int[] offset = spiralOffset(index);
            int dx = offset[0];
            int dz = offset[1];
            chunkAttempts++;

            if (Math.abs(dx) > radiusChunks || Math.abs(dz) > radiusChunks) continue;

            int chunkX = centerChunkX + dx;
            int chunkZ = centerChunkZ + dz;
            if (!chunkIntersectsHorizontalRange(origin, chunkX, chunkZ, config.nonTileScanRadius())) continue;
            if (!world.isChunkLoaded(chunkX, chunkZ)) continue;

            scanNonTileChunk(player, chunkX, chunkZ);
            chunksRemaining--;
        }
    }

    /**
     * Called from ProtocolLib MAP_CHUNK listener and scheduled scanner.
     * Cost after indexing is proportional to number of rails/redstone targets,
     * not to all blocks in the chunk.
     */
    public int scanNonTileChunk(Player player, int chunkX, int chunkZ) {
        if (!shouldAffect(player)) return 0;
        if (!config.scanNonTileBlocks()) return 0;
        if (config.nonTileMaskMaterials().isEmpty()) return 0;

        World world = player.getWorld();
        if (!world.isChunkLoaded(chunkX, chunkZ)) return 0;

        ChunkIndexKey chunkKey = ChunkIndexKey.of(world, chunkX, chunkZ);
        if (!indexedNonTileChunks.contains(chunkKey)) {
            indexNonTileChunk(world, chunkX, chunkZ, chunkKey);
        }

        return applyIndexedNonTileTargets(player, chunkKey);
    }

    private void indexNonTileChunk(World world, int chunkX, int chunkZ, ChunkIndexKey chunkKey) {
        if (indexedNonTileChunks.contains(chunkKey)) return;
        if (indexingNonTileChunks.contains(chunkKey)) return;
        if (!world.isChunkLoaded(chunkX, chunkZ)) return;

        if (config.nonTileAsyncIndexing()) {
            indexNonTileChunkAsync(world, chunkX, chunkZ, chunkKey);
        } else {
            indexNonTileChunkSync(world, chunkX, chunkZ, chunkKey);
        }
    }

    private void indexNonTileChunkAsync(World world, int chunkX, int chunkZ, ChunkIndexKey chunkKey) {
        if (!indexingNonTileChunks.add(chunkKey)) return;

        final UUID worldId = world.getUID();
        final int baseX = chunkX << 4;
        final int baseZ = chunkZ << 4;
        final int minY = world.getMinHeight();
        final int maxY = world.getMaxHeight() - 1;
        final Set<Material> targetMaterials = Set.copyOf(config.nonTileMaskMaterials());

        // ChunkSnapshot must be created on the server thread, but after this line
        // the expensive per-block material checks are done off-thread. Do not use
        // Bukkit World/Block/Entity APIs inside the async task.
        final ChunkSnapshot snapshot = world.getChunkAt(chunkX, chunkZ).getChunkSnapshot(false, false, false);

        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                Set<BlockKey> targets = ConcurrentHashMap.newKeySet();
                for (int y = minY; y <= maxY; y++) {
                    for (int lx = 0; lx < 16; lx++) {
                        for (int lz = 0; lz < 16; lz++) {
                            Material type = snapshot.getBlockType(lx, y, lz);
                            if (targetMaterials.contains(type)) {
                                targets.add(BlockKey.of(worldId, baseX + lx, y, baseZ + lz));
                            }
                        }
                    }
                }

                if (targets.isEmpty()) {
                    nonTileTargetsByChunk.remove(chunkKey);
                } else {
                    nonTileTargetsByChunk.put(chunkKey, targets);
                }
                indexedNonTileChunks.add(chunkKey);
            } finally {
                indexingNonTileChunks.remove(chunkKey);
            }
        });
    }

    private void indexNonTileChunkSync(World world, int chunkX, int chunkZ, ChunkIndexKey chunkKey) {
        if (!indexingNonTileChunks.add(chunkKey)) return;

        Set<BlockKey> targets = ConcurrentHashMap.newKeySet();
        int baseX = chunkX << 4;
        int baseZ = chunkZ << 4;
        int minY = world.getMinHeight();
        int maxY = world.getMaxHeight() - 1;

        for (int y = minY; y <= maxY; y++) {
            for (int lx = 0; lx < 16; lx++) {
                for (int lz = 0; lz < 16; lz++) {
                    Block block = world.getBlockAt(baseX + lx, y, baseZ + lz);
                    if (config.nonTileMaskMaterials().contains(block.getType())) {
                        targets.add(BlockKey.of(block));
                    }
                }
            }
        }

        if (targets.isEmpty()) {
            nonTileTargetsByChunk.remove(chunkKey);
        } else {
            nonTileTargetsByChunk.put(chunkKey, targets);
        }
        indexedNonTileChunks.add(chunkKey);
        indexingNonTileChunks.remove(chunkKey);
    }

    private int applyIndexedNonTileTargets(Player player, ChunkIndexKey chunkKey) {
        Set<BlockKey> targets = nonTileTargetsByChunk.getOrDefault(chunkKey, Collections.emptySet());
        if (targets.isEmpty()) return 0;

        World world = player.getWorld();
        Location origin = player.getLocation();
        int applied = 0;

        for (BlockKey key : targets) {
            if (!world.getUID().equals(key.worldId())) continue;
            Block block = key.toLocation(world).getBlock();
            if (!config.nonTileMaskMaterials().contains(block.getType())) continue;
            if (!insideNonTileScanRange(origin, block)) continue;

            BlockKey blockKey = BlockKey.of(block);
            if (shouldMask(player, block)) {
                mask(player, block, blockKey, block.getType());
            } else {
                reveal(player, block, blockKey);
            }
            applied++;
        }
        return applied;
    }

    private boolean insideNonTileScanRange(Location origin, Block block) {
        Location blockLoc = block.getLocation().toCenterLocation();
        double dx = blockLoc.getX() - origin.getX();
        double dz = blockLoc.getZ() - origin.getZ();
        double horizontal = config.nonTileScanRadius();
        if ((dx * dx + dz * dz) > horizontal * horizontal) return false;

        return Math.abs(blockLoc.getY() - origin.getY()) <= config.nonTileVerticalRadius();
    }

    private boolean chunkIntersectsHorizontalRange(Location origin, int chunkX, int chunkZ, double radius) {
        double minX = chunkX << 4;
        double minZ = chunkZ << 4;
        double maxX = minX + 15.999D;
        double maxZ = minZ + 15.999D;

        double closestX = Math.max(minX, Math.min(origin.getX(), maxX));
        double closestZ = Math.max(minZ, Math.min(origin.getZ(), maxZ));
        double dx = closestX - origin.getX();
        double dz = closestZ - origin.getZ();
        return (dx * dx + dz * dz) <= radius * radius;
    }

    private int[] spiralOffset(int index) {
        if (index <= 0) return new int[] {0, 0};

        int ring = (int) Math.ceil((Math.sqrt(index + 1.0D) - 1.0D) / 2.0D);
        int side = ring * 2;
        int firstInRing = (side - 1) * (side - 1);
        int offset = index - firstInRing;

        if (offset < side) {
            return new int[] {-ring + offset, -ring};
        }
        offset -= side;
        if (offset < side) {
            return new int[] {ring, -ring + offset};
        }
        offset -= side;
        if (offset < side) {
            return new int[] {ring - offset, ring};
        }
        offset -= side;
        return new int[] {-ring, ring - offset};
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

            Block block = key.toLocation(world).getBlock();
            double distance = block.getLocation().distance(playerLocation);
            if (distance > config.maxDistance() + 4.0D) {
                reveal(player, block, key);
                continue;
            }

            if (!config.isMaskTarget(block.getType())) {
                reveal(player, block, key);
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

        Material type = block.getType();
        if (!config.isMaskTarget(type)) return false;

        // Insurance mode for non-tile blocks: once discovered, do not rely on
        // LOS. Force-mask them unless the player is close enough in BOTH
        // horizontal and vertical distance. This prevents ESP users from using
        // mask-boundary appear/disappear flicker to locate real hidden rails,
        // redstone, workstations, etc.
        if (config.nonTileMaskMaterials().contains(type) && config.nonTileForceMaskWhenFound()) {
            return !insideNonTileRevealRange(player, block);
        }

        return !VisibilityUtil.visibleToBlock(player, block, config);
    }

    private boolean insideNonTileRevealRange(Player player, Block block) {
        Location playerLoc = player.getLocation();
        Location blockLoc = block.getLocation().toCenterLocation();

            double dx = blockLoc.getX() - playerLoc.getX();
        double dz = blockLoc.getZ() - playerLoc.getZ();
        double horizontalLimit = config.nonTileRevealHorizontalRadius();
        if ((dx * dx + dz * dz) > horizontalLimit * horizontalLimit) return false;

        double verticalLimit = config.nonTileRevealVerticalRadius();
        return Math.abs(blockLoc.getY() - playerLoc.getY()) <= verticalLimit;
    }

    public boolean isMaskedFor(Player player, Location blockLocation) {
        if (player == null || blockLocation == null || blockLocation.getWorld() == null) return false;
        Set<BlockKey> masked = maskedByPlayer.get(player.getUniqueId());
        if (masked == null) return false;
        return masked.contains(BlockKey.of(blockLocation.getBlock()));
    }

    public void mask(Player player, Block block) {
        mask(player, block, BlockKey.of(block), block.getType());
    }

    private void mask(Player player, Block block, BlockKey key, Material original) {
        Set<BlockKey> masked = maskedByPlayer.computeIfAbsent(player.getUniqueId(), ignored -> ConcurrentHashMap.newKeySet());
        Material placeholder = config.placeholderFor(block, original);
        player.sendBlockChange(block.getLocation(), placeholder.createBlockData());
        masked.add(key);
    }

    public void reveal(Player player, Block block) {
        reveal(player, block, BlockKey.of(block));
    }

    private void reveal(Player player, Block block, BlockKey key) {
        player.sendBlockChange(block.getLocation(), block.getBlockData());
        Set<BlockKey> masked = maskedByPlayer.get(player.getUniqueId());
        if (masked != null) masked.remove(key);
    }

    private void revealByKey(Player player, BlockKey key) {
        World world = Bukkit.getWorld(key.worldId());
        if (world == null || !world.equals(player.getWorld())) return;
        Block block = key.toLocation(world).getBlock();
        player.sendBlockChange(block.getLocation(), block.getBlockData());
        Set<BlockKey> masked = maskedByPlayer.get(player.getUniqueId());
        if (masked != null) masked.remove(key);
    }

    public void revealAllFor(Player player) {
        Set<BlockKey> keys = maskedByPlayer.remove(player.getUniqueId());
        extraBlockCursors.remove(player.getUniqueId());
        if (keys == null) return;
        for (BlockKey key : keys) {
            World world = Bukkit.getWorld(key.worldId());
            if (world == null || !world.equals(player.getWorld())) continue;
            Block block = key.toLocation(world).getBlock();
            player.sendBlockChange(block.getLocation(), block.getBlockData());
        }
    }

    public void revealAll() {
        for (Player player : Bukkit.getOnlinePlayers()) revealAllFor(player);
        maskedByPlayer.clear();
        extraBlockCursors.clear();
    }

    public void clearNonTileIndex() {
        nonTileTargetsByChunk.clear();
        indexedNonTileChunks.clear();
        indexingNonTileChunks.clear();
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            scan(event.getPlayer());
            scanNonTileBlocks(event.getPlayer());
        }, 20L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        maskedByPlayer.remove(event.getPlayer().getUniqueId());
        extraBlockCursors.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent event) {
        revealAllFor(event.getPlayer());
    }

    @EventHandler(ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        updateNonTileIndexForBlock(event.getBlockPlaced());
    }

    @EventHandler(ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        removeFromNonTileIndex(event.getBlock());
    }

    private void updateNonTileIndexForBlock(Block block) {
        if (block == null) return;
        ChunkIndexKey chunkKey = ChunkIndexKey.of(block.getWorld(), block.getX() >> 4, block.getZ() >> 4);
        if (config.nonTileMaskMaterials().contains(block.getType())) {
            nonTileTargetsByChunk.computeIfAbsent(chunkKey, ignored -> ConcurrentHashMap.newKeySet()).add(BlockKey.of(block));
            indexedNonTileChunks.add(chunkKey);
        } else {
            removeFromNonTileIndex(block);
        }
    }

    private void removeFromNonTileIndex(Block block) {
        if (block == null) return;
        ChunkIndexKey chunkKey = ChunkIndexKey.of(block.getWorld(), block.getX() >> 4, block.getZ() >> 4);
        Set<BlockKey> targets = nonTileTargetsByChunk.get(chunkKey);
        if (targets != null) {
            targets.remove(BlockKey.of(block));
            if (targets.isEmpty()) nonTileTargetsByChunk.remove(chunkKey);
        }
    }

    private static final class ExtraBlockScanCursor {
        private UUID worldId;
        private int centerChunkX;
        private int centerChunkZ;
        private int radiusChunks;
        private int cursor;

        private boolean matches(UUID worldId, int centerChunkX, int centerChunkZ, int radiusChunks) {
            return Objects.equals(this.worldId, worldId)
                    && this.centerChunkX == centerChunkX
                    && this.centerChunkZ == centerChunkZ
                    && this.radiusChunks == radiusChunks;
        }

        private void reset(UUID worldId, int centerChunkX, int centerChunkZ, int radiusChunks) {
            this.worldId = worldId;
            this.centerChunkX = centerChunkX;
            this.centerChunkZ = centerChunkZ;
            this.radiusChunks = radiusChunks;
            this.cursor = 0;
        }

        private int next(int total) {
            if (total <= 0) return 0;
            int value = cursor;
            cursor = (cursor + 1) % total;
            return value;
        }
    }

    private record ChunkIndexKey(UUID worldId, int chunkX, int chunkZ) {
        private static ChunkIndexKey of(World world, int chunkX, int chunkZ) {
            return new ChunkIndexKey(world.getUID(), chunkX, chunkZ);
        }
    }
}
