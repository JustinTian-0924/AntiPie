package basementhost.randomchad;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Short-lived client-side fake blocks. They appear for only a few ticks and are
 * then restored. This is designed to add ESP boundary flicker noise without
 * changing the real server world.
 */
public final class FlashBlockService implements Listener {
    private final Plugin plugin;
    private final AntiPieConfig config;
    private final BlockEntityMaskService blockMaskService;
    private final DecoyBlockService decoyBlockService;
    private final Map<UUID, Set<BlockKey>> activeFlashesByPlayer = new ConcurrentHashMap<>();

    public FlashBlockService(
            Plugin plugin,
            AntiPieConfig config,
            BlockEntityMaskService blockMaskService,
            DecoyBlockService decoyBlockService
    ) {
        this.plugin = plugin;
        this.config = config;
        this.blockMaskService = blockMaskService;
        this.decoyBlockService = decoyBlockService;
    }

    public boolean shouldAffect(Player player) {
        return player != null
                && player.isOnline()
                && config.enabled()
                && config.flashObfuscationEnabled()
                && config.worldAllowed(player.getWorld())
                && !player.hasPermission(config.bypassPermission())
                && !config.flashObfuscationFakeMaterials().isEmpty();
    }

    public void scan(Player player) {
        if (!shouldAffect(player)) {
            revealAllFor(player);
            return;
        }

        int flashes = config.flashObfuscationFlashesPerScan();
        if (flashes <= 0) return;

        int attempts = 0;
        int placed = 0;
        int maxAttempts = Math.max(flashes, config.flashObfuscationCandidateAttemptsPerScan());

        while (placed < flashes && attempts < maxAttempts) {
            attempts++;
            Block block = randomCandidateBlock(player);
            if (block == null) continue;

            BlockKey key = BlockKey.of(block);
            Set<BlockKey> active = activeFlashesByPlayer.computeIfAbsent(
                    player.getUniqueId(), ignored -> ConcurrentHashMap.newKeySet()
            );
            if (active.contains(key)) continue;

            Material fake = chooseFakeMaterial(block.getType());
            if (fake == null) continue;

            player.sendBlockChange(block.getLocation(), fake.createBlockData());
            active.add(key);

            int lifetime = randomLifetimeTicks();
            Bukkit.getScheduler().runTaskLater(plugin, () -> restoreFlash(player, key), lifetime);
            placed++;
        }
    }

    private Block randomCandidateBlock(Player player) {
        World world = player.getWorld();
        Location origin = player.getLocation();
        ThreadLocalRandom random = ThreadLocalRandom.current();

        double min = config.flashObfuscationMinDistance();
        double max = config.flashObfuscationMaxDistance();

        // EDGE_BAND creates noise near the same kind of distance boundary that
        // ESP users may try to exploit. RANDOM uses the whole configured range.
        if ("EDGE_BAND".equalsIgnoreCase(config.flashObfuscationPlacementMode())) {
            double edgeMin = Math.max(min, max - Math.max(1.0D, config.flashObfuscationEdgeBand()));
            min = edgeMin;
        }

        if (max <= min) max = min + 1.0D;
        double radiusSquared = (min * min) + random.nextDouble() * ((max * max) - (min * min));
        double radius = Math.sqrt(radiusSquared);
        double angle = random.nextDouble(Math.PI * 2.0D);

        int x = (int) Math.floor(origin.getX() + Math.cos(angle) * radius);
        int z = (int) Math.floor(origin.getZ() + Math.sin(angle) * radius);
        int y = origin.getBlockY() + random.nextInt(
                config.flashObfuscationMinYOffset(),
                config.flashObfuscationMaxYOffset() + 1
        );
        y = Math.max(world.getMinHeight(), Math.min(world.getMaxHeight() - 1, y));

        if (!world.isChunkLoaded(x >> 4, z >> 4)) return null;

        Block block = world.getBlockAt(x, y, z);
        if (!isValidFlashTarget(player, block)) return null;
        return block;
    }

    private boolean isValidFlashTarget(Player player, Block block) {
        if (block == null || !player.getWorld().equals(block.getWorld())) return false;

        Location center = block.getLocation().toCenterLocation();
        double distance = player.getLocation().distance(center);
        if (distance < config.flashObfuscationMinDistance()) return false;
        if (distance > config.flashObfuscationMaxDistance()) return false;

        Material real = block.getType();
        if (real.isAir()) return false;

        if (config.flashObfuscationRequireSolidRealBlock()) {
            if (!real.isOccluding() || block.isPassable()) return false;
        }

        if (config.flashObfuscationAvoidRealMaskMaterials() && config.isMaskTarget(real)) return false;

        if (config.flashObfuscationAvoidExistingMaskedOrDecoy()) {
            if (blockMaskService.isMaskedFor(player, block.getLocation())) return false;
            if (decoyBlockService != null && decoyBlockService.isDecoyFor(player, block)) return false;
        }

        return !config.flashObfuscationRequireNotVisible() || !VisibilityUtil.visibleToBlock(player, block, config);
    }

    private Material chooseFakeMaterial(Material realMaterial) {
        List<Material> materials = config.flashObfuscationFakeMaterials();
        if (materials.isEmpty()) return null;

        for (int i = 0; i < 6; i++) {
            Material candidate = materials.get(ThreadLocalRandom.current().nextInt(materials.size()));
            if (candidate != realMaterial) return candidate;
        }
        return materials.get(0) == realMaterial && materials.size() > 1 ? materials.get(1) : materials.get(0);
    }

    private int randomLifetimeTicks() {
        int min = config.flashObfuscationMinLifetimeTicks();
        int max = config.flashObfuscationMaxLifetimeTicks();
        if (max < min) max = min;
        if (max == min) return min;
        return ThreadLocalRandom.current().nextInt(min, max + 1);
    }

    private void restoreFlash(Player player, BlockKey key) {
        Set<BlockKey> active = activeFlashesByPlayer.get(player.getUniqueId());
        if (active != null) {
            active.remove(key);
            if (active.isEmpty()) activeFlashesByPlayer.remove(player.getUniqueId());
        }

        if (player == null || !player.isOnline()) return;
        World world = Bukkit.getWorld(key.worldId());
        if (world == null || !player.getWorld().equals(world)) return;

        Block block = key.toLocation(world).getBlock();

        // Do not overwrite another AntiPie layer that took ownership of this
        // block while the flash was alive.
        if (blockMaskService.isMaskedFor(player, block.getLocation())) return;
        if (decoyBlockService != null && decoyBlockService.isDecoyFor(player, block)) return;

        player.sendBlockChange(block.getLocation(), block.getBlockData());
    }

    public void revealAllFor(Player player) {
        if (player == null) return;
        Set<BlockKey> active = activeFlashesByPlayer.remove(player.getUniqueId());
        if (active == null || active.isEmpty() || !player.isOnline()) return;

        World playerWorld = player.getWorld();
        for (BlockKey key : new ArrayList<>(active)) {
            World world = Bukkit.getWorld(key.worldId());
            if (world == null || !world.equals(playerWorld)) continue;
            Block block = key.toLocation(world).getBlock();
            player.sendBlockChange(block.getLocation(), block.getBlockData());
        }
    }

    public void revealAll() {
        for (Player player : Bukkit.getOnlinePlayers()) revealAllFor(player);
        activeFlashesByPlayer.clear();
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        activeFlashesByPlayer.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent event) {
        revealAllFor(event.getPlayer());
    }
}
