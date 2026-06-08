package basementhost.randomchad;

import com.comphenix.protocol.PacketType;
import com.comphenix.protocol.ProtocolLibrary;
import com.comphenix.protocol.ProtocolManager;
import com.comphenix.protocol.events.ListenerPriority;
import com.comphenix.protocol.events.PacketAdapter;
import com.comphenix.protocol.events.PacketContainer;
import com.comphenix.protocol.events.PacketEvent;
import com.comphenix.protocol.wrappers.BlockPosition;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class ProtocolMaskService {
    private final Plugin plugin;
    private final AntiPieConfig config;
    private final BlockEntityMaskService blockEntityMaskService;
    private final EntityMaskService entityMaskService;
    private final Map<UUID, Map<Long, Long>> lastChunkRemaskMillisByPlayer = new ConcurrentHashMap<>();

    private ProtocolManager protocolManager;
    private PacketAdapter mapChunkListener;
    private PacketAdapter blockEntityDataListener;
    private PacketAdapter entitySpawnListener;
    private PacketAdapter entityTrackingListener;

    public ProtocolMaskService(
            Plugin plugin,
            AntiPieConfig config,
            BlockEntityMaskService blockEntityMaskService,
            EntityMaskService entityMaskService
    ) {
        this.plugin = plugin;
        this.config = config;
        this.blockEntityMaskService = blockEntityMaskService;
        this.entityMaskService = entityMaskService;
    }

    public boolean available() {
        return Bukkit.getPluginManager().getPlugin("ProtocolLib") != null;
    }

    public void register() {
        unregister();
        lastChunkRemaskMillisByPlayer.clear();

        if (!config.enabled() || !config.protocolEnabled()) return;
        if (!available()) {
            plugin.getLogger().warning("ProtocolLib was not found. AntiPie will keep using Paper API masking only.");
            return;
        }

        protocolManager = ProtocolLibrary.getProtocolManager();
        registerChunkRemaskListener();
        registerBlockEntityDataListener();
        registerEntitySpawnListener();
        registerEntityTrackingListener();

        plugin.getLogger().info("ProtocolLib packet masking is enabled.");
    }

    public void unregister() {
        if (protocolManager == null) {
            if (available()) protocolManager = ProtocolLibrary.getProtocolManager();
            else return;
        }

        if (mapChunkListener != null) {
            protocolManager.removePacketListener(mapChunkListener);
            mapChunkListener = null;
        }
        if (blockEntityDataListener != null) {
            protocolManager.removePacketListener(blockEntityDataListener);
            blockEntityDataListener = null;
        }
        if (entitySpawnListener != null) {
            protocolManager.removePacketListener(entitySpawnListener);
            entitySpawnListener = null;
        }
        if (entityTrackingListener != null) {
            protocolManager.removePacketListener(entityTrackingListener);
            entityTrackingListener = null;
        }
        lastChunkRemaskMillisByPlayer.clear();
    }

    private void registerChunkRemaskListener() {
        if (!config.protocolChunkRemask() || !config.blockEntitiesEnabled()) return;

        mapChunkListener = new PacketAdapter(plugin, ListenerPriority.MONITOR, PacketType.Play.Server.MAP_CHUNK) {
            @Override
            public void onPacketSending(PacketEvent event) {
                Player viewer = event.getPlayer();
                if (!blockEntityMaskService.shouldAffect(viewer)) return;

                Integer chunkX = readInteger(event.getPacket(), 0);
                Integer chunkZ = readInteger(event.getPacket(), 1);
                if (chunkX == null || chunkZ == null) return;
                if (!shouldScheduleChunkRemask(viewer, chunkX, chunkZ)) return;

                // Do not schedule one heavy Bukkit task per MAP_CHUNK packet.
                // Queue it into BlockEntityMaskService's per-player chunk remask
                // worker; that worker coalesces duplicate chunks and processes a
                // small number per tick on the server thread.
                blockEntityMaskService.queueClientChunkRemask(viewer.getUniqueId(), chunkX, chunkZ);
            }
        };
        protocolManager.addPacketListener(mapChunkListener);
    }

    private boolean shouldScheduleChunkRemask(Player viewer, int chunkX, int chunkZ) {
        long cooldownTicks = config.protocolChunkRemaskCooldownTicks();
        if (cooldownTicks <= 0L) return true;

        long now = System.currentTimeMillis();
        long cooldownMillis = cooldownTicks * 50L;
        long key = (((long) chunkX) << 32) ^ (chunkZ & 0xffffffffL);

        Map<Long, Long> byChunk = lastChunkRemaskMillisByPlayer.computeIfAbsent(
                viewer.getUniqueId(), ignored -> new ConcurrentHashMap<>()
        );

        Long previous = byChunk.get(key);
        if (previous != null && now - previous < cooldownMillis) return false;

        byChunk.put(key, now);
        if (byChunk.size() > 4096) byChunk.clear();
        return true;
    }

    private void registerBlockEntityDataListener() {
        if (!config.protocolBlockEntityData() || !config.blockEntitiesEnabled()) return;

        blockEntityDataListener = new PacketAdapter(plugin, ListenerPriority.HIGH, PacketType.Play.Server.TILE_ENTITY_DATA) {
            @Override
            public void onPacketSending(PacketEvent event) {
                Player viewer = event.getPlayer();
                if (!blockEntityMaskService.shouldAffect(viewer)) return;

                BlockPosition position = readBlockPosition(event.getPacket());
                if (position == null) return;

                Location loc = new Location(viewer.getWorld(), position.getX(), position.getY(), position.getZ());

                // Hot path: do not run a fresh LOS calculation for every tile data packet.
                // Periodic/chunk scans maintain the masked state. This keeps ProtocolLib
                // overhead low while still preventing masked blocks from receiving updates.
                if (blockEntityMaskService.isMaskedFor(viewer, loc)) {
                    event.setCancelled(true);
                    if (config.debugVerbose()) {
                        plugin.getLogger().info("Cancelled hidden block entity data for " + viewer.getName()
                                + " at " + position.getX() + "," + position.getY() + "," + position.getZ());
                    }
                }
            }
        };
        protocolManager.addPacketListener(blockEntityDataListener);
    }

    private void registerEntitySpawnListener() {
        if (!config.protocolEntitySpawn() || !config.entitiesEnabled()) return;

        entitySpawnListener = new PacketAdapter(plugin, ListenerPriority.HIGH, PacketType.Play.Server.SPAWN_ENTITY) {
            @Override
            public void onPacketSending(PacketEvent event) {
                Player viewer = event.getPlayer();
                if (!entityMaskService.shouldAffect(viewer)) return;

                Entity entity = readEntity(event.getPacket(), viewer);
                if (entity == null) return;
                if (!entityMaskService.shouldHide(viewer, entity)) return;

                event.setCancelled(true);
                entityMaskService.rememberHidden(viewer, entity);
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (!viewer.isOnline() || entity.isDead()) return;
                    entityMaskService.hide(viewer, entity);
                });

                if (config.debugVerbose()) {
                    plugin.getLogger().info("Cancelled hidden entity spawn for " + viewer.getName()
                            + ": " + entity.getType() + " #" + entity.getEntityId());
                }
            }
        };
        protocolManager.addPacketListener(entitySpawnListener);
    }

    private void registerEntityTrackingListener() {
        if (!config.protocolEntityTrackingPackets() || !config.entitiesEnabled()) return;

        List<PacketType> types = new ArrayList<>();
        types.add(PacketType.Play.Server.ENTITY_METADATA);
        types.add(PacketType.Play.Server.ENTITY_EQUIPMENT);
        types.add(PacketType.Play.Server.ENTITY_HEAD_ROTATION);
        types.add(PacketType.Play.Server.ENTITY_TELEPORT);
        types.add(PacketType.Play.Server.REL_ENTITY_MOVE);
        types.add(PacketType.Play.Server.REL_ENTITY_MOVE_LOOK);
        types.add(PacketType.Play.Server.ENTITY_LOOK);
        types.add(PacketType.Play.Server.ENTITY_VELOCITY);
        types.add(PacketType.Play.Server.ANIMATION);

        entityTrackingListener = new PacketAdapter(plugin, ListenerPriority.HIGH, types.toArray(new PacketType[0])) {
            @Override
            public void onPacketSending(PacketEvent event) {
                Player viewer = event.getPlayer();
                if (!entityMaskService.shouldAffect(viewer)) return;

                Integer entityId = readInteger(event.getPacket(), 0);
                if (entityId == null) return;

                // Extremely hot path. Default behavior is now state-based:
                // if the scanner/spawn listener has already marked this entity hidden,
                // cancel tracking packets; otherwise do not re-run LOS here.
                if (entityMaskService.isRuntimeIdHiddenFor(viewer, entityId)) {
                    event.setCancelled(true);
                    return;
                }

                // Optional old behavior for maximum strictness, disabled by default
                // because it can run LOS and world entity lookup on many packets per tick.
                if (!config.protocolRecheckEntityVisibilityOnTrackingPackets()) return;

                Entity entity = readEntity(event.getPacket(), viewer);
                if (entity == null) return;

                if (entityMaskService.shouldHide(viewer, entity)) {
                    event.setCancelled(true);
                    entityMaskService.rememberHidden(viewer, entity);
                }
            }
        };
        protocolManager.addPacketListener(entityTrackingListener);
    }

    private Integer readInteger(PacketContainer packet, int index) {
        try {
            return packet.getIntegers().read(index);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private BlockPosition readBlockPosition(PacketContainer packet) {
        try {
            return packet.getBlockPositionModifier().read(0);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private Entity readEntity(PacketContainer packet, Player viewer) {
        try {
            Entity entity = packet.getEntityModifier(viewer.getWorld()).read(0);
            if (entity != null) return entity;
        } catch (Throwable ignored) {
            // Some protocol versions expose only the runtime entity id here.
        }

        Integer entityId = readInteger(packet, 0);
        if (entityId == null) return null;
        return entityMaskService.findEntityByRuntimeId(viewer.getWorld(), entityId);
    }
}
