package basementhost.randomchad;

import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.EntityType;
import org.bukkit.plugin.Plugin;

import java.util.*;

public final class AntiPieConfig {
    private final Plugin plugin;
    private boolean enabled;
    private boolean blockEntitiesEnabled;
    private boolean entitiesEnabled;
    private boolean remaskWhenLeaving;
    private boolean useLineOfSight;
    private String lineOfSightMode;
    private double fieldOfViewDegrees;
    private double looseLosStep;
    private boolean looseLosIgnoreMaskMaterialsAsBlockers;
    private long blockVisibilityCacheTtlMillis;
    private int looseLosSamplesPerAxis;
    private boolean protocolEnabled;
    private boolean protocolChunkRemask;
    private boolean protocolBlockEntityData;
    private boolean protocolEntitySpawn;
    private boolean protocolEntityTrackingPackets;
    private boolean debugVerbose;
    private long scanIntervalTicks;
    private long blockScanIntervalTicks;
    private long entityScanIntervalTicks;
    private int maxPlayersScannedPerTick;
    private double movementRescanDistance;
    private double rotationRescanDegrees;
    private long forceRescanIntervalTicks;
    private long protocolChunkRemaskCooldownTicks;
    private boolean protocolRecheckEntityVisibilityOnTrackingPackets;
    private double closeRevealRadius;
    private double maxDistance;
    private String bypassPermission;
    private Set<String> includedWorlds;
    private Set<String> excludedWorlds;
    private Set<Material> maskMaterials;
    private Map<Material, Material> placeholders;
    private Set<EntityType> suppressTypes;

    private boolean obfuscationEnabled;
    private long obfuscationScanIntervalTicks;
    private int obfuscationTargetDecoysPerPlayer;
    private int obfuscationMaxDecoysPerPlayer;
    private int obfuscationNewDecoysPerScan;
    private int obfuscationCandidateAttemptsPerScan;
    private double obfuscationMinDistance;
    private double obfuscationMaxDistance;
    private int obfuscationMinYOffset;
    private int obfuscationMaxYOffset;
    private boolean obfuscationRequireSolidRealBlock;
    private boolean obfuscationRequireNotVisible;
    private boolean obfuscationAvoidRealMaskMaterials;
    private boolean obfuscationRemoveWhenVisible;
    private List<Material> obfuscationFakeMaterials;

    public AntiPieConfig(Plugin plugin) {
        this.plugin = plugin;
        reload();
    }

