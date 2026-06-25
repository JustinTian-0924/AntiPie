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
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Sends client-only fake storage / functional blocks to players in locations
 * they cannot directly see. The server world is never modified.
 *
 * Purpose:
 * - add noise for Pie Chart / storage ESP style cheating;
 * - avoid changing normal gameplay because decoys are removed when visible/close.
 */
public final class DecoyBlockService implements Listener {
    private final Plugin plugin;
    private final AntiPieConfig config;
    private final Map<UUID, Map<BlockKey, Material>> decoysByPlayer = new ConcurrentHashMap<>();

    public DecoyBlockService(Plugin plugin, AntiPieConfig config) {
        this.plugin = plugin;
        this.config = config;
    }

    public boolean shouldAffect(Player player) {
        return player != null
                && player.isOnline()
                && config.enabled()
                && config.obfuscationEnabled()
                && config.worldAllowed(player.getWorld())
                && !player.hasPermission(config.bypassPermission())
                && !config.obfuscationFakeMaterials().isEmpty()
                && config.obfuscationMaxDecoysPerPlayer() > 0;
    }

    public void scan(Player player) {
        if (!shouldAffect(player)) {
            revealAllFor(player);
            return;
        }

        Map<BlockKey, Material> decoys = decoysByPlayer.computeIfAbsent(
                player.getUniqueId(), ignored -> new ConcurrentHashMap<>()
        );

        VisibilityBudget budget = new VisibilityBudget(
                config.obfuscationMaxExistingLosChecksPerScan(),
                config.obfuscationMaxNewLosChecksPerScan()
        );

        pruneInvalidDecoys(player, decoys, budget);
        trimToMax(player, decoys);
        fillDecoys(player, decoys, budget);
    }

    private void pruneInvalidDecoys(Player player, Map<BlockKey, Material> decoys, VisibilityBudget budget) {
        if (decoys.isEmpty()) return;

        World world = player.getWorld();
        UUID worldId = world.getUID();
        Iterator<BlockKey> iterator = decoys.keySet().iterator();
        while (iterator.hasNext()) {
            BlockKey key = iterator.next();
            if (!worldId.equals(key.worldId())) {
                iterator.remove();
                continue;
            }

            Block block = key.toLocation(world).getBlock();
            if (!isValidExistingDecoy(player, block, budget)) {
                reveal(player, block);
                iterator.remove();
            }
        }
    }

    private void trimToMax(Player player, Map<BlockKey, Material> decoys) {
        int max = config.obfuscationMaxDecoysPerPlayer();
        if (decoys.size() <= max) return;

        World world = player.getWorld();
        Iterator<BlockKey> iterator = decoys.keySet().iterator();
        while (decoys.size() > max && iterator.hasNext()) {
            BlockKey key = iterator.next();
            if (world.getUID().equals(key.worldId())) {
                reveal(player, key.toLocation(world).getBlock());
            }
            iterator.remove();
        }
    }

    private void fillDecoys(Player player, Map<BlockKey, Material> decoys, VisibilityBudget budget) {
        int target = Math.min(config.obfuscationTargetDecoysPerPlayer(), config.obfuscationMaxDecoysPerPlayer());
        if (decoys.size() >= target) return;

        int need = Math.min(config.obfuscationNewDecoysPerScan(), target - decoys.size());
        if (need <= 0) return;

        int placed = 0;
        int attempts = 0;
        int maxAttempts = config.obfuscationCandidateAttemptsPerScan();

        while (placed < need && attempts < maxAttempts) {
            attempts++;
            Block block = randomCandidateBlock(player, budget);
            if (block == null) continue;

            BlockKey key = BlockKey.of(block);
            if (decoys.containsKey(key)) continue;

            Material fake = chooseFakeMaterial(block.getType());
            if (fake == null) continue;

            player.sendBlockChange(block.getLocation(), fake.createBlockData());
            decoys.put(key, fake);
            placed++;

            if (config.debugVerbose()) {
                plugin.getLogger().info("Sent decoy " + fake + " to " + player.getName()
                        + " at " + block.getX() + "," + block.getY() + "," + block.getZ());
            }
        }
    }

