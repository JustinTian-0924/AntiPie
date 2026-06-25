package basementhost.randomchad;

import com.comphenix.protocol.PacketType;
import com.comphenix.protocol.ProtocolLibrary;
import com.comphenix.protocol.ProtocolManager;
import com.comphenix.protocol.events.ListenerPriority;
import com.comphenix.protocol.events.PacketAdapter;
import com.comphenix.protocol.events.PacketContainer;
import com.comphenix.protocol.events.PacketEvent;
import com.comphenix.protocol.reflect.StructureModifier;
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

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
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
    private final Map<UUID, Set<Integer>> hiddenEntityIdsByViewer = new ConcurrentHashMap<>();
    private final Map<PairKey, CachedVisibility> visibilityCache = new ConcurrentHashMap<>();

    private BukkitTask task;
    private int scanCursor = 0;
    private long tick = 0L;
    private long lastCacheCleanupMillis = 0L;
    private ProtocolManager protocolManager;
    private PacketAdapter hiddenTrackingListener;

    public PlayerEspService(Plugin plugin, PlayerEspConfig config) {
        this.plugin = plugin;
        this.config = config;
    }

    public void start() {
        stopTaskOnly();
        registerProtocolListener();
        tick = 0L;
        scanCursor = 0;

        task = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            tick++;
            if (!config.enabled()) return;
            if (tick % config.scanIntervalTicks() != 0L) return;

            List<Player> players = new ArrayList<>(Bukkit.getOnlinePlayers());
            if (players.isEmpty()) {
                hiddenTargetsByViewer.clear();
                hiddenEntityIdsByViewer.clear();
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
        unregisterProtocolListener();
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
        unregisterProtocolListener();
        revealAll();
        visibilityCache.clear();
    }

    private void stopTaskOnly() {
        if (task != null) {
            task.cancel();
            task = null;
        }
    }

    private void registerProtocolListener() {
        unregisterProtocolListener();
        if (!config.enabled() || !config.cancelHiddenTrackingPackets()) return;
        if (!usesPacketEntityDestroyMode() && !usesFakeTeleportMode()) return;
        if (Bukkit.getPluginManager().getPlugin("ProtocolLib") == null) return;

        protocolManager = ProtocolLibrary.getProtocolManager();
        List<PacketType> types = new ArrayList<>();

        // Prevent a hidden player entity from reappearing through normal entity
        // tracking packets. We intentionally do NOT cancel PLAYER_INFO packets,
        // because those control the tab list.
        types.add(PacketType.Play.Server.SPAWN_ENTITY);
        // NAMED_ENTITY_SPAWN exists as an old compatibility constant on some
        // ProtocolLib builds, but is unregistered on modern Minecraft versions.
        // Adding an unregistered PacketType causes the reload warning:
        // "tried to register listener for unknown packet NAMED_ENTITY_SPAWN".
        // Only add it when ProtocolLib reports it as usable.
        addPacketTypeIfUsable(types, "NAMED_ENTITY_SPAWN");
        types.add(PacketType.Play.Server.ENTITY_METADATA);
        types.add(PacketType.Play.Server.ENTITY_EQUIPMENT);
        types.add(PacketType.Play.Server.ENTITY_TELEPORT);
        types.add(PacketType.Play.Server.REL_ENTITY_MOVE);
        types.add(PacketType.Play.Server.REL_ENTITY_MOVE_LOOK);
        types.add(PacketType.Play.Server.ENTITY_LOOK);
        types.add(PacketType.Play.Server.ENTITY_VELOCITY);
        types.add(PacketType.Play.Server.ENTITY_HEAD_ROTATION);
        types.add(PacketType.Play.Server.ANIMATION);

        hiddenTrackingListener = new PacketAdapter(plugin, ListenerPriority.HIGH, types.toArray(new PacketType[0])) {
            @Override
            public void onPacketSending(PacketEvent event) {
                Player viewer = event.getPlayer();
                if (viewer == null) return;

                Integer entityId = readEntityId(event.getPacket());
                if (entityId == null) return;

                Set<Integer> hidden = hiddenEntityIdsByViewer.get(viewer.getUniqueId());
                if (hidden != null && hidden.contains(entityId)) {
                    event.setCancelled(true);
                }
            }
        };
        protocolManager.addPacketListener(hiddenTrackingListener);
    }

    private void addPacketTypeIfUsable(List<PacketType> types, String fieldName) {
        try {
            Object value = PacketType.Play.Server.class.getField(fieldName).get(null);
            if (!(value instanceof PacketType packetType)) return;
            if (!isUsablePacketType(packetType)) return;
            types.add(packetType);
        } catch (Throwable ignored) {
            // Packet name not present on this ProtocolLib/Minecraft version.
        }
    }

    private boolean isUsablePacketType(PacketType packetType) {
        try {
            Method method = PacketType.class.getMethod("isSupported");
            Object result = method.invoke(packetType);
            if (result instanceof Boolean supported) return supported;
        } catch (Throwable ignored) {
            // Older ProtocolLib builds may not expose isSupported().
        }

        // Last-resort guard for ProtocolLib builds where the field exists but
        // the packet is explicitly marked unregistered in toString().
        try {
            String text = String.valueOf(packetType).toLowerCase(java.util.Locale.ROOT);
            if (text.contains("unregistered") || text.contains("unknown")) return false;
        } catch (Throwable ignored) {
            // Keep compatibility with unusual ProtocolLib builds.
        }
        return true;
    }

    private void unregisterProtocolListener() {
        if (hiddenTrackingListener == null) return;
        try {
            if (protocolManager == null && Bukkit.getPluginManager().getPlugin("ProtocolLib") != null) {
                protocolManager = ProtocolLibrary.getProtocolManager();
            }
            if (protocolManager != null) protocolManager.removePacketListener(hiddenTrackingListener);
        } catch (Throwable ignored) {
            // Plugin reload / shutdown safety.
        }
        hiddenTrackingListener = null;
    }

    private Integer readEntityId(PacketContainer packet) {
        try {
            return packet.getIntegers().read(0);
        } catch (Throwable ignored) {
            return null;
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
        int allowedBlockers = allowedBlockersForDistance(distance);
        int blockers = 0;
        int lastX = Integer.MIN_VALUE;
        int lastY = Integer.MIN_VALUE;
        int lastZ = Integer.MIN_VALUE;

        // Skip the first/last small segment so the viewer's own eye block and
        // the target's body block do not falsely count as blockers.
        for (double travelled = 0.35D; travelled < distance - 0.35D; travelled += step) {
            Location sample = from.clone().add(direction.clone().multiply(travelled));
            Block block = world.getBlockAt(sample);
            if (!isBlockingVisibility(block)) continue;

            int x = block.getX();
            int y = block.getY();
            int z = block.getZ();
            if (x == lastX && y == lastY && z == lastZ) continue;

            lastX = x;
            lastY = y;
            lastZ = z;
            blockers++;
            if (blockers > allowedBlockers) return false;
        }
        return true;
    }

    private int allowedBlockersForDistance(double distance) {
        if (!config.revealThroughThinWalls()) return 0;
        if (config.thinWallMaxDistance() > 0.0D && distance > config.thinWallMaxDistance()) return 0;
        return config.maxBlockingBlocksToReveal();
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
        Set<Integer> hiddenIds = hiddenEntityIdsByViewer.computeIfAbsent(viewer.getUniqueId(), ignored -> ConcurrentHashMap.newKeySet());
        boolean newlyHidden = hidden.add(target.getUniqueId());
        hiddenIds.add(target.getEntityId());

        if (newlyHidden || usesFakeTeleportMode() || usesPacketEntityDestroyMode()) {
            hideEntityButKeepTab(viewer, target);
            if (config.debugVerbose() && newlyHidden) {
                plugin.getLogger().info("PlayerESP hide " + target.getName() + " from " + viewer.getName());
            }
        }
    }

    private void show(Player viewer, Player target) {
        Set<UUID> hidden = hiddenTargetsByViewer.get(viewer.getUniqueId());
        if (hidden == null) return;

        if (hidden.remove(target.getUniqueId())) {
            Set<Integer> hiddenIds = hiddenEntityIdsByViewer.get(viewer.getUniqueId());
            if (hiddenIds != null) {
                hiddenIds.remove(target.getEntityId());
                if (hiddenIds.isEmpty()) hiddenEntityIdsByViewer.remove(viewer.getUniqueId());
            }

            showEntityButKeepTab(viewer, target);
            if (hidden.isEmpty()) hiddenTargetsByViewer.remove(viewer.getUniqueId());
            if (config.debugVerbose()) {
                plugin.getLogger().info("PlayerESP show " + target.getName() + " to " + viewer.getName());
            }
        }
    }

    private boolean usesFakeTeleportMode() {
        return "FAKE_TELEPORT".equalsIgnoreCase(config.hidingMode());
    }

    private boolean usesPacketEntityDestroyMode() {
        return "PACKET_ENTITY_DESTROY".equalsIgnoreCase(config.hidingMode())
                || "ENTITY_DESTROY".equalsIgnoreCase(config.hidingMode())
                || "PACKET_DESTROY".equalsIgnoreCase(config.hidingMode());
    }

    private void hideEntityButKeepTab(Player viewer, Player target) {
        if (usesPacketEntityDestroyMode()) {
            if (sendEntityDestroy(viewer, target)) return;
            if (!config.fallbackToBukkitHide()) return;
        }

        if (usesFakeTeleportMode()) {
            if (sendFakeTeleport(viewer, target)) return;
            if (!config.fallbackToBukkitHide()) return;
        }

        // Last-resort fallback. This works for entity hiding, but vanilla clients
        // may also remove the target from the tab list. Keep fallback disabled
        // if tablist preservation matters.
        viewer.hidePlayer(plugin, target);
    }

    private void showEntityButKeepTab(Player viewer, Player target) {
        if (usesPacketEntityDestroyMode()) {
            // Hidden state is already cleared before this method is called, so
            // the ProtocolLib listener will no longer cancel the respawn/update.
            if (tryProtocolUpdateEntity(viewer, target)) {
                sendRealTeleport(viewer, target);
                return;
            }
            if (sendRealTeleport(viewer, target)) return;
            if (!config.fallbackToBukkitHide()) return;
        }

        if (usesFakeTeleportMode()) {
            if (sendRealTeleport(viewer, target)) return;
            if (tryProtocolUpdateEntity(viewer, target)) return;
            if (!config.fallbackToBukkitHide()) return;
        }

        viewer.showPlayer(plugin, target);
    }

    private boolean sendEntityDestroy(Player viewer, Player target) {
        try {
            if (protocolManager == null) protocolManager = ProtocolLibrary.getProtocolManager();
            PacketContainer packet = protocolManager.createPacket(PacketType.Play.Server.ENTITY_DESTROY);
            int entityId = target.getEntityId();

            boolean written = false;

            // Older protocol structures used int[].
            try {
                packet.getIntegerArrays().write(0, new int[]{entityId});
                written = true;
            } catch (Throwable ignored) {
                // Try modern IntList structure below.
            }

            if (!written) {
                try {
                    Object intList = Class.forName("it.unimi.dsi.fastutil.ints.IntArrayList")
                            .getConstructor(int[].class)
                            .newInstance((Object) new int[]{entityId});

                    @SuppressWarnings({"rawtypes", "unchecked"})
                    StructureModifier intLists = packet.getIntLists();
                    intLists.write(0, intList);
                    written = true;
                } catch (Throwable ignored) {
                    // Some ProtocolLib builds expose a different modifier layout.
                }
            }

            if (!written) {
                try {
                    packet.getIntegers().write(0, entityId);
                    written = true;
                } catch (Throwable ignored) {
                    // No supported destroy packet structure was found.
                }
            }

            if (!written) return false;
            protocolManager.sendServerPacket(viewer, packet);
            return true;
        } catch (Throwable ex) {
            if (config.debugVerbose()) {
                plugin.getLogger().warning("PlayerESP failed to send entity destroy packet: " + ex.getMessage());
            }
            return false;
        }
    }

    private boolean sendFakeTeleport(Player viewer, Player target) {
        Location real = target.getLocation();
        double horizontal = config.fakeTeleportHorizontalOffset();
        double vertical = config.fakeTeleportVerticalOffset();

        int hash = viewer.getUniqueId().hashCode() ^ Integer.rotateLeft(target.getUniqueId().hashCode(), 13);
        double angle = (Math.floorMod(hash, 3600) / 3600.0D) * Math.PI * 2.0D;
        double fakeX = real.getX() + Math.cos(angle) * horizontal;
        double fakeZ = real.getZ() + Math.sin(angle) * horizontal;
        double fakeY = real.getWorld().getMinHeight() - vertical;

        Location fake = new Location(real.getWorld(), fakeX, fakeY, fakeZ, real.getYaw(), real.getPitch());
        return sendTeleportPacket(viewer, target, fake);
    }

    private boolean sendRealTeleport(Player viewer, Player target) {
        return sendTeleportPacket(viewer, target, target.getLocation());
    }

    private boolean sendTeleportPacket(Player viewer, Player target, Location location) {
        try {
            if (protocolManager == null) protocolManager = ProtocolLibrary.getProtocolManager();
            PacketContainer packet = protocolManager.createPacket(PacketType.Play.Server.ENTITY_TELEPORT);
            packet.getIntegers().write(0, target.getEntityId());
            packet.getDoubles().write(0, location.getX());
            packet.getDoubles().write(1, location.getY());
            packet.getDoubles().write(2, location.getZ());
            packet.getBytes().write(0, angleToByte(location.getYaw()));
            packet.getBytes().write(1, angleToByte(location.getPitch()));
            packet.getBooleans().write(0, target.isOnGround());
            protocolManager.sendServerPacket(viewer, packet);
            return true;
        } catch (Throwable ex) {
            if (config.debugVerbose()) {
                plugin.getLogger().warning("PlayerESP failed to send fake teleport packet: " + ex.getMessage());
            }
            return false;
        }
    }

    private boolean tryProtocolUpdateEntity(Player viewer, Player target) {
        try {
            if (protocolManager == null) protocolManager = ProtocolLibrary.getProtocolManager();
            Method method = protocolManager.getClass().getMethod("updateEntity", org.bukkit.entity.Entity.class, List.class);
            method.invoke(protocolManager, target, Collections.singletonList(viewer));
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private byte angleToByte(float angle) {
        return (byte) Math.floor(angle * 256.0F / 360.0F);
    }

    private void pruneHidden(Player viewer, Set<UUID> seen) {
        Set<UUID> hidden = hiddenTargetsByViewer.get(viewer.getUniqueId());
        if (hidden == null || hidden.isEmpty()) return;

        for (UUID targetId : new HashSet<>(hidden)) {
            Player target = Bukkit.getPlayer(targetId);
            if (target == null || !target.isOnline() || !seen.contains(targetId) || !shouldConsiderTarget(viewer, target)) {
                if (target != null && target.isOnline()) {
                    show(viewer, target);
                } else {
                    hidden.remove(targetId);
                }
            }
        }

        if (hidden.isEmpty()) {
            hiddenTargetsByViewer.remove(viewer.getUniqueId());
            hiddenEntityIdsByViewer.remove(viewer.getUniqueId());
        }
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
        hiddenEntityIdsByViewer.remove(viewer.getUniqueId());
        if (hidden == null) return;

        for (UUID targetId : hidden) {
            Player target = Bukkit.getPlayer(targetId);
            if (target != null && target.isOnline()) {
                showEntityButKeepTab(viewer, target);
            }
        }
    }

    public void revealAll() {
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            revealAllFor(viewer);
        }
        hiddenTargetsByViewer.clear();
        hiddenEntityIdsByViewer.clear();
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
        hiddenEntityIdsByViewer.remove(event.getPlayer().getUniqueId());
        for (Set<UUID> hidden : hiddenTargetsByViewer.values()) {
            hidden.remove(event.getPlayer().getUniqueId());
        }
        for (Set<Integer> hiddenIds : hiddenEntityIdsByViewer.values()) {
            hiddenIds.remove(event.getPlayer().getEntityId());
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
