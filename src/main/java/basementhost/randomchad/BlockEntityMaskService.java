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

        scanNonTileBlocks(player);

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

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> scan(event.getPlayer()), 20L);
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
