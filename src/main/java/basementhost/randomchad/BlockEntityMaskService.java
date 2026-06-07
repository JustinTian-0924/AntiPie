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

import java.util.Collections;
import java.util.HashSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class BlockEntityMaskService implements Listener {
    private final Plugin plugin;
    private final AntiPieConfig config;
    private final Map<UUID, Set<BlockKey>> maskedByPlayer = new ConcurrentHashMap<>();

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

        Set<BlockKey> seenThisScan = new HashSet<>();
        int chunkRadius = Math.max(1, (int) Math.ceil(config.maxDistance() / 16.0));
        int centerX = player.getLocation().getBlockX() >> 4;
        int centerZ = player.getLocation().getBlockZ() >> 4;

        for (int dx = -chunkRadius; dx <= chunkRadius; dx++) {
            for (int dz = -chunkRadius; dz <= chunkRadius; dz++) {
                scanChunk(player, centerX + dx, centerZ + dz, seenThisScan);
            }
        }

        if (config.remaskWhenLeaving()) {
            Set<BlockKey> masked = maskedByPlayer.getOrDefault(player.getUniqueId(), Collections.emptySet());
            for (BlockKey key : new HashSet<>(masked)) {
                if (!seenThisScan.contains(key)) revealByKey(player, key);
            }
        }
    }

    public void scanChunk(Player player, int chunkX, int chunkZ) {
        scanChunk(player, chunkX, chunkZ, null);
    }

    private void scanChunk(Player player, int chunkX, int chunkZ, Set<BlockKey> seenThisScan) {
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
            if (seenThisScan != null) seenThisScan.add(key);

            if (shouldMask(player, block)) {
                mask(player, block, key, original);
            } else {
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
        if (!config.maskMaterials().contains(block.getType())) return false;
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
        Material placeholder = config.placeholderFor(original);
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
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> scan(event.getPlayer()), 20L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        maskedByPlayer.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent event) {
        revealAllFor(event.getPlayer());
    }
}
