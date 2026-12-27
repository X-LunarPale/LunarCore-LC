package com.lunarboreal.teleport;

import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.block.Block;
import org.bukkit.util.BoundingBox;

import java.util.EnumSet;
import java.util.Set;

/** 安全落点工具：避免岩浆、虚空、窒息、火焰等。仅在主线程调用。 */
public final class SafeLocation {

    private static final Set<Material> DANGEROUS = EnumSet.of(
            Material.LAVA, Material.FIRE, Material.SOUL_FIRE, Material.MAGMA_BLOCK, Material.CACTUS,
            Material.CAMPFIRE, Material.SOUL_CAMPFIRE, Material.SWEET_BERRY_BUSH, Material.WITHER_ROSE,
            Material.POWDER_SNOW, Material.END_PORTAL, Material.NETHER_PORTAL, Material.END_GATEWAY,
            Material.POINTED_DRIPSTONE, Material.COBWEB);

    private SafeLocation() {}

    public static boolean isDangerous(Material m) {
        return DANGEROUS.contains(m);
    }

    /** (x,y,z) 为脚所在方块：脚下实心、脚与头可通过且不危险。 */
    public static boolean isSafe(World w, int x, int y, int z) {
        if (y <= w.getMinHeight() || y >= w.getMaxHeight() - 1) return false;
        Block below = w.getBlockAt(x, y - 1, z);
        Material bt = below.getType();
        if (!(bt.isSolid() || bt == Material.WATER) || DANGEROUS.contains(bt)) return false;
        return passable(w.getBlockAt(x, y, z)) && passable(w.getBlockAt(x, y + 1, z));
    }

    private static boolean passable(Block b) {
        Material t = b.getType();
        if (DANGEROUS.contains(t)) return false;
        return b.isPassable();
    }

