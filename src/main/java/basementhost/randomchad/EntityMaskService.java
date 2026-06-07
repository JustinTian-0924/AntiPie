package basementhost.randomchad;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Entity;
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

public final class EntityMaskService implements Listener {
    private final Plugin plugin;
    private final AntiPieConfig config;
    private final Map<UUID, Set<UUID>> hiddenByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, Set<Integer>> hiddenRuntimeIdsByPlayer = new ConcurrentHashMap<>();

    public EntityMaskService(Plugin plugin, AntiPieConfig config) {
        this.plugin = plugin;
        this.config = config;
    }

    public boolean shouldAffect(Player viewer) {
        return viewer != null
                && viewer.isOnline()
                && config.enabled()
                && config.entitiesEnabled()
                && config.worldAllowed(viewer.getWorld())
                && !viewer.hasPermission(config.bypassPermission());
    }

    public void scan(Player viewer) {
        if (!shouldAffect(viewer)) {
            revealAllFor(viewer);
            return;
        }

        Set<UUID> seenThisScan = new HashSet<>();
        for (Entity entity : viewer.getWorld().getNearbyEntities(viewer.getLocation(), config.maxDistance(), config.maxDistance(), config.maxDistance())) {
            if (!isSuppressedCandidate(entity)) continue;
            if (entity.getLocation().distance(viewer.getLocation()) > config.maxDistance()) continue;

            seenThisScan.add(entity.getUniqueId());
            if (shouldHide(viewer, entity)) {
                hide(viewer, entity);
            } else {
                show(viewer, entity);
            }
        }

        Set<UUID> hidden = hiddenByPlayer.getOrDefault(viewer.getUniqueId(), Collections.emptySet());
        for (UUID entityId : new HashSet<>(hidden)) {
            if (!seenThisScan.contains(entityId)) {
                Entity entity = findEntity(viewer.getWorld(), entityId);
                if (entity != null) show(viewer, entity);
                else hidden.remove(entityId);
            }
        }
    }

    public boolean isSuppressedCandidate(Entity entity) {
        if (entity == null) return false;
        if (entity instanceof Player) return false;
        return config.suppressTypes().contains(entity.getType());
    }

    public boolean shouldHide(Player viewer, Entity entity) {
        if (!shouldAffect(viewer)) return false;
        if (!isSuppressedCandidate(entity)) return false;
        if (!viewer.getWorld().equals(entity.getWorld())) return false;
        if (entity.getLocation().distance(viewer.getLocation()) > config.maxDistance()) return false;
        return !VisibilityUtil.visibleTo(viewer, entity, config);
    }

    public boolean isHiddenFor(Player viewer, Entity entity) {
        if (viewer == null || entity == null) return false;
        Set<UUID> hidden = hiddenByPlayer.get(viewer.getUniqueId());
        return hidden != null && hidden.contains(entity.getUniqueId());
    }

    public boolean isRuntimeIdHiddenFor(Player viewer, int runtimeEntityId) {
        if (viewer == null) return false;
        Set<Integer> hidden = hiddenRuntimeIdsByPlayer.get(viewer.getUniqueId());
        return hidden != null && hidden.contains(runtimeEntityId);
    }

    public void rememberHidden(Player viewer, Entity entity) {
        hiddenByPlayer.computeIfAbsent(viewer.getUniqueId(), ignored -> ConcurrentHashMap.newKeySet()).add(entity.getUniqueId());
        hiddenRuntimeIdsByPlayer.computeIfAbsent(viewer.getUniqueId(), ignored -> ConcurrentHashMap.newKeySet()).add(entity.getEntityId());
    }

    public void hide(Player viewer, Entity entity) {
        viewer.hideEntity(plugin, entity);
        rememberHidden(viewer, entity);
    }

    public void show(Player viewer, Entity entity) {
        viewer.showEntity(plugin, entity);
        Set<UUID> hidden = hiddenByPlayer.get(viewer.getUniqueId());
        if (hidden != null) hidden.remove(entity.getUniqueId());
        Set<Integer> hiddenRuntimeIds = hiddenRuntimeIdsByPlayer.get(viewer.getUniqueId());
        if (hiddenRuntimeIds != null) hiddenRuntimeIds.remove(entity.getEntityId());
    }

    public Entity findEntity(World world, UUID id) {
        for (Entity entity : world.getEntities()) {
            if (entity.getUniqueId().equals(id)) return entity;
        }
        return null;
    }

    public Entity findEntityByRuntimeId(World world, int entityId) {
        for (Entity entity : world.getEntities()) {
            if (entity.getEntityId() == entityId) return entity;
        }
        return null;
    }

    public void revealAllFor(Player viewer) {
        hiddenRuntimeIdsByPlayer.remove(viewer.getUniqueId());
        Set<UUID> ids = hiddenByPlayer.remove(viewer.getUniqueId());
        if (ids == null) return;
        for (UUID id : ids) {
            Entity entity = findEntity(viewer.getWorld(), id);
            if (entity != null) viewer.showEntity(plugin, entity);
        }
    }

    public void revealAll() {
        for (Player player : Bukkit.getOnlinePlayers()) revealAllFor(player);
        hiddenByPlayer.clear();
        hiddenRuntimeIdsByPlayer.clear();
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> scan(event.getPlayer()), 20L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        hiddenByPlayer.remove(event.getPlayer().getUniqueId());
        hiddenRuntimeIdsByPlayer.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent event) {
        revealAllFor(event.getPlayer());
    }
}
