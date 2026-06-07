package basementhost.randomchad;

import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.jetbrains.annotations.NotNull;

public final class AntiPiePlugin extends JavaPlugin {
    private AntiPieConfig antiPieConfig;
    private BlockEntityMaskService blockEntityMaskService;
    private EntityMaskService entityMaskService;
    private ProtocolMaskService protocolMaskService;
    private BukkitTask scanTask;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        antiPieConfig = new AntiPieConfig(this);
        blockEntityMaskService = new BlockEntityMaskService(this, antiPieConfig);
        entityMaskService = new EntityMaskService(this, antiPieConfig);
        protocolMaskService = new ProtocolMaskService(this, antiPieConfig, blockEntityMaskService, entityMaskService);

        Bukkit.getPluginManager().registerEvents(blockEntityMaskService, this);
        Bukkit.getPluginManager().registerEvents(entityMaskService, this);

        protocolMaskService.register();
        startScanner();
        getLogger().info("AntiPie enabled.");
    }

    @Override
    public void onDisable() {
        if (scanTask != null) scanTask.cancel();
        if (protocolMaskService != null) protocolMaskService.unregister();
        if (blockEntityMaskService != null) blockEntityMaskService.revealAll();
        if (entityMaskService != null) entityMaskService.revealAll();
        VisibilityUtil.clearCache();
        getLogger().info("AntiPie disabled.");
    }

    private void startScanner() {
        if (scanTask != null) scanTask.cancel();
        long interval = Math.max(1L, antiPieConfig.scanIntervalTicks());
        scanTask = Bukkit.getScheduler().runTaskTimer(this, () -> {
            if (!antiPieConfig.enabled()) return;
            for (Player player : Bukkit.getOnlinePlayers()) {
                if (player.hasPermission(antiPieConfig.bypassPermission())) {
                    blockEntityMaskService.revealAllFor(player);
                    entityMaskService.revealAllFor(player);
                    continue;
                }
                blockEntityMaskService.scan(player);
                entityMaskService.scan(player);
            }
        }, 20L, interval);
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command,
                             @NotNull String label, @NotNull String[] args) {
        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            reloadConfig();
            antiPieConfig.reload();
            VisibilityUtil.clearCache();
            blockEntityMaskService.revealAll();
            entityMaskService.revealAll();
            protocolMaskService.register();
            startScanner();
            sender.sendMessage("§aAntiPie config reloaded.");
            return true;
        }
        sender.sendMessage("§eUsage: /antipie reload");
        return true;
    }
}
