package com.example.playerleash;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * A cage around a player's feet: 1x1 (player height), or 3x3 up to 9x9, in glass, pink glass,
 * pink wool or iron bars. Only air and replaceable blocks are swapped (and put back afterwards); solid blocks that are
 * already part of the shell stay as they are and are protected too.
 */
final class Cage {

    private record Saved(Block block, BlockData data) {}

    private final World world;
    private final int bx, by, bz;
    private final int size, radius, height;
    private final List<Saved> saved = new ArrayList<>();
    private final Set<Block> shell = new HashSet<>();

    private Cage(Location feet, int size) {
        this.size = size;
        this.radius = size / 2;
        this.height = size == 1 ? 2 : 3;
        this.world = feet.getWorld();
        this.bx = feet.getBlockX();
        this.by = feet.getBlockY();
        this.bz = feet.getBlockZ();
    }

    static Cage build(Location feet, int size, Material material) {
        Cage c = new Cage(feet, size);
        BlockData data = material.createBlockData();
        int edge = c.radius + 1;
        for (int dx = -edge; dx <= edge; dx++) {
            for (int dy = -1; dy <= c.height; dy++) {
                for (int dz = -edge; dz <= edge; dz++) {
                    boolean boundary = Math.abs(dx) == edge || Math.abs(dz) == edge || dy == -1 || dy == c.height;
                    if (!boundary) continue;
                    Block b = c.world.getBlockAt(c.bx + dx, c.by + dy, c.bz + dz);
                    c.shell.add(b);
                    if (b.getType().isAir() || b.isReplaceable()) {
                        c.saved.add(new Saved(b, b.getBlockData()));
                        b.setBlockData(data, true);
                    }
                }
            }
        }
        return c;
    }

    int size() {
        return size;
    }

    /** Puts every swapped block back the way it was. */
    void restore() {
        for (int i = saved.size() - 1; i >= 0; i--) {
            Saved s = saved.get(i);
            s.block().setBlockData(s.data(), true);
        }
        saved.clear();
        shell.clear();
    }

    boolean protects(Block b) {
        return shell.contains(b);
    }

    boolean inside(Location l) {
        if (l.getWorld() == null || !l.getWorld().equals(world)) return false;
        return l.getX() >= bx - radius && l.getX() < bx + radius + 1
                && l.getZ() >= bz - radius && l.getZ() < bz + radius + 1
                && l.getY() >= by - 0.5 && l.getY() <= by + height;
    }

    Location center() {
        return new Location(world, bx + 0.5, by, bz + 0.5);
    }
}
