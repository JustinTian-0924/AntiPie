package basementhost.randomchad;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;

import java.util.Objects;
import java.util.UUID;

public final class BlockKey {
    private final UUID worldId;
    private final int x;
    private final int y;
    private final int z;

    private BlockKey(UUID worldId, int x, int y, int z) {
        this.worldId = worldId;
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public static BlockKey of(Block block) {
        return new BlockKey(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
    }

    public static BlockKey of(UUID worldId, int x, int y, int z) {
        return new BlockKey(worldId, x, y, z);
    }

    public Location toLocation(World world) {
        return new Location(world, x, y, z);
    }

    public UUID worldId() { return worldId; }
    public int x() { return x; }
    public int y() { return y; }
    public int z() { return z; }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof BlockKey key)) return false;
        return x == key.x && y == key.y && z == key.z && Objects.equals(worldId, key.worldId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(worldId, x, y, z);
    }
}
