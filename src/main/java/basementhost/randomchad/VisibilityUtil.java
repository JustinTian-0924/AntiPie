package basementhost.randomchad;

import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

public final class VisibilityUtil {
    private VisibilityUtil() {}

    public static boolean visibleTo(Player player, Location target, AntiPieConfig config) {
        if (!player.getWorld().equals(target.getWorld())) return false;
        Location eye = player.getEyeLocation();
        double distance = eye.distance(target);
        if (distance <= config.closeRevealRadius()) return true;
        if (distance > config.maxDistance()) return false;
        if (!config.useLineOfSight()) return true;

        Vector direction = target.toVector().subtract(eye.toVector());
        RayTraceResult hit = player.getWorld().rayTraceBlocks(
                eye,
                direction.normalize(),
                distance,
                FluidCollisionMode.NEVER,
                true
        );
        return hit == null;
    }

    public static boolean visibleTo(Player player, Entity entity, AntiPieConfig config) {
        return visibleTo(player, entity.getLocation().add(0, entity.getHeight() * 0.5, 0), config);
    }
}