    /** 按实际地表选择重生点，找不到安全陆地时返回 null。 */
    public static Location findRespawn(Location spawn, int radius) {
        World world = spawn.getWorld();
        if (world == null) return null;
        int x = spawn.getBlockX(), z = spawn.getBlockZ();
        if (safeRespawn(world, x, spawn.getBlockY(), z)) {
            return new Location(world, x + 0.5, spawn.getBlockY(), z + 0.5, spawn.getYaw(), spawn.getPitch());
        }
        int limit = Math.max(0, Math.min(radius, 16));
        for (int r = 0; r <= limit; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    int bx = x + dx, bz = z + dz;
                    if (!insideBorder(world, bx, spawn.getBlockY(), bz)) continue;
                    int y = world.getHighestBlockYAt(bx, bz, HeightMap.MOTION_BLOCKING_NO_LEAVES) + 1;
                    if (safeRespawn(world, bx, y, bz)) {
                        return new Location(world, bx + 0.5, y, bz + 0.5, spawn.getYaw(), spawn.getPitch());
                    }
                }
            }
        }
        return null;
    }

    private static boolean safeRespawn(World world, int x, int y, int z) {
        if (!insideBorder(world, x, y, z) || !isSafe(world, x, y, z)) return false;
        Block floor = world.getBlockAt(x, y - 1, z);
        if (floor.isLiquid() || world.getBlockAt(x, y, z).isLiquid()
                || world.getBlockAt(x, y + 1, z).isLiquid()) return false;
        var bounds = floor.getBoundingBox();
        return bounds.getMaxY() <= y && bounds.getMaxY() > y - 1
                && bounds.getMinX() <= x + 0.2 && bounds.getMaxX() >= x + 0.8
                && bounds.getMinZ() <= z + 0.2 && bounds.getMaxZ() >= z + 0.8;
    }

    private static boolean insideBorder(World world, int x, int y, int z) {
        WorldBorder border = world.getWorldBorder();
        return border.isInside(new Location(world, x + 0.2, y, z + 0.2))
                && border.isInside(new Location(world, x + 0.8, y, z + 0.8));
    }

    /** /back：原点安全时直接返回，否则逐层搜索圆形范围，整层无落点才升高一格。 */
    public static Location findBack(Location loc, int radius) {
        World world = loc.getWorld();
        if (world == null) return null;
        int x = loc.getBlockX(), z = loc.getBlockZ();
        int startY = Math.max(world.getMinHeight() + 1, loc.getBlockY());
        int maxY = world.getMaxHeight() - 2;
        if (world.getEnvironment() == World.Environment.NETHER && loc.getBlockY() < 127)
            maxY = Math.min(maxY, 125);
        int limit = Math.max(20, radius);
        for (int y = startY; y <= maxY; y++) {
            for (int r = 0; r <= limit; r++) {
                for (int dx = -r; dx <= r; dx++) {
                    for (int dz = -r; dz <= r; dz++) {
                        if (Math.max(Math.abs(dx), Math.abs(dz)) != r
                                || (long) dx * dx + (long) dz * dz > (long) limit * limit) continue;
                        if (safeRespawn(world, x + dx, y, z + dz))
                            return center(loc, x + dx, y, z + dz);
                    }
                }
            }
        }
        return null;
    }

    /**
     * 保留安全的精确落点，再按高度距离逐层搜索附近位置。
     * @return 居中的安全位置（保留朝向），找不到返回 null
     */
    public static Location find(Location loc, int radius) {
        World w = loc.getWorld();
        if (w == null) return null;
        if (preciseSafe(loc)) return loc.clone();
        int minY = w.getMinHeight() + 1;
        int maxY = w.getMaxHeight() - 2;
        if (w.getEnvironment() == World.Environment.NETHER && loc.getBlockY() < 127) maxY = Math.min(maxY, 125);
        int bx = loc.getBlockX(), bz = loc.getBlockZ();
        int by = loc.getBlockY();
        if (by < minY) {
            // 虚空：取最高方块之上
            by = w.getHighestBlockYAt(bx, bz) + 1;
        }
        by = Math.max(minY, Math.min(maxY, by));
        int limit = Math.max(0, radius);
        for (int distance = 0; distance <= Math.max(maxY - by, by - minY); distance++) {
            for (int direction : distance == 0 ? new int[]{1} : new int[]{1, -1}) {
                int y = by + distance * direction;
                if (y < minY || y > maxY) continue;
                for (int r = 0; r <= limit; r++) {
                    for (int dx = -r; dx <= r; dx++) {
                        for (int dz = -r; dz <= r; dz++) {
                            if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                            Location candidate = landingAt(loc, bx + dx, y, bz + dz);
                            if (candidate != null) return candidate;
                        }
                    }
                }
            }
        }
        return null;
    }

    private static Location landingAt(Location src, int x, int y, int z) {
        World world = src.getWorld();
        for (int floorY = y; floorY >= y - 1; floorY--) {
            Block floor = world.getBlockAt(x, floorY, z);
            if (isDangerous(floor.getType())) continue;
            for (BoundingBox shape : floor.getCollisionShape().getBoundingBoxes()) {
                double top = floorY + shape.getMaxY();
                if (top < y || top >= y + 1) continue;
                Location candidate = new Location(world, x + .5, top, z + .5, src.getYaw(), src.getPitch());
                if (preciseSafe(candidate)) return candidate;
            }
            if (floor.getType() == Material.WATER && floorY == y - 1) {
                Location candidate = new Location(world, x + .5, y, z + .5, src.getYaw(), src.getPitch());
                if (preciseSafe(candidate)) return candidate;
            }
        }
        return null;
    }

    private static boolean preciseSafe(Location loc) {
        World world = loc.getWorld();
        double x = loc.getX(), y = loc.getY(), z = loc.getZ();
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || y < world.getMinHeight() + 1 || y + 1.8 > world.getMaxHeight()) return false;
        double epsilon = 1.0e-6;
        BoundingBox body = new BoundingBox(x - .3 + epsilon, y + epsilon, z - .3 + epsilon,
                x + .3 - epsilon, y + 1.8 - epsilon, z + .3 - epsilon);
        WorldBorder border = world.getWorldBorder();
        if (!border.isInside(new Location(world, body.getMinX(), y, body.getMinZ()))
                || !border.isInside(new Location(world, body.getMaxX(), y, body.getMaxZ()))) return false;
        boolean supported = false;
        for (int bx = (int) Math.floor(body.getMinX()); bx <= (int) Math.floor(body.getMaxX()); bx++) {
            for (int bz = (int) Math.floor(body.getMinZ()); bz <= (int) Math.floor(body.getMaxZ()); bz++) {
                for (int by = (int) Math.floor(y) - 1; by <= (int) Math.floor(body.getMaxY()); by++) {
                    Block block = world.getBlockAt(bx, by, bz);
                    if (isDangerous(block.getType())) {
                        if (by + 1 > y - epsilon) return false;
                        continue;
                    }
                    if (block.getType() == Material.WATER && by + 1 >= y - epsilon && by <= y)
                        supported = true;
                    for (BoundingBox shape : block.getCollisionShape().getBoundingBoxes()) {
                        BoundingBox box = shape.clone().shift(bx, by, bz);
                        if (box.overlaps(body)) return false;
                        if (box.getMaxY() <= y + epsilon && box.getMaxY() > y - 1
                                && box.getMinX() < body.getMaxX() && box.getMaxX() > body.getMinX()
                                && box.getMinZ() < body.getMaxZ() && box.getMaxZ() > body.getMinZ())
                            supported = true;
                    }
                }
            }
        }
        return supported;
    }

    private static Location center(Location src, int x, int y, int z) {
        Location l = new Location(src.getWorld(), x + 0.5, y, z + 0.5, src.getYaw(), src.getPitch());
        // 原位置本就安全且在同一方块内时保留精确坐标
        if (src.getBlockX() == x && src.getBlockY() == y && src.getBlockZ() == z) return src.clone();
        return l;
    }
}
