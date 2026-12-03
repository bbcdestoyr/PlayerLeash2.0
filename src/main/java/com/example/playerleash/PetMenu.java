package com.example.playerleash;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Inventory menus: a pet picker and the per-pet control panel. */
final class PetMenu implements InventoryHolder {

    enum Kind { SELECT, CONTROL }

    static final int SLOT_WALK = 10;
    static final int SLOT_SIT = 11;
    static final int SLOT_TELEPORT = 12;
    static final int SLOT_FACE = 13;
    static final int SLOT_CAGE = 14;
    static final int SLOT_FREEWILL = 15;
    static final int SLOT_DRESS = 16;
    static final int SLOT_CAGE_SIZE = 19;
    static final int SLOT_CAGE_MAT = 20;
    static final int SLOT_NOBREAK = 21;
    static final int SLOT_NOATTACK = 22;
    static final int SLOT_CUFFS = 23;
    static final int SLOT_INVENTORY = 24;
    static final int SLOT_LEASH_LEN = 28;
    static final int SLOT_SPEED = 29;
    static final int SLOT_COME = 30;
    static final int SLOT_CARRY = 31;
    static final int SLOT_CUFF_FX = 32;
    static final int SLOT_STAY = 33;
    static final int SLOT_HEEL = 34;
    static final int SLOT_BELL = 37;
    static final int SLOT_BLIND = 38;
    static final int SLOT_REGION = 39;
    static final int SLOT_TASK = 41;
    static final int SLOT_ROPE = 42;
    static final int SLOT_COOWNERS = 43;
    static final int SLOT_AUTOSIT = 45;
    static final int SLOT_MARKER = 51;
    static final int SLOT_PING = 52;
    static final int SLOT_ALERT = 53;
    static final int SLOT_LEVEL = 46;
    static final int SLOT_HOME = 47;
    static final int SLOT_GOHOME = 48;
    static final int SLOT_KENNEL = 49;
    static final int SLOT_GIFT = 50;
    static final int SLOT_RELEASE = 40;

    final Kind kind;
    final UUID masterId;
    final UUID petId; // only for CONTROL
    private Inventory inventory;

    private PetMenu(Kind kind, UUID masterId, UUID petId) {
        this.kind = kind;
        this.masterId = masterId;
        this.petId = petId;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }

    static PetMenu select(Player master, List<Pet> pets) {
        PetMenu menu = new PetMenu(Kind.SELECT, master.getUniqueId(), null);
        int size = 9 * Math.max(1, (int) Math.ceil(pets.size() / 9.0));
        menu.inventory = Bukkit.createInventory(menu, Math.min(size, 54), Component.text("Choose a pet"));
        for (int i = 0; i < pets.size() && i < 54; i++) {
            Player pet = Bukkit.getPlayer(pets.get(i).petId);
            if (pet == null) continue;
            ItemStack head = new ItemStack(Material.PLAYER_HEAD);
            SkullMeta meta = (SkullMeta) head.getItemMeta();
            meta.setOwningPlayer(pet);
            meta.displayName(label(pet.getName(), NamedTextColor.GOLD));
            head.setItemMeta(meta);
            menu.inventory.setItem(i, head);
        }
        return menu;
    }

