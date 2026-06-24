package basementhost.randomchad;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.Openable;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class PlayerEspService implements Listener {
    private final Plugin plugin;
    private final PlayerEspConfig config;
    private final Map<UUID, Set<UUID>> hiddenTargetsByViewer = new ConcurrentHashMap<>();
    private final Map<PairKey, CachedVisibility> visibilityCache = new ConcurrentHashMap<>();

    private BukkitTask task;
    private int scanCursor = 0;
    private long tick = 0L;
    private long lastCacheCleanupMillis = 0L;

    public PlayerEspService(Plugin plugin, PlayerEspConfig config) {
        this.plugin = plugin;
        this.config = config;
    }

    public void start() {
        stopTaskOnly();
        tick = 0L;
        scanCursor = 0;

        task = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            tick++;
            if (!config.enabled()) return;
            if (tick % config.scanIntervalTicks() != 0L) return;

            List<Player> players = new ArrayList<>(Bukkit.getOnlinePlayers());
            if (players.isEmpty()) {
                hiddenTargetsByViewer.clear();
                visibilityCache.clear();
                return;
            }

            int budget = Math.min(config.maxViewersPerTick(), players.size());
            for (int i = 0; i < budget; i++) {
                if (scanCursor >= players.size()) scanCursor = 0;
                scan(players.get(scanCursor++));
            }
        }, 1L, 1L);
    }

    public void restart() {
        stopTaskOnly();
        visibilityCache.clear();
        if (!config.enabled()) {
            revealAll();
            return;
        }
        if (config.hideByDefaultUntilScanned()) {
            hideAllCandidatePairs();
        }
        start();
    }

    public void stop() {
        stopTaskOnly();
        revealAll();
        visibilityCache.clear();
    }

    private void stopTaskOnly() {
        if (task != null) {
            task.cancel();
            task = null;
        }
    }

    public void scan(Player viewer) {
        if (viewer == null || !viewer.isOnline()) return;

        if (!shouldProtectViewer(viewer)) {
            revealAllFor(viewer);
            return;
        }

        Set<UUID> seen = new HashSet<>();
        for (Player target : Bukkit.getOnlinePlayers()) {
            if (target.equals(viewer)) continue;
            seen.add(target.getUniqueId());

            if (!shouldConsiderTarget(viewer, target)) {
                show(viewer, target);
                continue;
            }

            if (shouldHide(viewer, target)) {
                hide(viewer, target);
            } else {
                show(viewer, target);
            }
        }

        pruneHidden(viewer, seen);
        cleanupCacheIfNeeded();
    }

    private boolean shouldProtectViewer(Player viewer) {
        if (!config.enabled()) return false;
        if (!config.worldAllowed(viewer.getWorld())) return false;
        if (isBypass(viewer)) return false;
        if (config.ignoredGameModes().contains(viewer.getGameMode())) return false;
        return true;
    }

    private boolean shouldConsiderTarget(Player viewer, Player target) {
        if (!target.isOnline()) return false;
        if (!viewer.getWorld().equals(target.getWorld())) return false;
        if (!config.worldAllowed(target.getWorld())) return false;
        if (isBypass(target)) return false;
        if (config.ignoredGameModes().contains(target.getGameMode())) return false;
        return true;
    }

    private boolean isBypass(Player player) {
        if (player.hasPermission(config.bypassPermission())) return true;
        return config.opsBypass() && player.isOp();
    }

    private boolean shouldHide(Player viewer, Player target) {
        double distanceSquared = viewer.getLocation().distanceSquared(target.getLocation());
        double close = config.closeRevealRadius();
        if (distanceSquared <= close * close) return false;

        double max = config.maxDistance();
        if (distanceSquared > max * max) return true;

        return !canSeeThroughWorld(viewer, target);
    }

    private boolean canSeeThroughWorld(Player viewer, Player target) {
        long now = System.currentTimeMillis();
        PairKey key = new PairKey(viewer.getUniqueId(), target.getUniqueId());
        long ttl = config.visibilityCacheTtlMs();
        if (ttl > 0L) {
            CachedVisibility cached = visibilityCache.get(key);
            if (cached != null && now - cached.createdAtMillis <= ttl) {
                return cached.visible;
            }
        }

        boolean visible = computeCanSeeThroughWorld(viewer, target);
        if (ttl > 0L) {
            visibilityCache.put(key, new CachedVisibility(visible, now));
        }
        return visible;
    }

    private boolean computeCanSeeThroughWorld(Player viewer, Player target) {
        Location from = viewer.getEyeLocation();

        if ("EYES_ONLY".equalsIgnoreCase(config.sampleMode())) {
            return rayClear(from, target.getEyeLocation());
        }

        double height = Math.max(1.62D, target.getHeight());
        Location base = target.getLocation();

        // At least one clear ray means the target is reasonably visible.
        return rayClear(from, target.getEyeLocation())
                || rayClear(from, base.clone().add(0.0D, height * 0.65D, 0.0D))
                || rayClear(from, base.clone().add(0.0D, height * 0.35D, 0.0D));
    }

    private boolean rayClear(Location from, Location to) {
        if (from.getWorld() == null || to.getWorld() == null) return false;
        if (!from.getWorld().equals(to.getWorld())) return false;

        World world = from.getWorld();
        Vector delta = to.toVector().subtract(from.toVector());
        double distance = delta.length();
        if (distance <= 0.0001D) return true;

        Vector direction = delta.normalize();
        double step = config.rayStep();

        // Skip the first/last small segment so the viewer's own eye block and
        // the target's body block do not falsely count as blockers.
        for (double travelled = 0.35D; travelled < distance - 0.35D; travelled += step) {
            Location sample = from.clone().add(direction.clone().multiply(travelled));
            Block block = world.getBlockAt(sample);
            if (isBlockingVisibility(block)) {
                return false;
            }
        }
        return true;
    }

    private boolean isBlockingVisibility(Block block) {
        if (block == null) return false;
        Material type = block.getType();
        if (type.isAir()) return false;
        if (config.transparentWhitelist().contains(type)) return false;

        if (!config.liquidsBlockVisibility()) {
            if (type == Material.WATER || type == Material.LAVA) return false;
        }

        if (config.additionalBlockers().contains(type)) {
            if (block.getBlockData() instanceof Openable openable && openable.isOpen()) {
                return false;
            }
            return true;
        }

        if (config.useOccludingBlocksAsBlockers() && type.isOccluding()) {
            return true;
        }

        return false;
    }

    private void hide(Player viewer, Player target) {
        Set<UUID> hidden = hiddenTargetsByViewer.computeIfAbsent(viewer.getUniqueId(), ignored -> ConcurrentHashMap.newKeySet());
        if (hidden.add(target.getUniqueId())) {
            viewer.hidePlayer(plugin, target);
            if (config.debugVerbose()) {
                plugin.getLogger().info("PlayerESP hide " + target.getName() + " from " + viewer.getName());
            }
        }
    }

    private void show(Player viewer, Player target) {
        Set<UUID> hidden = hiddenTargetsByViewer.get(viewer.getUniqueId());
        if (hidden == null) return;

        if (hidden.remove(target.getUniqueId())) {
            viewer.showPlayer(plugin, target);
            if (hidden.isEmpty()) hiddenTargetsByViewer.remove(viewer.getUniqueId());
            if (config.debugVerbose()) {
                plugin.getLogger().info("PlayerESP show " + target.getName() + " to " + viewer.getName());
            }
        }
    }

    private void pruneHidden(Player viewer, Set<UUID> seen) {
        Set<UUID> hidden = hiddenTargetsByViewer.get(viewer.getUniqueId());
        if (hidden == null || hidden.isEmpty()) return;

        for (UUID targetId : new HashSet<>(hidden)) {
            Player target = Bukkit.getPlayer(targetId);
            if (target == null || !target.isOnline() || !seen.contains(targetId) || !shouldConsiderTarget(viewer, target)) {
                if (target != null && target.isOnline()) {
                    viewer.showPlayer(plugin, target);
                }
                hidden.remove(targetId);
            }
        }

        if (hidden.isEmpty()) hiddenTargetsByViewer.remove(viewer.getUniqueId());
    }

    private void hideAllCandidatePairs() {
        if (!config.enabled() || !config.hideByDefaultUntilScanned()) return;
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            hideCandidatesFor(viewer);
        }
    }

    private void hideCandidatesFor(Player viewer) {
        if (!shouldProtectViewer(viewer)) return;
        for (Player target : Bukkit.getOnlinePlayers()) {
            if (target.equals(viewer)) continue;
            if (!shouldConsiderTarget(viewer, target)) continue;
            hide(viewer, target);
        }
    }

    public void revealAllFor(Player viewer) {
        if (viewer == null) return;
        Set<UUID> hidden = hiddenTargetsByViewer.remove(viewer.getUniqueId());
        if (hidden == null) return;

        for (UUID targetId : hidden) {
            Player target = Bukkit.getPlayer(targetId);
            if (target != null && target.isOnline()) {
                viewer.showPlayer(plugin, target);
            }
        }
    }

    public void revealAll() {
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            revealAllFor(viewer);
        }
        hiddenTargetsByViewer.clear();
    }

    private void cleanupCacheIfNeeded() {
        long ttl = config.visibilityCacheTtlMs();
        if (ttl <= 0L) return;

        long now = System.currentTimeMillis();
        if (visibilityCache.size() < 2048 && now - lastCacheCleanupMillis < 5000L) return;
        lastCacheCleanupMillis = now;

        Iterator<Map.Entry<PairKey, CachedVisibility>> iterator = visibilityCache.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<PairKey, CachedVisibility> entry = iterator.next();
            if (now - entry.getValue().createdAtMillis > ttl) {
                iterator.remove();
            }
        }

        if (visibilityCache.size() > 50000) {
            visibilityCache.clear();
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        if (!config.enabled()) return;
        if (!config.hideByDefaultUntilScanned()) return;

        Player joined = event.getPlayer();
        hideCandidatesFor(joined);
        for (Player other : Bukkit.getOnlinePlayers()) {
            if (other.equals(joined)) continue;
            if (shouldProtectViewer(other) && shouldConsiderTarget(other, joined)) {
                hide(other, joined);
            }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        hiddenTargetsByViewer.remove(event.getPlayer().getUniqueId());
        for (Set<UUID> hidden : hiddenTargetsByViewer.values()) {
            hidden.remove(event.getPlayer().getUniqueId());
        }
        visibilityCache.keySet().removeIf(key -> key.viewerId.equals(event.getPlayer().getUniqueId()) || key.targetId.equals(event.getPlayer().getUniqueId()));
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent event) {
        Player player = event.getPlayer();
        revealAllFor(player);
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            if (!viewer.equals(player)) show(viewer, player);
        }
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!player.isOnline()) return;
            if (config.hideByDefaultUntilScanned()) {
                hideCandidatesFor(player);
                for (Player other : Bukkit.getOnlinePlayers()) {
                    if (!other.equals(player) && shouldProtectViewer(other) && shouldConsiderTarget(other, player)) {
                        hide(other, player);
                    }
                }
            }
            scan(player);
        }, 1L);
    }

    @EventHandler
    public void onTeleport(PlayerTeleportEvent event) {
        Player player = event.getPlayer();
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!player.isOnline() || !config.enabled()) return;
            if (config.hideByDefaultUntilScanned()) {
                hideCandidatesFor(player);
                for (Player other : Bukkit.getOnlinePlayers()) {
                    if (!other.equals(player) && shouldProtectViewer(other) && shouldConsiderTarget(other, player)) {
                        hide(other, player);
                    }
                }
            }
            scan(player);
        }, 1L);
    }

    private record CachedVisibility(boolean visible, long createdAtMillis) {}
    private record PairKey(UUID viewerId, UUID targetId) {}
}