    private Block randomCandidateBlock(Player player, VisibilityBudget budget) {
        World world = player.getWorld();
        Location origin = player.getLocation();
        ThreadLocalRandom random = ThreadLocalRandom.current();

        double min = config.obfuscationMinDistance();
        double max = config.obfuscationMaxDistance();
        if (max <= min) max = min + 1.0D;

        // Uniform-ish distribution across area, not just near the player.
        double radiusSquared = (min * min) + random.nextDouble() * ((max * max) - (min * min));
        double radius = Math.sqrt(radiusSquared);
        double angle = random.nextDouble(Math.PI * 2.0D);

        int x = (int) Math.floor(origin.getX() + Math.cos(angle) * radius);
        int z = (int) Math.floor(origin.getZ() + Math.sin(angle) * radius);
        int y = origin.getBlockY() + random.nextInt(config.obfuscationMinYOffset(), config.obfuscationMaxYOffset() + 1);

        y = Math.max(world.getMinHeight(), Math.min(world.getMaxHeight() - 1, y));

        int chunkX = x >> 4;
        int chunkZ = z >> 4;
        if (!world.isChunkLoaded(chunkX, chunkZ)) return null;

        Block block = world.getBlockAt(x, y, z);
        if (!isValidNewDecoy(player, block, budget)) return null;
        return block;
    }

    private boolean isValidNewDecoy(Player player, Block block, VisibilityBudget budget) {
        if (!isBasicValidTarget(player, block)) return false;
        if (!config.obfuscationRequireNotVisible()) return true;

        // Cheap FOV precheck: candidates outside the player's view cone are
        // treated as not visible without running full block LOS. This is safe
        // enough for decoy generation and saves most VisibilityUtil calls.
        if (config.obfuscationCheapFovBeforeLos() && definitelyOutsideViewCone(player, block)) return true;

        if (!budget.tryUseNewLos()) return false;
        return !VisibilityUtil.visibleToBlock(player, block, config);
    }

    private boolean isValidExistingDecoy(Player player, Block block, VisibilityBudget budget) {
        if (!isBasicValidTarget(player, block)) return false;
        if (!config.obfuscationRemoveWhenVisible()) return true;

        // Always remove very close decoys with a cheap distance check. Close fake
        // blocks are much more noticeable to normal players.
        if (isCloseToPlayer(player, block, config.closeRevealRadius())) return false;

        if (config.obfuscationCheapFovBeforeLos() && definitelyOutsideViewCone(player, block)) return true;

        // Existing decoys may stay until the next maintenance pass if the LOS
        // budget is exhausted. This trades a rare lingering fake block for lower
        // main-thread cost; new decoys are stricter and are skipped instead.
        if (!budget.tryUseExistingLos()) return true;
        return !VisibilityUtil.visibleToBlock(player, block, config);
    }

    private boolean definitelyOutsideViewCone(Player player, Block block) {
        Location eye = player.getEyeLocation();
        Location center = block.getLocation().toCenterLocation();
        double dx = center.getX() - eye.getX();
        double dy = center.getY() - eye.getY();
        double dz = center.getZ() - eye.getZ();
        double lenSq = dx * dx + dy * dy + dz * dz;
        if (lenSq <= 0.000001D) return false;

        double invLen = 1.0D / Math.sqrt(lenSq);
        org.bukkit.util.Vector dir = eye.getDirection();
        double dot = (dx * invLen * dir.getX()) + (dy * invLen * dir.getY()) + (dz * invLen * dir.getZ());
        double threshold = Math.cos(Math.toRadians(Math.max(1.0D, config.fieldOfViewDegrees()) * 0.5D));
        return dot < threshold;
    }

