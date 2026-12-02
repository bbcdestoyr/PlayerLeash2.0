package com.example.playerleash;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

import java.util.UUID;

/** The setup wizard: choose how new pets start out. */
final class SettingsMenu implements InventoryHolder {

    static final int LEASH = 10, SPEED = 11, ROPE = 12, CAGE_SIZE = 13, CAGE_MAT = 14, DRESS = 15;
    static final int NOBREAK = 19, NOATTACK = 20, CUFFFX = 21, BELL = 22, APPLY = 25;

    final UUID owner;
    private Inventory inventory;

    private SettingsMenu(UUID owner) {
        this.owner = owner;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }

    static SettingsMenu create(UUID owner, Pet d) {
        SettingsMenu m = new SettingsMenu(owner);
        m.inventory = Bukkit.createInventory(m, 36, Component.text("Pet setup"));
        Inventory inv = m.inventory;
        NamedTextColor y = NamedTextColor.YELLOW;
        inv.setItem(LEASH, PetMenu.item(Material.LEAD, "Leash length: " + Pet.LEASH_NAMES[d.leashLevel], y,
                "How far new pets can go before the pull starts.", "Click to change."));
        inv.setItem(SPEED, PetMenu.item(Material.SUGAR, "Walk speed: " + Pet.SPEED_NAMES[d.speedLevel], y,
                "Click to change."));
        inv.setItem(ROPE, PetMenu.item(Material.STRING, "Rope: " + Pet.ROPE_NAMES[d.ropeStyle], y,
                "How the leash looks.", "Click to change."));
        String size = d.cageSize == 1 ? "1x1 (player height)" : d.cageSize + "x" + d.cageSize;
        inv.setItem(CAGE_SIZE, PetMenu.item(Material.SCAFFOLDING, "Cage size: " + size, y, "Click to change."));
        inv.setItem(CAGE_MAT, PetMenu.item(Pet.CAGE_MATERIALS[d.cageMat], "Cage material: " + Pet.CAGE_MATERIAL_NAMES[d.cageMat], y,
                "Click to change."));
        inv.setItem(DRESS, PetMenu.item(Material.PINK_DYE,
                d.dressOn ? "Maid dress: ON (" + DressStyles.NAMES[d.dressStyle] + ")" : "Maid dress: OFF",
                d.dressOn ? NamedTextColor.LIGHT_PURPLE : NamedTextColor.GRAY,
                "Click to turn on or off.", "Right-click to change the style."));
        inv.setItem(NOBREAK, toggle(Material.IRON_PICKAXE, "Can't break blocks", d.noBreak));
        inv.setItem(NOATTACK, toggle(Material.IRON_SWORD, "Can't attack", d.noAttack));
        inv.setItem(CUFFFX, toggle(Material.IRON_CHAIN, "Cuff effects", d.cuffEffects));
        inv.setItem(BELL, toggle(Material.BELL, "Bell", d.bell));
        inv.setItem(APPLY, PetMenu.item(Material.EMERALD, "Apply to my current pets", NamedTextColor.GREEN,
                "Copies these choices onto the pets you already have."));
        return m;
    }

    private static org.bukkit.inventory.ItemStack toggle(Material mat, String name, boolean on) {
        return PetMenu.item(mat, name + (on ? ": ON" : ": OFF"), on ? NamedTextColor.GREEN : NamedTextColor.GRAY,
                "Starting value for new pets.", "Click to toggle.");
    }
}