    static PetMenu control(Player master, Player pet, Pet data, List<String> kennels) {
        PetMenu menu = new PetMenu(Kind.CONTROL, master.getUniqueId(), pet.getUniqueId());
        menu.inventory = Bukkit.createInventory(menu, 54, Component.text("Pet: " + pet.getName()));
        Inventory inv = menu.inventory;

        if (data.freeWill || data.cage != null) {
            String why = data.cage != null ? "Locked while caged." : "Locked while free will is on.";
            inv.setItem(SLOT_WALK, item(Material.GRAY_DYE, "Walk free", NamedTextColor.DARK_GRAY, why));
            inv.setItem(SLOT_SIT, item(Material.GRAY_DYE, "Sit / stay", NamedTextColor.DARK_GRAY, why));
            inv.setItem(SLOT_TELEPORT, item(Material.GRAY_DYE, "Teleport to me", NamedTextColor.DARK_GRAY, why));
            inv.setItem(SLOT_FACE, item(Material.GRAY_DYE, "Face me", NamedTextColor.DARK_GRAY, why));
            inv.setItem(SLOT_COME, item(Material.GRAY_DYE, "Come here", NamedTextColor.DARK_GRAY, why));
            inv.setItem(SLOT_CARRY, item(Material.GRAY_DYE, "Carry", NamedTextColor.DARK_GRAY, why));
        } else {
            if (data.leashed) {
                inv.setItem(SLOT_WALK, item(Material.LEAD, "Walk free", NamedTextColor.GREEN,
                        "Takes the rope off.", "They can go as far as they like."));
            } else {
                inv.setItem(SLOT_WALK, item(Material.LEAD, "Put back on leash", NamedTextColor.GREEN,
                        "Puts the rope back on.", "Teleports them to you if they are far away."));
            }
            inv.setItem(SLOT_SIT, item(Material.OAK_STAIRS,
                    data.sitting ? "Stand" : "Sit / stay", NamedTextColor.YELLOW,
                    data.sitting ? "Lets them move again." : "They can't move until you say so."));
            inv.setItem(SLOT_TELEPORT, item(Material.ENDER_PEARL, "Teleport to me", NamedTextColor.LIGHT_PURPLE));
            inv.setItem(SLOT_FACE, item(Material.ENDER_EYE, "Face me", NamedTextColor.AQUA));
            inv.setItem(SLOT_COME, item(Material.LEATHER_BOOTS, "Come here", NamedTextColor.GREEN,
                    "They walk over to you at a normal pace."));
            inv.setItem(SLOT_CARRY, item(Material.SADDLE, data.carried ? "Carry: ON" : "Carry: OFF",
                    data.carried ? NamedTextColor.GREEN : NamedTextColor.GRAY,
                    data.carried ? "They are riding on you." : "They ride on you.",
                    "Click to toggle. You can only carry one."));
        }

        if (data.freeWill) {
            inv.setItem(SLOT_FREEWILL, item(Material.NETHER_STAR, "Free will: ON", NamedTextColor.GREEN,
                    "They can do anything.", "You still own them.", "Click to turn off (puts the leash back on)."));
        } else {
            inv.setItem(SLOT_FREEWILL, item(Material.NETHER_STAR, "Free will: OFF", NamedTextColor.GRAY,
                    "Click to let them do anything.", "You will still own them."));
        }

        String sizeText = data.cageSize == 1 ? "1x1 (player height)" : data.cageSize + "x" + data.cageSize;
        String matName = Pet.CAGE_MATERIAL_NAMES[data.cageMat];
        if (data.cage != null) {
            inv.setItem(SLOT_CAGE, item(Pet.CAGE_MATERIALS[data.cageMat], "Cage: ON", NamedTextColor.GREEN,
                    "They are locked in.", "Click to open the cage."));
        } else {
            inv.setItem(SLOT_CAGE, item(Pet.CAGE_MATERIALS[data.cageMat], "Cage: OFF", NamedTextColor.GRAY,
                    "Locks them in a cage.", "They can still use commands.",
                    "They can't break out or teleport out."));
        }
        inv.setItem(SLOT_CAGE_SIZE, item(Material.SCAFFOLDING, "Cage size: " + sizeText, NamedTextColor.YELLOW,
                "Click to change: 1x1, 3x3, 5x5, 7x7, 9x9.", "The maid dress is hidden in a 1x1 cage."));
        inv.setItem(SLOT_CAGE_MAT, item(Pet.CAGE_MATERIALS[data.cageMat], "Cage material: " + matName, NamedTextColor.YELLOW,
                "Click to change: glass, pink glass,", "pink wool, iron bars."));

        inv.setItem(SLOT_NOBREAK, item(Material.IRON_PICKAXE, data.noBreak ? "Can't break blocks: ON" : "Can't break blocks: OFF",
                data.noBreak ? NamedTextColor.GREEN : NamedTextColor.GRAY,
                data.noBreak ? "They can't break blocks." : "They can break blocks.", "Click to toggle."));
        inv.setItem(SLOT_NOATTACK, item(Material.IRON_SWORD, data.noAttack ? "Can't attack: ON" : "Can't attack: OFF",
                data.noAttack ? NamedTextColor.GREEN : NamedTextColor.GRAY,
                data.noAttack ? "They can't hit you or any other player." : "They can hit players.", "Click to toggle."));
        inv.setItem(SLOT_CUFFS, item(Material.IRON_BARS, data.cuffed ? "Handcuffs: ON" : "Handcuffs: OFF",
                data.cuffed ? NamedTextColor.GREEN : NamedTextColor.GRAY,
                "Cuffs on wrists and ankles.", "Click to toggle."));

        inv.setItem(SLOT_LEASH_LEN, item(Material.LEAD, "Leash length: " + Pet.LEASH_NAMES[data.leashLevel], NamedTextColor.YELLOW,
                "How far they can go before the pull starts.", "Click to change: short, normal, long, very long."));
        inv.setItem(SLOT_SPEED, item(Material.SUGAR, "Walk speed: " + Pet.SPEED_NAMES[data.speedLevel], NamedTextColor.YELLOW,
                "Click to change: normal, slow, very slow."));
        inv.setItem(SLOT_CUFF_FX, item(Material.IRON_CHAIN, data.cuffEffects ? "Cuff effects: ON" : "Cuff effects: OFF",
                data.cuffEffects ? NamedTextColor.GREEN : NamedTextColor.GRAY,
                "While cuffed they can't use items,", "drop things or open inventories.", "Click to toggle."));

        boolean busy = data.freeWill || data.cage != null;
        if (busy) {
            String why = data.cage != null ? "Locked while caged." : "Locked while free will is on.";
            inv.setItem(SLOT_STAY, item(Material.GRAY_DYE, "Stay area", NamedTextColor.DARK_GRAY, why));
            inv.setItem(SLOT_HEEL, item(Material.GRAY_DYE, "Heel", NamedTextColor.DARK_GRAY, why));
        } else {
            if (data.stay) {
                inv.setItem(SLOT_STAY, item(Material.RED_BED, "Stay area: ON (" + Pet.STAY_RADII[data.stayRadiusIdx] + " blocks)",
                        NamedTextColor.GREEN, "They can't go further than that from the spot.",
                        "Click to turn off.", "Right-click to change the size."));
            } else {
                inv.setItem(SLOT_STAY, item(Material.RED_BED, "Stay area: OFF", NamedTextColor.GRAY,
                        "Click to set the area where they are now.", "Takes the rope off.",
                        "Right-click to change the size (" + Pet.STAY_RADII[data.stayRadiusIdx] + " blocks)."));
            }
            inv.setItem(SLOT_HEEL, item(Material.BONE, data.heel ? "Heel: ON" : "Heel: OFF",
                    data.heel ? NamedTextColor.GREEN : NamedTextColor.GRAY,
                    "They follow you a few blocks behind.", "Takes the rope off.", "Click to toggle."));
        }
        inv.setItem(SLOT_BELL, item(Material.BELL, data.bell ? "Bell: ON" : "Bell: OFF",
                data.bell ? NamedTextColor.GREEN : NamedTextColor.GRAY,
                "A jingle whenever they move.", "Click to toggle."));
        inv.setItem(SLOT_BLIND, item(Material.BLACK_DYE, data.blind ? "Blindfold: ON" : "Blindfold: OFF",
                data.blind ? NamedTextColor.GREEN : NamedTextColor.GRAY,
                "A band over the eyes and a dark screen.", "Click to toggle."));

        String styleName = DressStyles.NAMES[data.dressStyle];
        if (data.dressOn) {
            inv.setItem(SLOT_DRESS, item(Material.PINK_DYE, "Maid dress: ON (" + styleName + ")", NamedTextColor.LIGHT_PURPLE,
                    "Click to take it off.", "Right-click to change the style."));
        } else {
            inv.setItem(SLOT_DRESS, item(Material.PINK_DYE, "Maid dress: OFF", NamedTextColor.GRAY,
                    "Click to put it on.", "Right-click to change the style.", "Style: " + styleName));
        }

        inv.setItem(SLOT_INVENTORY, item(Material.CHEST, "View inventory", NamedTextColor.AQUA,
                "See what they are carrying.", "View only: you can't take or add items."));

        int lvl = data.level();
        inv.setItem(SLOT_LEVEL, item(Material.EXPERIENCE_BOTTLE, "Level " + lvl + " (" + data.levelTitle() + ")", NamedTextColor.GREEN,
                "XP: " + data.xp + " / " + Pet.xpFor(lvl + 1), "Finished tasks give XP."));
        if (data.home != null) {
            inv.setItem(SLOT_HOME, item(Material.WHITE_BED, "Home bed: set", NamedTextColor.GREEN,
                    "They respawn there.", "Click to move it to where you stand.", "Right-click to clear."));
        } else {
            inv.setItem(SLOT_HOME, item(Material.WHITE_BED, "Home bed: not set", NamedTextColor.GRAY,
                    "Click to set it where you stand.", "They respawn there."));
        }
        if (busy || data.home == null) {
            inv.setItem(SLOT_GOHOME, item(Material.GRAY_DYE, "Go home", NamedTextColor.DARK_GRAY,
                    data.home == null ? "Set a home bed first." : "Locked while caged or free will is on."));
        } else {
            inv.setItem(SLOT_GOHOME, item(Material.LODESTONE, "Go home", NamedTextColor.GREEN, "Sends them to their home bed."));
        }
        inv.setItem(SLOT_KENNEL, item(Material.BARREL, "Kennels: " + (kennels.isEmpty() ? "none" : String.join(", ", kennels)),
                NamedTextColor.YELLOW, "Save a spot: /pets kennel set <name>",
                "Send them: /pets kennel send " + pet.getName() + " <name> [cage]"));
        inv.setItem(SLOT_AUTOSIT, item(Material.OAK_STAIRS,
                data.autoSitIdx == 0 ? "Auto-sit: OFF" : "Auto-sit: after " + Pet.AUTOSIT_SECS[data.autoSitIdx] + "s",
                data.autoSitIdx == 0 ? NamedTextColor.GRAY : NamedTextColor.GREEN,
                "They sit down after standing still.", "Click to change: off, 30s, 1m, 2m, 5m."));
        inv.setItem(SLOT_MARKER, item(Material.GLOWSTONE_DUST, data.marker ? "Marker: ON" : "Marker: OFF",
                data.marker ? NamedTextColor.GREEN : NamedTextColor.GRAY,
                "A glowing outline so you can spot them.", "Click to toggle."));
        inv.setItem(SLOT_PING, item(Material.COMPASS, "Find them", NamedTextColor.AQUA,
                "Shows the distance and direction,", "points your compass at them", "and draws a short trail."));
        inv.setItem(SLOT_ALERT, item(Material.BELL,
                data.alertIdx == 0 ? "Distance alert: OFF" : "Distance alert: " + Pet.ALERT_DIST[data.alertIdx] + " blocks",
                data.alertIdx == 0 ? NamedTextColor.GRAY : NamedTextColor.GREEN,
                "A warning when they get this far away.", "Click to change: off, 30, 60, 100."));
        inv.setItem(SLOT_GIFT, item(Material.ENDER_CHEST, "Gift box (" + data.gifts.size() + " stacks)", NamedTextColor.LIGHT_PURPLE,
                "Put presents in for them to collect.", "They open it with /gifts."));

        boolean primary = master.getUniqueId().equals(data.masterId);
        if (data.regionOn && data.region != null) {
            inv.setItem(SLOT_REGION, item(Material.FILLED_MAP, "Region lock: ON (" + data.region.describe() + ")", NamedTextColor.GREEN,
                    "They can't leave the border.", "Click to turn off."));
        } else {
            inv.setItem(SLOT_REGION, item(Material.MAP, "Region lock: OFF", NamedTextColor.GRAY,
                    "Uses the border you marked with the stick.", "Get the stick with /pets region wand.",
                    "Left-click one corner, right-click the other.", "Click here to lock them in."));
        }
        if (!data.tasks.isEmpty()) {
            List<String> lines = new ArrayList<>();
            for (Task t : data.tasks) lines.add(t.title() + ": " + t.progress + "/" + t.amount);
            lines.add("Click to cancel all tasks.");
            inv.setItem(SLOT_TASK, item(Material.WRITABLE_BOOK, "Tasks (" + data.tasks.size() + ")", NamedTextColor.GOLD,
                    lines.toArray(new String[0])));
        } else {
            inv.setItem(SLOT_TASK, item(Material.WRITABLE_BOOK, "Tasks: none", NamedTextColor.GRAY,
                    "Give one with:", "/pets task " + pet.getName() + " fetch 10 cobblestone", "(or: mine 10 stone, up to 5 at once)"));
        }
        inv.setItem(SLOT_ROPE, item(Material.STRING, "Rope: " + Pet.ROPE_NAMES[data.ropeStyle], NamedTextColor.YELLOW,
                "Click to change the leash look."));
        List<String> names = new ArrayList<>();
        for (java.util.UUID u : data.coOwners) {
            String n = Bukkit.getOfflinePlayer(u).getName();
            names.add(n != null ? n : "unknown");
        }
        inv.setItem(SLOT_COOWNERS, item(Material.PLAYER_HEAD, "Co-owners: " + (names.isEmpty() ? "none" : String.join(", ", names)),
                NamedTextColor.AQUA, "Share with /pets share " + pet.getName() + " <player>",
                "Remove with /pets unshare " + pet.getName() + " <player>"));

        if (primary) {
            inv.setItem(SLOT_RELEASE, item(Material.BARRIER, "Disown", NamedTextColor.DARK_RED,
                    "Frees them. They are no longer yours."));
        } else {
            inv.setItem(SLOT_RELEASE, item(Material.GRAY_DYE, "Disown", NamedTextColor.DARK_GRAY,
                    "Only the main owner can disown."));
        }
        return menu;
    }

    static ItemStack item(Material material, String name, NamedTextColor color, String... lore) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(label(name, color));
        if (lore.length > 0) {
            List<Component> lines = new ArrayList<>();
            for (String line : lore) {
                lines.add(Component.text(line, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false));
            }
            meta.lore(lines);
        }
        stack.setItemMeta(meta);
        return stack;
    }

    private static Component label(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }
}