    private boolean isCloseToPlayer(Player player, Block block, double radius) {
        if (radius <= 0.0D) return false;
        Location eye = player.getEyeLocation();
        Location center = block.getLocation().toCenterLocation();
        double dx = center.getX() - eye.getX();
        double dy = center.getY() - eye.getY();
        double dz = center.getZ() - eye.getZ();
        return (dx * dx + dy * dy + dz * dz) <= radius * radius;
    }

    private boolean isBasicValidTarget(Player player, Block block) {
        if (block == null || !player.getWorld().equals(block.getWorld())) return false;

        double distance = player.getLocation().distance(block.getLocation().toCenterLocation());
        if (distance < config.obfuscationMinDistance()) return false;
        if (distance > config.obfuscationMaxDistance()) return false;

        Material real = block.getType();
        if (real.isAir()) return false;
        if (config.obfuscationAvoidRealMaskMaterials() && config.isMaskTarget(real)) return false;

        if (config.obfuscationRequireSolidRealBlock() && !isSolidCoverBlock(block)) return false;

        return true;
    }

    private boolean isSolidCoverBlock(Block block) {
        Material type = block.getType();
        if (type.isAir()) return false;
        if (!type.isOccluding()) return false;
        return !block.isPassable();
    }

    private Material chooseFakeMaterial(Material realMaterial) {
        List<Material> materials = config.obfuscationFakeMaterials();
        if (materials.isEmpty()) return null;

        // Try a few times to avoid sending a no-op block change.
        for (int i = 0; i < 6; i++) {
            Material candidate = materials.get(ThreadLocalRandom.current().nextInt(materials.size()));
            if (candidate != realMaterial) return candidate;
        }
        return materials.get(0) == realMaterial && materials.size() > 1 ? materials.get(1) : materials.get(0);
    }

    private void reveal(Player player, Block block) {
        if (player == null || block == null || !player.isOnline()) return;
        if (!player.getWorld().equals(block.getWorld())) return;
        player.sendBlockChange(block.getLocation(), block.getBlockData());
    }

    public void revealAllFor(Player player) {
        if (player == null) return;
        Map<BlockKey, Material> decoys = decoysByPlayer.remove(player.getUniqueId());
        if (decoys == null || decoys.isEmpty()) return;

        if (!player.isOnline()) return;
        World world = player.getWorld();
        UUID worldId = world.getUID();
        for (BlockKey key : new ArrayList<>(decoys.keySet())) {
            if (!worldId.equals(key.worldId())) continue;
            reveal(player, key.toLocation(world).getBlock());
        }
    }

    public void revealAll() {
        for (Player player : Bukkit.getOnlinePlayers()) revealAllFor(player);
        decoysByPlayer.clear();
    }

    public boolean isDecoyFor(Player player, Block block) {
        if (player == null || block == null) return false;
        Map<BlockKey, Material> decoys = decoysByPlayer.get(player.getUniqueId());
        return decoys != null && decoys.containsKey(BlockKey.of(block));
    }

    public int decoyCount(Player player) {
        Map<BlockKey, Material> decoys = decoysByPlayer.get(player.getUniqueId());
        return decoys == null ? 0 : decoys.size();
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> scan(event.getPlayer()), 40L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        decoysByPlayer.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent event) {
        decoysByPlayer.remove(event.getPlayer().getUniqueId());
    }
    private static final class VisibilityBudget {
        private int existingLosRemaining;
        private int newLosRemaining;

        private VisibilityBudget(int existingLosRemaining, int newLosRemaining) {
            this.existingLosRemaining = Math.max(0, existingLosRemaining);
            this.newLosRemaining = Math.max(0, newLosRemaining);
        }

        private boolean tryUseExistingLos() {
            if (existingLosRemaining <= 0) return false;
            existingLosRemaining--;
            return true;
        }

        private boolean tryUseNewLos() {
            if (newLosRemaining <= 0) return false;
            newLosRemaining--;
            return true;
        }
    }

}
