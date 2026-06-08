package basementhost.randomchad;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Main-thread world target index.
 *
 * This component reduces repeated chunk scans. The expensive Bukkit world reads
 * still happen on the server thread, but they happen when a chunk is first seen
 * or when a target block is placed/broken, not on every per-player visibility
 * scan.
 */
public final class WorldTargetIndex implements Listener {
    private final Plugin plugin;
    private final AntiPieConfig config;
    private final Map<ChunkKey, Set<BlockKey>> targetsByChunk = new ConcurrentHashMap<>();
    private final Set<ChunkKey> indexedChunks = ConcurrentHashMap.newKeySet();

    public WorldTargetIndex(Plugin plugin, AntiPieConfig config) {
        this.plugin = plugin;
        this.config = config;
    }

    public List<IndexedBlockTarget> collectTargets(Player player) {
        if (player == null || !player.isOnline() || !config.targetIndexEnabled()) {
            return Collections.emptyList();
        }

        World world = player.getWorld();
        UUID worldId = world.getUID();
        double maxDistance = config.maxDistance();
        double maxDistanceSquared = maxDistance * maxDistance;
        int chunkRadius = Math.max(1, (int) Math.ceil(maxDistance / 16.0D));
        int centerX = player.getLocation().getBlockX() >> 4;
        int centerZ = player.getLocation().getBlockZ() >> 4;
        double px = player.getLocation().getX();
        double py = player.getEyeLocation().getY();
        double pz = player.getLocation().getZ();

        List<IndexedBlockTarget> result = new ArrayList<>();
        for (int dx = -chunkRadius; dx <= chunkRadius; dx++) {
            for (int dz = -chunkRadius; dz <= chunkRadius; dz++) {
                int chunkX = centerX + dx;
                int chunkZ = centerZ + dz;
                if (!world.isChunkLoaded(chunkX, chunkZ)) continue;

                ChunkKey chunkKey = ChunkKey.of(world, chunkX, chunkZ);
                ensureChunkIndexed(world, chunkX, chunkZ);
                Set<BlockKey> keys = targetsByChunk.get(chunkKey);
                if (keys == null || keys.isEmpty()) continue;

                for (BlockKey key : keys) {
                    if (!worldId.equals(key.worldId())) continue;
                    double tx = key.x() + 0.5D;
                    double ty = key.y() + 0.5D;
                    double tz = key.z() + 0.5D;
                    double distSq = squaredDistance(px, py, pz, tx, ty, tz);
                    if (distSq > maxDistanceSquared) continue;
                    result.add(new IndexedBlockTarget(key, tx, ty, tz));
                }
            }
        }
        return result;
    }

    public List<IndexedBlockTarget> collectChunkTargets(Player player, int chunkX, int chunkZ) {
        return collectChunkTargets(player, chunkX, chunkZ, true);
    }

    /**
     * Collect indexed targets from a specific chunk.
     *
     * For periodic player scans we keep the max-distance filter so work stays
     * bounded. For ProtocolLib MAP_CHUNK remasking we deliberately disable the
     * filter: a chunk may be sent to a client outside AntiPie's reveal radius,
     * and leaving its real containers/spawners in that chunk packet lets ESP or
     * PieChart learn them before AntiPie ever gets close enough to scan them.
     */
    public List<IndexedBlockTarget> collectChunkTargets(Player player, int chunkX, int chunkZ, boolean applyMaxDistanceFilter) {
        if (player == null || !player.isOnline() || !config.targetIndexEnabled()) {
            return Collections.emptyList();
        }
        World world = player.getWorld();
        if (!world.isChunkLoaded(chunkX, chunkZ)) return Collections.emptyList();

        ensureChunkIndexed(world, chunkX, chunkZ);
        Set<BlockKey> keys = targetsByChunk.get(ChunkKey.of(world, chunkX, chunkZ));
        if (keys == null || keys.isEmpty()) return Collections.emptyList();

        UUID worldId = world.getUID();
        double maxDistanceSquared = config.maxDistance() * config.maxDistance();
        double px = player.getLocation().getX();
        double py = player.getEyeLocation().getY();
        double pz = player.getLocation().getZ();
        List<IndexedBlockTarget> result = new ArrayList<>();

        for (BlockKey key : keys) {
            if (!worldId.equals(key.worldId())) continue;
            double tx = key.x() + 0.5D;
            double ty = key.y() + 0.5D;
            double tz = key.z() + 0.5D;
            if (applyMaxDistanceFilter && squaredDistance(px, py, pz, tx, ty, tz) > maxDistanceSquared) continue;
            result.add(new IndexedBlockTarget(key, tx, ty, tz));
        }
        return result;
    }

