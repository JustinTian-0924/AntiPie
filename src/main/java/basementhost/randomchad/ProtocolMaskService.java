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

public final class ProtocolMaskService {
    private final Plugin plugin;
    private final AntiPieConfig config;
    private final BlockEntityMaskService blockEntityMaskService;
    private final EntityMaskService entityMaskService;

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

                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (!viewer.isOnline()) return;
                    blockEntityMaskService.scanChunk(viewer, chunkX, chunkZ);
                });
            }
        };
        protocolManager.addPacketListener(mapChunkListener);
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
                if (blockEntityMaskService.isMaskedFor(viewer, loc) || blockEntityMaskService.shouldMask(viewer, loc.toCenterLocation())) {
                    event.setCancelled(true);
                    Bukkit.getScheduler().runTask(plugin, () -> {
                        if (!viewer.isOnline()) return;
                        blockEntityMaskService.mask(viewer, loc.getBlock());
                    });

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

                Entity entity = entityMaskService.findEntityByRuntimeId(viewer.getWorld(), entityId);
                if (entity == null) return;

                if (entityMaskService.isHiddenFor(viewer, entity) || entityMaskService.shouldHide(viewer, entity)) {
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
