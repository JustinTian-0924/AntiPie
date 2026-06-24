package basementhost.randomchad;

import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

public final class PlayerEspConfig {
    private final Plugin plugin;
    private final File file;
    private FileConfiguration config;

    private boolean enabled;
    private Set<String> includedWorlds;
    private Set<String> excludedWorlds;
    private String bypassPermission;
    private long scanIntervalTicks;
    private int maxViewersPerTick;
    private long visibilityCacheTtlMs;
    private double maxDistance;
    private double closeRevealRadius;
    private boolean hideByDefaultUntilScanned;
    private String sampleMode;
    private double rayStep;
    private boolean useOccludingBlocksAsBlockers;
    private boolean liquidsBlockVisibility;
    private boolean revealThroughThinWalls;
    private int maxBlockingBlocksToReveal;
    private double thinWallMaxDistance;
    private String hidingMode;
    private double fakeTeleportHorizontalOffset;
    private double fakeTeleportVerticalOffset;
    private boolean cancelHiddenTrackingPackets;
    private boolean fallbackToBukkitHide;
    private Set<Material> additionalBlockers;
    private Set<Material> transparentWhitelist;
    private Set<GameMode> ignoredGameModes;
    private boolean opsBypass;
    private boolean debugVerbose;

    public PlayerEspConfig(Plugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "player-esp.yml");
        reload();
    }

    public void reload() {
        if (!file.exists()) {
            plugin.saveResource("player-esp.yml", false);
        }
        config = YamlConfiguration.loadConfiguration(file);

        enabled = config.getBoolean("enabled", true);
        includedWorlds = new HashSet<>(config.getStringList("worlds.include"));
        excludedWorlds = new HashSet<>(config.getStringList("worlds.exclude"));
        bypassPermission = config.getString("permissions.bypass", "antipie.playeresp.bypass");
        scanIntervalTicks = Math.max(1L, config.getLong("scanner.interval-ticks", 2L));
        maxViewersPerTick = Math.max(1, config.getInt("scanner.max-viewers-per-tick", 3));
        visibilityCacheTtlMs = Math.max(0L, config.getLong("scanner.visibility-cache-ttl-ms", 200L));
        maxDistance = Math.max(1.0D, config.getDouble("visibility.max-distance", 96.0D));
        closeRevealRadius = Math.max(0.0D, config.getDouble("visibility.close-reveal-radius", 6.0D));
        hideByDefaultUntilScanned = config.getBoolean("visibility.hide-by-default-until-scanned", true);
        sampleMode = config.getString("visibility.sample-mode", "FULL_BODY").toUpperCase(Locale.ROOT);
        rayStep = Math.max(0.10D, config.getDouble("visibility.ray-step", 0.25D));
        useOccludingBlocksAsBlockers = config.getBoolean("visibility.use-occluding-blocks-as-blockers", true);
        liquidsBlockVisibility = config.getBoolean("visibility.liquids-block-visibility", false);
        revealThroughThinWalls = config.getBoolean("visibility.thin-wall-reveal.enabled", true);
        maxBlockingBlocksToReveal = Math.max(0, config.getInt("visibility.thin-wall-reveal.max-blocking-blocks", 2));
        thinWallMaxDistance = Math.max(0.0D, config.getDouble("visibility.thin-wall-reveal.max-distance", 32.0D));
        hidingMode = config.getString("hiding.mode", "FAKE_TELEPORT").toUpperCase(Locale.ROOT);
        fakeTeleportHorizontalOffset = Math.max(0.0D, config.getDouble("hiding.fake-teleport-horizontal-offset", 4096.0D));
        fakeTeleportVerticalOffset = Math.max(64.0D, config.getDouble("hiding.fake-teleport-vertical-offset", 2048.0D));
        cancelHiddenTrackingPackets = config.getBoolean("hiding.cancel-hidden-tracking-packets", true);
        fallbackToBukkitHide = config.getBoolean("hiding.fallback-to-bukkit-hide", false);
        additionalBlockers = parseMaterialSet("visibility.additional-blockers");
        transparentWhitelist = parseMaterialSet("visibility.transparent-whitelist");
        ignoredGameModes = parseGameModeSet("ignore.game-modes");
        opsBypass = config.getBoolean("ignore.ops-bypass", true);
        debugVerbose = config.getBoolean("debug.verbose", false);
    }

    private Set<Material> parseMaterialSet(String path) {
        Set<Material> result = new HashSet<>();
        for (String name : config.getStringList(path)) {
            Material material = Material.matchMaterial(name);
            if (material == null) {
                plugin.getLogger().warning("Unknown material in player-esp.yml " + path + ": " + name);
                continue;
            }
            result.add(material);
        }
        return result;
    }

    private Set<GameMode> parseGameModeSet(String path) {
        Set<GameMode> result = new HashSet<>();
        for (String name : config.getStringList(path)) {
            try {
                result.add(GameMode.valueOf(name.toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException ex) {
                plugin.getLogger().warning("Unknown gamemode in player-esp.yml " + path + ": " + name);
            }
        }
        return result;
    }

    public boolean worldAllowed(World world) {
        if (world == null) return false;
        String name = world.getName();
        if (!includedWorlds.isEmpty() && !includedWorlds.contains(name)) return false;
        return !excludedWorlds.contains(name);
    }

    public boolean enabled() { return enabled; }
    public String bypassPermission() { return bypassPermission; }
    public long scanIntervalTicks() { return scanIntervalTicks; }
    public int maxViewersPerTick() { return maxViewersPerTick; }
    public long visibilityCacheTtlMs() { return visibilityCacheTtlMs; }
    public double maxDistance() { return maxDistance; }
    public double closeRevealRadius() { return closeRevealRadius; }
    public boolean hideByDefaultUntilScanned() { return hideByDefaultUntilScanned; }
    public String sampleMode() { return sampleMode; }
    public double rayStep() { return rayStep; }
    public boolean useOccludingBlocksAsBlockers() { return useOccludingBlocksAsBlockers; }
    public boolean liquidsBlockVisibility() { return liquidsBlockVisibility; }
    public boolean revealThroughThinWalls() { return revealThroughThinWalls; }
    public int maxBlockingBlocksToReveal() { return maxBlockingBlocksToReveal; }
    public double thinWallMaxDistance() { return thinWallMaxDistance; }
    public String hidingMode() { return hidingMode; }
    public double fakeTeleportHorizontalOffset() { return fakeTeleportHorizontalOffset; }
    public double fakeTeleportVerticalOffset() { return fakeTeleportVerticalOffset; }
    public boolean cancelHiddenTrackingPackets() { return cancelHiddenTrackingPackets; }
    public boolean fallbackToBukkitHide() { return fallbackToBukkitHide; }
    public Set<Material> additionalBlockers() { return additionalBlockers; }
    public Set<Material> transparentWhitelist() { return transparentWhitelist; }
    public Set<GameMode> ignoredGameModes() { return ignoredGameModes; }
    public boolean opsBypass() { return opsBypass; }
    public boolean debugVerbose() { return debugVerbose; }
}
