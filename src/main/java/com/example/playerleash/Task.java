package com.example.playerleash;

import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;

import java.util.Locale;

/** A job the owner gives the pet: fetch (pick up) or mine (break) some amount of one item. */
final class Task {
    final boolean mine;
    final Material material;
    final int amount;
    int progress;

    Task(boolean mine, Material material, int amount, int progress) {
        this.mine = mine;
        this.material = material;
        this.amount = amount;
        this.progress = progress;
    }

    static String pretty(Material m) {
        String[] words = m.name().toLowerCase(Locale.ROOT).split("_");
        StringBuilder sb = new StringBuilder();
        for (String w : words) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        }
        return sb.toString();
    }

    String title() {
        return (mine ? "Mine " : "Fetch ") + amount + " " + pretty(material);
    }

    boolean done() {
        return progress >= amount;
    }

    void save(ConfigurationSection c) {
        c.set("type", mine ? "mine" : "fetch");
        c.set("material", material.name());
        c.set("amount", amount);
        c.set("progress", progress);
    }

    static Task load(ConfigurationSection c) {
        if (c == null) return null;
        Material m = Material.matchMaterial(c.getString("material", ""));
        if (m == null || c.getInt("amount") <= 0) return null;
        return new Task("mine".equals(c.getString("type")), m, c.getInt("amount"), c.getInt("progress"));
    }
}
