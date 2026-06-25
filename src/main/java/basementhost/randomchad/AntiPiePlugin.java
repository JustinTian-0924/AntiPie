package basementhost.randomchad;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class AntiPiePlugin extends JavaPlugin {
    private AntiPieConfig antiPieConfig;
    private WorldTargetIndex worldTargetIndex;
    private AsyncVisibilityEngine asyncVisibilityEngine;
    private BlockEntityMaskService blockEntityMaskService;
    private EntityMaskService entityMaskService;
    private DecoyBlockService decoyBlockService;
    private NonTileDecoyService nonTileDecoyService;
    private FlashBlockService flashBlockService;
    private PlayerEspConfig playerEspConfig;
    private PlayerEspService playerEspService;
    private ProtocolMaskService protocolMaskService;
    private BukkitTask scanTask;
    private final Map<UUID, ScanState> scanStates = new HashMap<>();
    private int scanCursor = 0;
    private long scannerTick = 0L;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        saveResource("player-esp.yml", false);
        antiPieConfig = new AntiPieConfig(this);
        playerEspConfig = new PlayerEspConfig(this);
        blockEntityMaskService = new BlockEntityMaskService(this, antiPieConfig);
        entityMaskService = new EntityMaskService(this, antiPieConfig);
        decoyBlockService = new DecoyBlockService(this, antiPieConfig);
        nonTileDecoyService = new NonTileDecoyService(this, antiPieConfig, blockEntityMaskService, decoyBlockService);
        flashBlockService = new FlashBlockService(this, antiPieConfig, blockEntityMaskService, decoyBlockService);
        playerEspService = new PlayerEspService(this, playerEspConfig);
        protocolMaskService = new ProtocolMaskService(this, antiPieConfig, blockEntityMaskService, entityMaskService);

        Bukkit.getPluginManager().registerEvents(worldTargetIndex, this);
        Bukkit.getPluginManager().registerEvents(blockEntityMaskService, this);
        Bukkit.getPluginManager().registerEvents(entityMaskService, this);
        Bukkit.getPluginManager().registerEvents(decoyBlockService, this);
        Bukkit.getPluginManager().registerEvents(nonTileDecoyService, this);
        Bukkit.getPluginManager().registerEvents(flashBlockService, this);
        Bukkit.getPluginManager().registerEvents(playerEspService, this);

        protocolMaskService.register();
        playerEspService.start();
        startScanner();
        getLogger().info("AntiPie enabled.");
    }

    @Override
    public void onDisable() {
        if (scanTask != null) scanTask.cancel();
        if (protocolMaskService != null) protocolMaskService.unregister();
        if (blockEntityMaskService != null) {
            blockEntityMaskService.revealAll();
            blockEntityMaskService.clearNonTileIndex();
        }
        if (entityMaskService != null) entityMaskService.revealAll();
        if (decoyBlockService != null) decoyBlockService.revealAll();
        if (nonTileDecoyService != null) nonTileDecoyService.revealAll();
        if (flashBlockService != null) flashBlockService.revealAll();
        if (playerEspService != null) playerEspService.stop();
        scanStates.clear();
        if (worldTargetIndex != null) worldTargetIndex.clear();
        VisibilityUtil.clearCache();
        getLogger().info("AntiPie disabled.");
    }

    /**
     * Round-robin scanner.
     *
     * The old scanner processed every online player on the same tick. That is
     * responsive, but it creates visible spikes on servers with many players or
     * storage-heavy areas. This scheduler scans only a small player budget per
     * tick, separates block scans from entity scans, and skips block LOS work
     * when the player has not moved/turned enough since the previous block scan.
     */
    private void startScanner() {
        if (scanTask != null) scanTask.cancel();
        scanCursor = 0;
        scannerTick = 0L;

        scanTask = Bukkit.getScheduler().runTaskTimer(this, () -> {
            scannerTick++;
            if (!antiPieConfig.enabled()) return;

            List<Player> players = new ArrayList<>(Bukkit.getOnlinePlayers());
            if (players.isEmpty()) {
                scanStates.clear();
                return;
            }

            int budget = Math.min(antiPieConfig.maxPlayersScannedPerTick(), players.size());
            int checked = 0;
            int processed = 0;

            while (checked < players.size() && processed < budget) {
                if (scanCursor >= players.size()) scanCursor = 0;
                Player player = players.get(scanCursor++);
                checked++;
                processed++;
                processPlayerScan(player, scannerTick);
            }
        }, 20L, 1L);
    }

    private void processPlayerScan(Player player, long nowTick) {
        if (player == null || !player.isOnline()) return;

        if (player.hasPermission(antiPieConfig.bypassPermission())) {
            blockEntityMaskService.revealAllFor(player);
            entityMaskService.revealAllFor(player);
            decoyBlockService.revealAllFor(player);
            nonTileDecoyService.revealAllFor(player);
            flashBlockService.revealAllFor(player);
            if (playerEspService != null) playerEspService.revealAllFor(player);
            scanStates.remove(player.getUniqueId());
            return;
        }

        ScanState state = scanStates.computeIfAbsent(player.getUniqueId(), ignored -> new ScanState());

        if (shouldRunBlockScan(player, state, nowTick)) {
            blockEntityMaskService.scan(player);
            state.lastBlockScanTick = nowTick;
            state.capture(player);
        }

        if (nowTick - state.lastNonTileScanTick >= antiPieConfig.nonTileScanIntervalTicks()) {
            blockEntityMaskService.scanNonTileBlocks(player);
            state.lastNonTileScanTick = nowTick;
        }

        if (nowTick - state.lastEntityScanTick >= antiPieConfig.entityScanIntervalTicks()) {
            entityMaskService.scan(player);
            state.lastEntityScanTick = nowTick;
        }

        if (nowTick - state.lastObfuscationScanTick >= antiPieConfig.obfuscationScanIntervalTicks()) {
            decoyBlockService.scan(player);
            state.lastObfuscationScanTick = nowTick;
        }

        if (nowTick - state.lastNonTileDecoyScanTick >= antiPieConfig.nonTileDecoyScanIntervalTicks()) {
            nonTileDecoyService.scan(player);
            state.lastNonTileDecoyScanTick = nowTick;
        }

        if (nowTick - state.lastFlashScanTick >= antiPieConfig.flashObfuscationScanIntervalTicks()) {
            flashBlockService.scan(player);
            state.lastFlashScanTick = nowTick;
        }
    }

    private boolean shouldRunBlockScan(Player player, ScanState state, long nowTick) {
        if (state.lastBlockScanTick <= 0L) return true;

        long sinceLastScan = nowTick - state.lastBlockScanTick;
        if (sinceLastScan >= antiPieConfig.forceRescanIntervalTicks()) return true;
        if (sinceLastScan < antiPieConfig.blockScanIntervalTicks()) return false;

        return state.movedOrRotatedEnough(player, antiPieConfig.movementRescanDistance(), antiPieConfig.rotationRescanDegrees());
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command,
                             @NotNull String label, @NotNull String[] args) {
        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            reloadConfig();
            antiPieConfig.reload();
            playerEspConfig.reload();
            scanStates.clear();
            VisibilityUtil.clearCache();
            if (worldTargetIndex != null) {
                worldTargetIndex.clear();
                worldTargetIndex.indexLoadedChunks();
            }
            blockEntityMaskService.revealAll();
            blockEntityMaskService.clearNonTileIndex();
            entityMaskService.revealAll();
            decoyBlockService.revealAll();
            nonTileDecoyService.revealAll();
            flashBlockService.revealAll();
            if (playerEspService != null) playerEspService.restart();
            protocolMaskService.register();
            startScanner();
            Bukkit.getScheduler().runTaskLater(this, () -> blockEntityMaskService.scheduleClientChunkRemaskForAll(), 5L);
            sender.sendMessage("§aAntiPie config reloaded.");
            return true;
        }
        sender.sendMessage("§eUsage: /antipie reload");
        return true;
    }

    private static final class ScanState {
        private long lastBlockScanTick = 0L;
        private long lastEntityScanTick = 0L;
        private long lastNonTileScanTick = 0L;
        private long lastObfuscationScanTick = 0L;
        private long lastNonTileDecoyScanTick = 0L;
        private long lastFlashScanTick = 0L;
        private UUID worldId;
        private double x;
        private double y;
        private double z;
        private float yaw;
        private float pitch;

        private void capture(Player player) {
            Location loc = player.getLocation();
            worldId = loc.getWorld() == null ? null : loc.getWorld().getUID();
            x = loc.getX();
            y = loc.getY();
            z = loc.getZ();
            yaw = loc.getYaw();
            pitch = loc.getPitch();
        }

        private boolean movedOrRotatedEnough(Player player, double movementDistance, double rotationDegrees) {
            Location loc = player.getLocation();
            if (worldId == null || loc.getWorld() == null || !worldId.equals(loc.getWorld().getUID())) return true;

            double dx = loc.getX() - x;
            double dy = loc.getY() - y;
            double dz = loc.getZ() - z;
            double thresholdSquared = movementDistance * movementDistance;
            if (dx * dx + dy * dy + dz * dz >= thresholdSquared) return true;

            return angleDelta(loc.getYaw(), yaw) >= rotationDegrees || Math.abs(loc.getPitch() - pitch) >= rotationDegrees;
        }

        private static double angleDelta(float a, float b) {
            double diff = Math.abs(a - b) % 360.0D;
            return diff > 180.0D ? 360.0D - diff : diff;
        }
    }
}
