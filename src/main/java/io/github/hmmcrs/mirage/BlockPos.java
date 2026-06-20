package io.github.hmmcrs.mirage;

import org.bukkit.Location;
import org.bukkit.World;

import java.util.Objects;
import java.util.UUID;

public final class BlockPos {
    private final UUID worldId;
    private final int x;
    private final int y;
    private final int z;

    public BlockPos(UUID worldId, int x, int y, int z) {
        this.worldId = worldId;
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public static BlockPos of(Location location) {
        World world = location.getWorld();
        if (world == null) {
            throw new IllegalArgumentException("Location world cannot be null");
        }
        return new BlockPos(world.getUID(), location.getBlockX(), location.getBlockY(), location.getBlockZ());
    }

    public static BlockPos of(World world, int x, int y, int z) {
        return new BlockPos(world.getUID(), x, y, z);
    }

    public UUID worldId() {
        return worldId;
    }

    public int x() {
        return x;
    }

    public int y() {
        return y;
    }

    public int z() {
        return z;
    }

    public long chunkKey() {
        return chunkKey(x >> 4, z >> 4);
    }

    public static long chunkKey(int cx, int cz) {
        return (((long) cx) << 32) ^ (cz & 0xffffffffL);
    }

    public Location toLocation(World world) {
        return new Location(world, x, y, z);
    }

    public double distanceSquared(Location location) {
        World world = location.getWorld();
        if (world == null || !world.getUID().equals(worldId)) {
            return Double.MAX_VALUE;
        }
        double dx = (x + 0.5D) - location.getX();
        double dy = (y + 0.5D) - location.getY();
        double dz = (z + 0.5D) - location.getZ();
        return dx * dx + dy * dy + dz * dz;
    }

    @Override
    public boolean equals(Object o) {
        if (!(o instanceof BlockPos other)) {
            return false;
        }
        return x == other.x && y == other.y && z == other.z && worldId.equals(other.worldId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(worldId, x, y, z);
    }
}
