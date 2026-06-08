package basementhost.randomchad;

import org.bukkit.World;

import java.util.Objects;
import java.util.UUID;

public final class ChunkKey {
    private final UUID worldId;
    private final int x;
    private final int z;

    private ChunkKey(UUID worldId, int x, int z) {
        this.worldId = worldId;
        this.x = x;
        this.z = z;
    }

    public static ChunkKey of(World world, int x, int z) {
        return new ChunkKey(world.getUID(), x, z);
    }

    public static ChunkKey of(BlockKey blockKey) {
        return new ChunkKey(blockKey.worldId(), blockKey.x() >> 4, blockKey.z() >> 4);
    }

    public UUID worldId() { return worldId; }
    public int x() { return x; }
    public int z() { return z; }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof ChunkKey key)) return false;
        return x == key.x && z == key.z && Objects.equals(worldId, key.worldId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(worldId, x, z);
    }
}