    public void reload() {
        var c = plugin.getConfig();
        enabled = c.getBoolean("enabled", true);
        blockEntitiesEnabled = c.getBoolean("block-entities.enabled", true);
        entitiesEnabled = c.getBoolean("entities.enabled", true);
        remaskWhenLeaving = c.getBoolean("block-entities.remask-when-leaving", true);
        useLineOfSight = c.getBoolean("visibility.use-line-of-sight", true);
        lineOfSightMode = c.getString("visibility.line-of-sight-mode", "LOOSE").toUpperCase(Locale.ROOT);
        fieldOfViewDegrees = c.getDouble("visibility.field-of-view-degrees", 115.0D);
        looseLosStep = c.getDouble("visibility.loose-los-step", 0.25D);
        looseLosIgnoreMaskMaterialsAsBlockers = c.getBoolean("visibility.loose-los-ignore-mask-materials-as-blockers", true);
        blockVisibilityCacheTtlMillis = Math.max(0L, c.getLong("visibility.block-visibility-cache-ttl-ms", 350L));
        looseLosSamplesPerAxis = Math.max(1, Math.min(5, c.getInt("visibility.loose-los-samples-per-axis", 3)));
        protocolEnabled = c.getBoolean("protocol.enabled", true);
        protocolChunkRemask = c.getBoolean("protocol.chunk-remask", true);
        protocolBlockEntityData = c.getBoolean("protocol.cancel-hidden-block-entity-data", true);
        protocolEntitySpawn = c.getBoolean("protocol.cancel-hidden-entity-spawn", true);
        protocolEntityTrackingPackets = c.getBoolean("protocol.cancel-hidden-entity-tracking-packets", true);
        debugVerbose = c.getBoolean("debug.verbose", false);
        scanIntervalTicks = Math.max(1L, c.getLong("visibility.scan-interval-ticks", 10L));
        blockScanIntervalTicks = Math.max(1L, c.getLong("visibility.block-scan-interval-ticks", scanIntervalTicks));
        entityScanIntervalTicks = Math.max(1L, c.getLong("visibility.entity-scan-interval-ticks", Math.max(10L, scanIntervalTicks)));
        maxPlayersScannedPerTick = Math.max(1, c.getInt("visibility.max-players-scanned-per-tick", 2));
        movementRescanDistance = Math.max(0.0D, c.getDouble("visibility.movement-rescan-distance", 0.75D));
        rotationRescanDegrees = Math.max(0.0D, c.getDouble("visibility.rotation-rescan-degrees", 10.0D));
        forceRescanIntervalTicks = Math.max(1L, c.getLong("visibility.force-rescan-interval-ticks", 40L));
        protocolChunkRemaskCooldownTicks = Math.max(0L, c.getLong("protocol.chunk-remask-cooldown-ticks", 8L));
        protocolRecheckEntityVisibilityOnTrackingPackets = c.getBoolean("protocol.recheck-entity-visibility-on-tracking-packets", false);
        closeRevealRadius = c.getDouble("visibility.close-reveal-radius", 4.0D);
        maxDistance = c.getDouble("visibility.max-distance", 96.0D);
        bypassPermission = c.getString("permissions.bypass", "antipie.bypass");
        includedWorlds = new HashSet<>(c.getStringList("worlds.include"));
        excludedWorlds = new HashSet<>(c.getStringList("worlds.exclude"));

        maskMaterials = new HashSet<>();
        for (String name : c.getStringList("block-entities.mask-materials")) {
            Material m = Material.matchMaterial(name);
            if (m != null) maskMaterials.add(m);
            else plugin.getLogger().warning("Unknown material in block-entities.mask-materials: " + name);
        }

        placeholders = new EnumMap<>(Material.class);
        ConfigurationSection sec = c.getConfigurationSection("block-entities.placeholders");
        if (sec != null) {
            for (String key : sec.getKeys(false)) {
                Material from = Material.matchMaterial(key);
                Material to = Material.matchMaterial(sec.getString(key, "STONE"));
                if (from != null && to != null) placeholders.put(from, to);
            }
        }

        suppressTypes = new HashSet<>();
        for (String name : c.getStringList("entities.suppress-types")) {
            try {
                suppressTypes.add(EntityType.valueOf(name.toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException ex) {
                plugin.getLogger().warning("Unknown entity type in entities.suppress-types: " + name);
            }
        }

        obfuscationEnabled = c.getBoolean("obfuscation.enabled", false);
        obfuscationScanIntervalTicks = Math.max(1L, c.getLong("obfuscation.scan-interval-ticks", 30L));
        obfuscationTargetDecoysPerPlayer = Math.max(0, c.getInt("obfuscation.target-decoys-per-player", 48));
        obfuscationMaxDecoysPerPlayer = Math.max(0, c.getInt("obfuscation.max-decoys-per-player", 80));
        if (obfuscationMaxDecoysPerPlayer < obfuscationTargetDecoysPerPlayer) {
            obfuscationMaxDecoysPerPlayer = obfuscationTargetDecoysPerPlayer;
        }
        obfuscationNewDecoysPerScan = Math.max(0, c.getInt("obfuscation.new-decoys-per-scan", 6));
        obfuscationCandidateAttemptsPerScan = Math.max(0, c.getInt("obfuscation.candidate-attempts-per-scan", 48));
        obfuscationMinDistance = Math.min(maxDistance, Math.max(0.0D, c.getDouble("obfuscation.min-distance", 16.0D)));
        obfuscationMaxDistance = Math.min(maxDistance, Math.max(obfuscationMinDistance, c.getDouble("obfuscation.max-distance", Math.min(96.0D, maxDistance))));
        obfuscationMinYOffset = c.getInt("obfuscation.min-y-offset", -24);
        obfuscationMaxYOffset = c.getInt("obfuscation.max-y-offset", 24);
        if (obfuscationMaxYOffset < obfuscationMinYOffset) {
            int tmp = obfuscationMinYOffset;
            obfuscationMinYOffset = obfuscationMaxYOffset;
            obfuscationMaxYOffset = tmp;
        }
        obfuscationRequireSolidRealBlock = c.getBoolean("obfuscation.require-solid-real-block", true);
        obfuscationRequireNotVisible = c.getBoolean("obfuscation.require-not-visible", true);
        obfuscationAvoidRealMaskMaterials = c.getBoolean("obfuscation.avoid-real-mask-materials", true);
        obfuscationRemoveWhenVisible = c.getBoolean("obfuscation.remove-when-visible", true);

        obfuscationFakeMaterials = new ArrayList<>();
        for (String name : c.getStringList("obfuscation.fake-materials")) {
            Material material = Material.matchMaterial(name);
            if (material == null) {
                plugin.getLogger().warning("Unknown material in obfuscation.fake-materials: " + name);
                continue;
            }
            if (!material.isBlock()) {
                plugin.getLogger().warning("Non-block material in obfuscation.fake-materials: " + name);
                continue;
            }
            obfuscationFakeMaterials.add(material);
        }
    }

    public boolean worldAllowed(World world) {
        String name = world.getName();
        if (!includedWorlds.isEmpty() && !includedWorlds.contains(name)) return false;
        return !excludedWorlds.contains(name);
    }

    public boolean enabled() { return enabled; }
    public boolean blockEntitiesEnabled() { return blockEntitiesEnabled; }
    public boolean entitiesEnabled() { return entitiesEnabled; }
    public boolean remaskWhenLeaving() { return remaskWhenLeaving; }
    public boolean useLineOfSight() { return useLineOfSight; }
    public String lineOfSightMode() { return lineOfSightMode; }
    public double fieldOfViewDegrees() { return fieldOfViewDegrees; }
    public double looseLosStep() { return looseLosStep; }
    public boolean looseLosIgnoreMaskMaterialsAsBlockers() { return looseLosIgnoreMaskMaterialsAsBlockers; }
    public long blockVisibilityCacheTtlMillis() { return blockVisibilityCacheTtlMillis; }
    public int looseLosSamplesPerAxis() { return looseLosSamplesPerAxis; }
    public boolean protocolEnabled() { return protocolEnabled; }
    public boolean protocolChunkRemask() { return protocolChunkRemask; }
    public boolean protocolBlockEntityData() { return protocolBlockEntityData; }
    public boolean protocolEntitySpawn() { return protocolEntitySpawn; }
    public boolean protocolEntityTrackingPackets() { return protocolEntityTrackingPackets; }
    public boolean debugVerbose() { return debugVerbose; }
    public long scanIntervalTicks() { return scanIntervalTicks; }
    public long blockScanIntervalTicks() { return blockScanIntervalTicks; }
    public long entityScanIntervalTicks() { return entityScanIntervalTicks; }
    public int maxPlayersScannedPerTick() { return maxPlayersScannedPerTick; }
    public double movementRescanDistance() { return movementRescanDistance; }
    public double rotationRescanDegrees() { return rotationRescanDegrees; }
    public long forceRescanIntervalTicks() { return forceRescanIntervalTicks; }
    public long protocolChunkRemaskCooldownTicks() { return protocolChunkRemaskCooldownTicks; }
    public boolean protocolRecheckEntityVisibilityOnTrackingPackets() { return protocolRecheckEntityVisibilityOnTrackingPackets; }
    public double closeRevealRadius() { return closeRevealRadius; }
    public double maxDistance() { return maxDistance; }
    public String bypassPermission() { return bypassPermission; }
    public Set<Material> maskMaterials() { return maskMaterials; }
    public Material placeholderFor(Material original) { return placeholders.getOrDefault(original, Material.STONE); }
    public Set<EntityType> suppressTypes() { return suppressTypes; }

    public boolean obfuscationEnabled() { return obfuscationEnabled; }
    public long obfuscationScanIntervalTicks() { return obfuscationScanIntervalTicks; }
    public int obfuscationTargetDecoysPerPlayer() { return obfuscationTargetDecoysPerPlayer; }
    public int obfuscationMaxDecoysPerPlayer() { return obfuscationMaxDecoysPerPlayer; }
    public int obfuscationNewDecoysPerScan() { return obfuscationNewDecoysPerScan; }
    public int obfuscationCandidateAttemptsPerScan() { return obfuscationCandidateAttemptsPerScan; }
    public double obfuscationMinDistance() { return obfuscationMinDistance; }
    public double obfuscationMaxDistance() { return obfuscationMaxDistance; }
    public int obfuscationMinYOffset() { return obfuscationMinYOffset; }
    public int obfuscationMaxYOffset() { return obfuscationMaxYOffset; }
    public boolean obfuscationRequireSolidRealBlock() { return obfuscationRequireSolidRealBlock; }
    public boolean obfuscationRequireNotVisible() { return obfuscationRequireNotVisible; }
    public boolean obfuscationAvoidRealMaskMaterials() { return obfuscationAvoidRealMaskMaterials; }
    public boolean obfuscationRemoveWhenVisible() { return obfuscationRemoveWhenVisible; }
    public List<Material> obfuscationFakeMaterials() { return obfuscationFakeMaterials; }
}
