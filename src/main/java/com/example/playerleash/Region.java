package com.example.playerleash;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;

import java.util.UUID;

/** A border drawn between two corners (east-west and north-south only, any height). */
record Region(UUID world, int minX, int minZ, int maxX, int maxZ) {

    static Region of(Location a, Location b) {
        if (a == null || b == null || a.getWorld() == null || !a.getWorld().equals(b.getWorld())) return null;
        return new Region(a.getWorld().getUID(),
                Math.min(a.getBlockX(), b.getBlockX()), Math.min(a.getBlockZ(), b.getBlockZ()),
                Math.max(a.getBlockX(), b.getBlockX()), Math.max(a.getBlockZ(), b.getBlockZ()));
    }

    boolean contains(Location l) {
        if (l.getWorld() == null || !l.getWorld().getUID().equals(world)) return false;
        return l.getX() >= minX && l.getX() < maxX + 1 && l.getZ() >= minZ && l.getZ() < maxZ + 1;
    }

    /** The nearest spot inside the border (a little away from the edge). */
    Location clamp(Location l) {
        World w = Bukkit.getWorld(world);
        if (w == null) return l;
        Location out = l.clone();
        out.setWorld(w);
        out.setX(Math.max(minX + 0.4, Math.min(maxX + 1 - 0.4, l.getX())));
        out.setZ(Math.max(minZ + 0.4, Math.min(maxZ + 1 - 0.4, l.getZ())));
        return out;
    }

    String describe() {
        return (maxX - minX + 1) + " x " + (maxZ - minZ + 1) + " blocks";
    }

    void save(ConfigurationSection c) {
        c.set("world", world.toString());
        c.set("min-x", minX);
        c.set("min-z", minZ);
        c.set("max-x", maxX);
        c.set("max-z", maxZ);
    }

    static Region load(ConfigurationSection c) {
        if (c == null) return null;
        try {
            return new Region(UUID.fromString(c.getString("world", "")),
                    c.getInt("min-x"), c.getInt("min-z"), c.getInt("max-x"), c.getInt("max-z"));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