    public void ensureChunkIndexed(World world, int chunkX, int chunkZ) {
        if (world == null || !config.targetIndexEnabled()) return;
        if (!config.worldAllowed(world)) return;
        if (!world.isChunkLoaded(chunkX, chunkZ)) return;

        ChunkKey key = ChunkKey.of(world, chunkX, chunkZ);
        if (indexedChunks.contains(key)) return;
        indexChunk(world.getChunkAt(chunkX, chunkZ));
    }

    public void indexLoadedChunks() {
        if (!config.targetIndexEnabled()) return;
        for (World world : Bukkit.getWorlds()) {
            if (!config.worldAllowed(world)) continue;
            for (Chunk chunk : world.getLoadedChunks()) {
                indexChunk(chunk);
            }
        }
    }

    public void clear() {
        targetsByChunk.clear();
        indexedChunks.clear();
    }

    private void indexChunk(Chunk chunk) {
        if (chunk == null || !config.targetIndexEnabled()) return;
        World world = chunk.getWorld();
        if (!config.worldAllowed(world)) return;

        ChunkKey chunkKey = ChunkKey.of(world, chunk.getX(), chunk.getZ());
        Set<BlockKey> found = new HashSet<>();
        Set<BlockKey> existing = targetsByChunk.get(chunkKey);
        if (existing != null) {
            for (BlockKey key : existing) {
                Block block = key.toLocation(world).getBlock();
                if (config.isMaskTarget(block.getType())) found.add(key);
            }
        }

        for (BlockState state : chunk.getTileEntities(false)) {
            Material type = state.getType();
            if (config.isMaskTarget(type)) {
                found.add(BlockKey.of(state.getBlock()));
            }
        }

        // Existing redstone/rail/workstation blocks are still handled by the
        // old budgeted non-tile scanner. This index tracks newly placed non-tile
        // targets through BlockPlaceEvent to avoid expensive full chunk sweeps.
        targetsByChunk.put(chunkKey, ConcurrentHashMap.newKeySet());
        targetsByChunk.get(chunkKey).addAll(found);
        indexedChunks.add(chunkKey);
    }

    public void addTarget(Block block) {
        if (block == null || !config.targetIndexEnabled()) return;
        if (!config.worldAllowed(block.getWorld())) return;
        if (!config.isMaskTarget(block.getType())) return;
        if (config.nonTileMaskMaterials().contains(block.getType()) && !config.targetIndexIndexNonTileOnEvents()) return;

        ChunkKey chunkKey = ChunkKey.of(block.getWorld(), block.getX() >> 4, block.getZ() >> 4);
        targetsByChunk.computeIfAbsent(chunkKey, ignored -> ConcurrentHashMap.newKeySet()).add(BlockKey.of(block));
    }

    public void removeTarget(Block block) {
        if (block == null) return;
        ChunkKey chunkKey = ChunkKey.of(block.getWorld(), block.getX() >> 4, block.getZ() >> 4);
        Set<BlockKey> keys = targetsByChunk.get(chunkKey);
        if (keys != null) keys.remove(BlockKey.of(block));
    }

    private static double squaredDistance(double ax, double ay, double az, double bx, double by, double bz) {
        double dx = ax - bx;
        double dy = ay - by;
        double dz = az - bz;
        return dx * dx + dy * dy + dz * dz;
    }

    @EventHandler
    public void onChunkLoad(ChunkLoadEvent event) {
        if (!config.targetIndexEnabled()) return;
        // Defer one tick to let block entities finish loading cleanly.
        plugin.getServer().getScheduler().runTask(plugin, () -> indexChunk(event.getChunk()));
    }

    @EventHandler
    public void onChunkUnload(ChunkUnloadEvent event) {
        if (!config.targetIndexForgetUnloadedChunks()) return;
        ChunkKey key = ChunkKey.of(event.getChunk().getWorld(), event.getChunk().getX(), event.getChunk().getZ());
        targetsByChunk.remove(key);
        indexedChunks.remove(key);
    }

    @EventHandler(ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        addTarget(event.getBlockPlaced());
    }

    @EventHandler(ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        removeTarget(event.getBlock());
    }

    @EventHandler(ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        for (Block block : event.blockList()) removeTarget(block);
    }

    @EventHandler(ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        for (Block block : event.blockList()) removeTarget(block);
    }

    public record IndexedBlockTarget(BlockKey key, double centerX, double centerY, double centerZ) {}
}
