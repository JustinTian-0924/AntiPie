package basementhost.randomchad;

import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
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
    private int protocolInitialRemaskRadiusChunks;
    private int protocolInitialRemaskChunksPerTick;
    private int protocolChunkRemaskChunksPerTick;
    private String protocolClientRemaskVisibilityMode;
    private long protocolFullClientRemaskCooldownTicks;
    private boolean protocolRecheckEntityVisibilityOnTrackingPackets;
    private double closeRevealRadius;
    private double maxDistance;
    private String bypassPermission;
    private Set<String> includedWorlds;
    private Set<String> excludedWorlds;
    private Set<Material> maskMaterials;
    private Set<Material> nonTileMaskMaterials;
    private boolean scanNonTileBlocks;
    private double nonTileScanRadius;
    private int nonTileVerticalRadius;
    private int nonTileMaxBlocksPerScan;
    private int nonTileChunksPerScan;
    private long nonTileScanIntervalTicks;
    private boolean nonTileAsyncIndexing;
    private boolean nonTileScanOnChunkSend;
    private boolean nonTileForceMaskWhenFound;
    private double nonTileRevealHorizontalRadius;
    private double nonTileRevealVerticalRadius;

    private PlaceholderProfile defaultPlaceholderProfile;
    private Map<String, PlaceholderProfile> worldPlaceholderProfiles;
    private boolean nonTileDecoyEnabled;
    private long nonTileDecoyScanIntervalTicks;
    private int nonTileDecoyTargetBlocksPerPlayer;
    private int nonTileDecoyMaxBlocksPerPlayer;
    private int nonTileDecoyNewGroupsPerScan;
    private int nonTileDecoyMaxBlocksAppliedPerScan;
    private int nonTileDecoyGroupMinBlocks;
    private int nonTileDecoyGroupMaxBlocks;
    private double nonTileDecoyMinDistance;
    private double nonTileDecoyMaxDistance;
    private int nonTileDecoyMinYOffset;
    private int nonTileDecoyMaxYOffset;
    private boolean nonTileDecoyRequireSolidRealBlock;
    private boolean nonTileDecoyRequireNotVisible;
    private boolean nonTileDecoyAvoidRealMaskMaterials;
    private boolean nonTileDecoyAvoidExistingMaskedOrDecoy;
    private boolean nonTileDecoyRemoveWhenVisible;
    private List<Material> nonTileDecoyFakeMaterials;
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
    private int obfuscationMaxExistingLosChecksPerScan;
    private int obfuscationMaxNewLosChecksPerScan;
    private boolean obfuscationCheapFovBeforeLos;
    private List<Material> obfuscationFakeMaterials;


    private boolean flashObfuscationEnabled;
    private long flashObfuscationScanIntervalTicks;
    private String flashObfuscationPlacementMode;
    private double flashObfuscationEdgeBand;
    private int flashObfuscationFlashesPerScan;
    private int flashObfuscationCandidateAttemptsPerScan;
    private int flashObfuscationMinLifetimeTicks;
    private int flashObfuscationMaxLifetimeTicks;
    private double flashObfuscationMinDistance;
    private double flashObfuscationMaxDistance;
    private int flashObfuscationMinYOffset;
    private int flashObfuscationMaxYOffset;
    private boolean flashObfuscationRequireSolidRealBlock;
    private boolean flashObfuscationRequireNotVisible;
    private boolean flashObfuscationAvoidRealMaskMaterials;
    private boolean flashObfuscationAvoidExistingMaskedOrDecoy;
    private List<Material> flashObfuscationFakeMaterials;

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
        forceRescanIntervalTicks = Math.max(1L, c.getLong("visibility.force-rescan-interval-ticks", 120L));
        protocolChunkRemaskCooldownTicks = Math.max(0L, c.getLong("protocol.chunk-remask-cooldown-ticks", 12L));
        protocolInitialRemaskRadiusChunks = c.getInt("protocol.initial-remask-radius-chunks", 8);
        if (protocolInitialRemaskRadiusChunks >= 0) protocolInitialRemaskRadiusChunks = Math.min(24, protocolInitialRemaskRadiusChunks);
        protocolInitialRemaskChunksPerTick = Math.max(1, c.getInt("protocol.initial-remask-chunks-per-tick", 6));
        protocolChunkRemaskChunksPerTick = Math.max(1, c.getInt("protocol.chunk-remask-chunks-per-tick", 4));
        protocolClientRemaskVisibilityMode = c.getString("protocol.client-remask-visibility-mode", "CLOSE_ONLY").toUpperCase(Locale.ROOT);
        protocolFullClientRemaskCooldownTicks = Math.max(0L, c.getLong("protocol.full-client-remask-cooldown-ticks", 60L));
        protocolRecheckEntityVisibilityOnTrackingPackets = c.getBoolean("protocol.recheck-entity-visibility-on-tracking-packets", false);
        closeRevealRadius = c.getDouble("visibility.close-reveal-radius", 4.0D);
        maxDistance = c.getDouble("visibility.max-distance", 96.0D);
        bypassPermission = c.getString("permissions.bypass", "antipie.bypass");
        includedWorlds = new HashSet<>(c.getStringList("worlds.include"));
        excludedWorlds = new HashSet<>(c.getStringList("worlds.exclude"));

        maskMaterials = parseMaterialSet("block-entities.mask-materials", false);

        scanNonTileBlocks = c.getBoolean("block-entities.scan-non-tile-blocks", true);
        nonTileMaskMaterials = parseMaterialSet("block-entities.non-tile-mask-materials", false);
        nonTileScanRadius = Math.min(maxDistance, Math.max(0.0D, c.getDouble("block-entities.non-tile-scan-radius", 48.0D)));
        nonTileVerticalRadius = Math.max(1, c.getInt("block-entities.non-tile-vertical-radius", 32));
        nonTileMaxBlocksPerScan = Math.max(0, c.getInt("block-entities.non-tile-max-blocks-per-scan", 65536));
        nonTileChunksPerScan = Math.max(1, c.getInt("block-entities.non-tile-chunks-per-scan", 1));
        nonTileScanIntervalTicks = Math.max(1L, c.getLong("block-entities.non-tile-scan-interval-ticks", 20L));
        nonTileAsyncIndexing = c.getBoolean("block-entities.non-tile-async-indexing", true);
        nonTileScanOnChunkSend = c.getBoolean("block-entities.non-tile-scan-on-chunk-send", false);
        nonTileForceMaskWhenFound = c.getBoolean("block-entities.non-tile-force-mask-when-found", true);
        nonTileRevealHorizontalRadius = Math.max(0.0D, c.getDouble("block-entities.non-tile-reveal-horizontal-radius", 12.0D));
        nonTileRevealVerticalRadius = Math.max(0.0D, c.getDouble("block-entities.non-tile-reveal-vertical-radius", 8.0D));


        parsePlaceholderProfiles(c.getConfigurationSection("block-entities.placeholders"));

        nonTileDecoyEnabled = c.getBoolean("non-tile-obfuscation.enabled", true);
        nonTileDecoyScanIntervalTicks = Math.max(1L, c.getLong("non-tile-obfuscation.scan-interval-ticks", 40L));
        nonTileDecoyTargetBlocksPerPlayer = Math.max(0, c.getInt("non-tile-obfuscation.target-blocks-per-player", 192));
        nonTileDecoyMaxBlocksPerPlayer = Math.max(0, c.getInt("non-tile-obfuscation.max-blocks-per-player", 256));
        if (nonTileDecoyMaxBlocksPerPlayer < nonTileDecoyTargetBlocksPerPlayer) {
            nonTileDecoyMaxBlocksPerPlayer = nonTileDecoyTargetBlocksPerPlayer;
        }
        nonTileDecoyNewGroupsPerScan = Math.max(0, c.getInt("non-tile-obfuscation.new-groups-per-scan", 2));
        nonTileDecoyMaxBlocksAppliedPerScan = Math.max(0, c.getInt("non-tile-obfuscation.max-blocks-applied-per-scan", 48));
        nonTileDecoyGroupMinBlocks = Math.max(2, c.getInt("non-tile-obfuscation.group-min-blocks", 8));
        nonTileDecoyGroupMaxBlocks = Math.max(nonTileDecoyGroupMinBlocks, c.getInt("non-tile-obfuscation.group-max-blocks", 24));
        nonTileDecoyMinDistance = Math.min(maxDistance, Math.max(0.0D, c.getDouble("non-tile-obfuscation.min-distance", 24.0D)));
        nonTileDecoyMaxDistance = Math.min(maxDistance, Math.max(nonTileDecoyMinDistance + 1.0D, c.getDouble("non-tile-obfuscation.max-distance", Math.min(192.0D, maxDistance))));
        nonTileDecoyMinYOffset = c.getInt("non-tile-obfuscation.min-y-offset", -48);
        nonTileDecoyMaxYOffset = c.getInt("non-tile-obfuscation.max-y-offset", 64);
        if (nonTileDecoyMaxYOffset < nonTileDecoyMinYOffset) {
            int tmp = nonTileDecoyMinYOffset;
            nonTileDecoyMinYOffset = nonTileDecoyMaxYOffset;
            nonTileDecoyMaxYOffset = tmp;
        }
        nonTileDecoyRequireSolidRealBlock = c.getBoolean("non-tile-obfuscation.require-solid-real-block", true);
        nonTileDecoyRequireNotVisible = c.getBoolean("non-tile-obfuscation.require-not-visible", true);
        nonTileDecoyAvoidRealMaskMaterials = c.getBoolean("non-tile-obfuscation.avoid-real-mask-materials", true);
        nonTileDecoyAvoidExistingMaskedOrDecoy = c.getBoolean("non-tile-obfuscation.avoid-existing-masked-or-decoy", true);
        nonTileDecoyRemoveWhenVisible = c.getBoolean("non-tile-obfuscation.remove-when-visible", true);
        nonTileDecoyFakeMaterials = new ArrayList<>();
        for (String name : c.getStringList("non-tile-obfuscation.fake-materials")) {
            Material material = parseMaterial(name, "non-tile-obfuscation.fake-materials", false);
            if (material != null) nonTileDecoyFakeMaterials.add(material);
        }
        if (nonTileDecoyFakeMaterials.isEmpty()) {
            // Fall back to the configured real non-tile targets if the fake list
            // is omitted. This keeps older configs working.
            nonTileDecoyFakeMaterials.addAll(nonTileMaskMaterials);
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
        obfuscationScanIntervalTicks = Math.max(1L, c.getLong("obfuscation.scan-interval-ticks", 100L));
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
        obfuscationMaxExistingLosChecksPerScan = Math.max(0, c.getInt("obfuscation.max-existing-los-checks-per-scan", 12));
        obfuscationMaxNewLosChecksPerScan = Math.max(0, c.getInt("obfuscation.max-new-los-checks-per-scan", 8));
        obfuscationCheapFovBeforeLos = c.getBoolean("obfuscation.cheap-fov-before-los", true);

        obfuscationFakeMaterials = new ArrayList<>();
        for (String name : c.getStringList("obfuscation.fake-materials")) {
            Material material = parseMaterial(name, "obfuscation.fake-materials", false);
            if (material != null) obfuscationFakeMaterials.add(material);
        }


        flashObfuscationEnabled = c.getBoolean("flash-obfuscation.enabled", false);
        flashObfuscationScanIntervalTicks = Math.max(1L, c.getLong("flash-obfuscation.scan-interval-ticks", 10L));
        flashObfuscationPlacementMode = c.getString("flash-obfuscation.placement-mode", "EDGE_BAND").toUpperCase(Locale.ROOT);
        flashObfuscationEdgeBand = Math.max(1.0D, c.getDouble("flash-obfuscation.edge-band", 18.0D));
        flashObfuscationFlashesPerScan = Math.max(0, c.getInt("flash-obfuscation.flashes-per-scan", 2));
        flashObfuscationCandidateAttemptsPerScan = Math.max(0, c.getInt("flash-obfuscation.candidate-attempts-per-scan", 32));
        flashObfuscationMinLifetimeTicks = Math.max(1, c.getInt("flash-obfuscation.min-lifetime-ticks", 1));
        flashObfuscationMaxLifetimeTicks = Math.max(flashObfuscationMinLifetimeTicks, c.getInt("flash-obfuscation.max-lifetime-ticks", 5));
        flashObfuscationMinDistance = Math.min(maxDistance, Math.max(0.0D, c.getDouble("flash-obfuscation.min-distance", 16.0D)));
        flashObfuscationMaxDistance = Math.min(maxDistance, Math.max(flashObfuscationMinDistance, c.getDouble("flash-obfuscation.max-distance", Math.min(96.0D, maxDistance))));
        flashObfuscationMinYOffset = c.getInt("flash-obfuscation.min-y-offset", -24);
        flashObfuscationMaxYOffset = c.getInt("flash-obfuscation.max-y-offset", 24);
        if (flashObfuscationMaxYOffset < flashObfuscationMinYOffset) {
            int tmp = flashObfuscationMinYOffset;
            flashObfuscationMinYOffset = flashObfuscationMaxYOffset;
            flashObfuscationMaxYOffset = tmp;
        }
        flashObfuscationRequireSolidRealBlock = c.getBoolean("flash-obfuscation.require-solid-real-block", true);
        flashObfuscationRequireNotVisible = c.getBoolean("flash-obfuscation.require-not-visible", true);
        flashObfuscationAvoidRealMaskMaterials = c.getBoolean("flash-obfuscation.avoid-real-mask-materials", true);
        flashObfuscationAvoidExistingMaskedOrDecoy = c.getBoolean("flash-obfuscation.avoid-existing-masked-or-decoy", true);

        flashObfuscationFakeMaterials = new ArrayList<>();
        for (String name : c.getStringList("flash-obfuscation.fake-materials")) {
            Material material = parseMaterial(name, "flash-obfuscation.fake-materials", false);
            if (material != null) flashObfuscationFakeMaterials.add(material);
        }
        if (flashObfuscationFakeMaterials.isEmpty()) {
            flashObfuscationFakeMaterials.addAll(obfuscationFakeMaterials);
        }
    }

    private int parseWorkerThreads(String raw) {
        if (raw == null || raw.isBlank() || raw.equalsIgnoreCase("auto")) {
            int processors = Runtime.getRuntime().availableProcessors();
            return Math.max(1, Math.min(4, processors - 2));
        }
        try {
            return Math.max(1, Math.min(8, Integer.parseInt(raw.trim())));
        } catch (NumberFormatException ex) {
            plugin.getLogger().warning("Invalid async.worker-threads value: " + raw + ", using auto.");
            int processors = Runtime.getRuntime().availableProcessors();
            return Math.max(1, Math.min(4, processors - 2));
        }
    }

    private Set<Material> parseMaterialSet(String path, boolean allowAir) {
        Set<Material> materials = new HashSet<>();
        for (String name : plugin.getConfig().getStringList(path)) {
            Material material = parseMaterial(name, path, allowAir);
            if (material != null) materials.add(material);
        }
        return materials;
    }

    private Material parseMaterial(String name, String path, boolean allowAir) {
        if (name == null || name.isBlank()) return null;
        Material material = Material.matchMaterial(name);
        if (material == null) {
            plugin.getLogger().warning("Unknown material in " + path + ": " + name);
            return null;
        }
        if (!allowAir && material.isAir()) {
            plugin.getLogger().warning("Air material cannot be used in " + path + ": " + name);
            return null;
        }
        if (!allowAir && !material.isBlock()) {
            plugin.getLogger().warning("Non-block material in " + path + ": " + name);
            return null;
        }
        if (allowAir && !material.isAir() && !material.isBlock()) {
            plugin.getLogger().warning("Non-block material in " + path + ": " + name);
            return null;
        }
        return material;
    }

    private void parsePlaceholderProfiles(ConfigurationSection sec) {
        defaultPlaceholderProfile = new PlaceholderProfile(Material.STONE, Collections.emptyList(), Collections.emptyMap());
        worldPlaceholderProfiles = new HashMap<>();
        if (sec == null) return;

        boolean nestedFormat = sec.isConfigurationSection("default") || sec.isConfigurationSection("worlds");
        if (!nestedFormat) {
            // Backward compatibility for the old flat format:
            // placeholders:
            //   CHEST: STONE
            Map<Material, Material> overrides = parseOverrideMap(sec, "block-entities.placeholders");
            defaultPlaceholderProfile = new PlaceholderProfile(Material.STONE, Collections.emptyList(), overrides);
            return;
        }

        defaultPlaceholderProfile = parsePlaceholderProfile(
                sec.getConfigurationSection("default"),
                "block-entities.placeholders.default",
                Material.STONE
        );

        ConfigurationSection worlds = sec.getConfigurationSection("worlds");
        if (worlds != null) {
            for (String worldName : worlds.getKeys(false)) {
                ConfigurationSection worldSec = worlds.getConfigurationSection(worldName);
                if (worldSec == null) continue;
                worldPlaceholderProfiles.put(worldName, parsePlaceholderProfile(
                        worldSec,
                        "block-entities.placeholders.worlds." + worldName,
                        defaultPlaceholderProfile.fallback()
                ));
            }
        }
    }

    private PlaceholderProfile parsePlaceholderProfile(ConfigurationSection sec, String path, Material fallbackDefault) {
        if (sec == null) return new PlaceholderProfile(fallbackDefault, Collections.emptyList(), Collections.emptyMap());

        Material fallback = fallbackDefault;
        String fallbackName = sec.getString("fallback");
        if (fallbackName != null) {
            Material parsed = parseMaterial(fallbackName, path + ".fallback", true);
            if (parsed != null) fallback = parsed;
        }

        List<Material> pool = new ArrayList<>();
        for (String name : sec.getStringList("pool")) {
            Material material = parseMaterial(name, path + ".pool", true);
            if (material != null) pool.add(material);
        }

        Map<Material, Material> overrides = parseOverrideMap(sec.getConfigurationSection("overrides"), path + ".overrides");
        return new PlaceholderProfile(fallback, pool, overrides);
    }

    private Map<Material, Material> parseOverrideMap(ConfigurationSection sec, String path) {
        Map<Material, Material> result = new EnumMap<>(Material.class);
        if (sec == null) return result;

        for (String key : sec.getKeys(false)) {
            if (sec.isConfigurationSection(key)) continue;
            Material from = parseMaterial(key, path, false);
            Material to = parseMaterial(sec.getString(key, "STONE"), path + "." + key, true);
            if (from != null && to != null) result.put(from, to);
        }
        return result;
    }

    public boolean worldAllowed(World world) {
        String name = world.getName();
        if (!includedWorlds.isEmpty() && !includedWorlds.contains(name)) return false;
        return !excludedWorlds.contains(name);
    }

    public boolean isMaskTarget(Material material) {
        return maskMaterials.contains(material) || nonTileMaskMaterials.contains(material);
    }

    public Material placeholderFor(Block block, Material original) {
        PlaceholderProfile profile = defaultPlaceholderProfile;
        if (block != null && block.getWorld() != null) {
            profile = worldPlaceholderProfiles.getOrDefault(block.getWorld().getName(), defaultPlaceholderProfile);
        }

        Material override = profile.overrides().get(original);
        if (override != null) return override;

        if (!profile.pool().isEmpty()) {
            int index = Math.floorMod(hashPlaceholder(block, original), profile.pool().size());
            return profile.pool().get(index);
        }

        return profile.fallback();
    }

    public Material placeholderFor(Material original) {
        return placeholderFor(null, original);
    }

    private int hashPlaceholder(Block block, Material original) {
        int result = original == null ? 0 : original.ordinal();
        if (block != null) {
            result = 31 * result + block.getX();
            result = 31 * result + block.getY();
            result = 31 * result + block.getZ();
            result = 31 * result + block.getWorld().getUID().hashCode();
        }
        return result;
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
    public int protocolInitialRemaskRadiusChunks() { return protocolInitialRemaskRadiusChunks; }
    public int protocolInitialRemaskChunksPerTick() { return protocolInitialRemaskChunksPerTick; }

    public int protocolChunkRemaskChunksPerTick() { return protocolChunkRemaskChunksPerTick; }
    public String protocolClientRemaskVisibilityMode() { return protocolClientRemaskVisibilityMode; }
    public long protocolFullClientRemaskCooldownTicks() { return protocolFullClientRemaskCooldownTicks; }
    public int pruneMaxBlocksPerScan() { return pruneMaxBlocksPerScan; }
    public boolean asyncConservativeInitialMask() { return asyncConservativeInitialMask; }
    public boolean protocolRecheckEntityVisibilityOnTrackingPackets() { return protocolRecheckEntityVisibilityOnTrackingPackets; }
    public double closeRevealRadius() { return closeRevealRadius; }
    public double maxDistance() { return maxDistance; }
    public String bypassPermission() { return bypassPermission; }
    public Set<Material> maskMaterials() { return maskMaterials; }
    public Set<Material> nonTileMaskMaterials() { return nonTileMaskMaterials; }
    public boolean scanNonTileBlocks() { return scanNonTileBlocks; }
    public double nonTileScanRadius() { return nonTileScanRadius; }
    public int nonTileVerticalRadius() { return nonTileVerticalRadius; }
    public int nonTileMaxBlocksPerScan() { return nonTileMaxBlocksPerScan; }
    public int nonTileChunksPerScan() { return nonTileChunksPerScan; }
    public long nonTileScanIntervalTicks() { return nonTileScanIntervalTicks; }
    public boolean nonTileAsyncIndexing() { return nonTileAsyncIndexing; }
    public boolean nonTileScanOnChunkSend() { return nonTileScanOnChunkSend; }
    public boolean nonTileForceMaskWhenFound() { return nonTileForceMaskWhenFound; }
    public double nonTileRevealHorizontalRadius() { return nonTileRevealHorizontalRadius; }
    public double nonTileRevealVerticalRadius() { return nonTileRevealVerticalRadius; }
    public boolean nonTileDecoyEnabled() { return nonTileDecoyEnabled; }
    public long nonTileDecoyScanIntervalTicks() { return nonTileDecoyScanIntervalTicks; }
    public int nonTileDecoyTargetBlocksPerPlayer() { return nonTileDecoyTargetBlocksPerPlayer; }
    public int nonTileDecoyMaxBlocksPerPlayer() { return nonTileDecoyMaxBlocksPerPlayer; }
    public int nonTileDecoyNewGroupsPerScan() { return nonTileDecoyNewGroupsPerScan; }
    public int nonTileDecoyMaxBlocksAppliedPerScan() { return nonTileDecoyMaxBlocksAppliedPerScan; }
    public int nonTileDecoyGroupMinBlocks() { return nonTileDecoyGroupMinBlocks; }
    public int nonTileDecoyGroupMaxBlocks() { return nonTileDecoyGroupMaxBlocks; }
    public double nonTileDecoyMinDistance() { return nonTileDecoyMinDistance; }
    public double nonTileDecoyMaxDistance() { return nonTileDecoyMaxDistance; }
    public int nonTileDecoyMinYOffset() { return nonTileDecoyMinYOffset; }
    public int nonTileDecoyMaxYOffset() { return nonTileDecoyMaxYOffset; }
    public boolean nonTileDecoyRequireSolidRealBlock() { return nonTileDecoyRequireSolidRealBlock; }
    public boolean nonTileDecoyRequireNotVisible() { return nonTileDecoyRequireNotVisible; }
    public boolean nonTileDecoyAvoidRealMaskMaterials() { return nonTileDecoyAvoidRealMaskMaterials; }
    public boolean nonTileDecoyAvoidExistingMaskedOrDecoy() { return nonTileDecoyAvoidExistingMaskedOrDecoy; }
    public boolean nonTileDecoyRemoveWhenVisible() { return nonTileDecoyRemoveWhenVisible; }
    public List<Material> nonTileDecoyFakeMaterials() { return nonTileDecoyFakeMaterials; }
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
    public int obfuscationMaxExistingLosChecksPerScan() { return obfuscationMaxExistingLosChecksPerScan; }
    public int obfuscationMaxNewLosChecksPerScan() { return obfuscationMaxNewLosChecksPerScan; }
    public boolean obfuscationCheapFovBeforeLos() { return obfuscationCheapFovBeforeLos; }
    public List<Material> obfuscationFakeMaterials() { return obfuscationFakeMaterials; }


    public boolean flashObfuscationEnabled() { return flashObfuscationEnabled; }
    public long flashObfuscationScanIntervalTicks() { return flashObfuscationScanIntervalTicks; }
    public String flashObfuscationPlacementMode() { return flashObfuscationPlacementMode; }
    public double flashObfuscationEdgeBand() { return flashObfuscationEdgeBand; }
    public int flashObfuscationFlashesPerScan() { return flashObfuscationFlashesPerScan; }
    public int flashObfuscationCandidateAttemptsPerScan() { return flashObfuscationCandidateAttemptsPerScan; }
    public int flashObfuscationMinLifetimeTicks() { return flashObfuscationMinLifetimeTicks; }
    public int flashObfuscationMaxLifetimeTicks() { return flashObfuscationMaxLifetimeTicks; }
    public double flashObfuscationMinDistance() { return flashObfuscationMinDistance; }
    public double flashObfuscationMaxDistance() { return flashObfuscationMaxDistance; }
    public int flashObfuscationMinYOffset() { return flashObfuscationMinYOffset; }
    public int flashObfuscationMaxYOffset() { return flashObfuscationMaxYOffset; }
    public boolean flashObfuscationRequireSolidRealBlock() { return flashObfuscationRequireSolidRealBlock; }
    public boolean flashObfuscationRequireNotVisible() { return flashObfuscationRequireNotVisible; }
    public boolean flashObfuscationAvoidRealMaskMaterials() { return flashObfuscationAvoidRealMaskMaterials; }
    public boolean flashObfuscationAvoidExistingMaskedOrDecoy() { return flashObfuscationAvoidExistingMaskedOrDecoy; }
    public List<Material> flashObfuscationFakeMaterials() { return flashObfuscationFakeMaterials; }

    private record PlaceholderProfile(Material fallback, List<Material> pool, Map<Material, Material> overrides) {}
}
