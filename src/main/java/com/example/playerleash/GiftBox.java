package com.example.playerleash;

import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.util.UUID;

/** A small chest of presents for one pet. The owner puts things in, the pet takes them out. */
final class GiftBox implements InventoryHolder {

    final UUID petId;
    boolean saved;
    private Inventory inventory;

    private GiftBox(UUID petId) {
        this.petId = petId;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }

    static GiftBox create(Pet p, String petName) {
        GiftBox box = new GiftBox(p.petId);
        box.inventory = Bukkit.createInventory(box, 27, Component.text("Gifts for " + petName));
        int i = 0;
        for (ItemStack it : p.gifts) {
            if (i >= 27) break;
            box.inventory.setItem(i++, it.clone());
        }
        return box;
    }
}
