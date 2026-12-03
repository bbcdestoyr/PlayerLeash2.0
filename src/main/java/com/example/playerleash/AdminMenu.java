package com.example.playerleash;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Staff panel: every bond on the server. */
final class AdminMenu implements InventoryHolder {

    record Entry(UUID petId, String petName, String masterName, boolean online, String status) {}

    static final int PER_PAGE = 45;
    static final int PREV = 45, INFO = 49, NEXT = 53;

    final int page;
    final List<Entry> entries;
    private Inventory inventory;

    private AdminMenu(int page, List<Entry> entries) {
        this.page = page;
        this.entries = entries;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }

    static AdminMenu create(int page, List<Entry> all) {
        int pages = Math.max(1, (all.size() + PER_PAGE - 1) / PER_PAGE);
        page = Math.max(0, Math.min(page, pages - 1));
        List<Entry> shown = new ArrayList<>(all.subList(page * PER_PAGE, Math.min(all.size(), (page + 1) * PER_PAGE)));
        AdminMenu m = new AdminMenu(page, shown);
        m.inventory = Bukkit.createInventory(m, 54, Component.text("All pets (" + all.size() + ")"));
        for (int i = 0; i < shown.size(); i++) {
            Entry e = shown.get(i);
            ItemStack head = new ItemStack(Material.PLAYER_HEAD);
            SkullMeta meta = (SkullMeta) head.getItemMeta();
            meta.setOwningPlayer(Bukkit.getOfflinePlayer(e.petId()));
            meta.displayName(Component.text(e.petName(), e.online() ? NamedTextColor.GREEN : NamedTextColor.GRAY));
            meta.lore(List.of(
                    Component.text("Owner: " + e.masterName(), NamedTextColor.GRAY),
                    Component.text(e.status(), NamedTextColor.GRAY),
                    Component.text("Left-click: go to them", NamedTextColor.YELLOW),
                    Component.text("Shift-click: force release", NamedTextColor.RED)));
            head.setItemMeta(meta);
            m.inventory.setItem(i, head);
        }
        if (page > 0) m.inventory.setItem(PREV, PetMenu.item(Material.ARROW, "Previous page", NamedTextColor.YELLOW));
        if (page < pages - 1) m.inventory.setItem(NEXT, PetMenu.item(Material.ARROW, "Next page", NamedTextColor.YELLOW));
        m.inventory.setItem(INFO, PetMenu.item(Material.BOOK, "Page " + (page + 1) + " of " + pages, NamedTextColor.AQUA));
        return m;
    }
}
