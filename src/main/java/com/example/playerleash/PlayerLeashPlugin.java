package com.example.playerleash;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Chicken;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LeashHitch;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityUnleashEvent;
import org.bukkit.event.entity.PlayerLeashEntityEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerUnleashEntityEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class PlayerLeashPlugin extends JavaPlugin implements Listener {

    private static final MiniMessage MM = MiniMessage.miniMessage();

    private final Map<UUID, Pet> pets = new LinkedHashMap<>();      // key = pet player
    private final Map<UUID, UUID> anchorIndex = new HashMap<>();    // anchor entity -> pet player
    private final Map<UUID, Request> requests = new HashMap<>();    // key = player being asked

    private record Request(UUID masterId, long expiresAt) {}

    /** A saved pet whose owner or pet is offline right now. */
    private record Bond(UUID masterId, UUID petId, String petName, String masterName, ConfigurationSection state) {}

    private record ShareReq(UUID masterId, UUID petId, long expiresAt, int minutes) {}

    private NamespacedKey anchorKey;
    private NamespacedKey remoteKey;
    private NamespacedKey slowKey;
    private NamespacedKey wandKey;
    private record Ping(UUID petId, long until) {}
    private final Map<UUID, Ping> pings = new HashMap<>();              // key = owner
    private final Map<UUID, String> pins = new HashMap<>();             // key = player, value = salt:hash
    private final Map<UUID, Long> unlockedUntil = new HashMap<>();
    private final Map<UUID, Integer> pinFails = new HashMap<>();
    private final Map<UUID, Long> pinLockedOut = new HashMap<>();
    private int pinUnlockMinutes = 10;
    private record TransferReq(UUID fromId, UUID petId, long expiresAt) {}
    private final Map<UUID, TransferReq> transfers = new HashMap<>();             // key = player asked to take over
    private final Map<UUID, Map<String, Location>> kennels = new HashMap<>();   // key = owner
    private boolean logActions;
    private final Map<UUID, Pet> defaults = new HashMap<>();          // setup wizard choices, key = owner
    private final Map<UUID, ShareReq> shares = new HashMap<>();       // key = player being invited
    private final Map<UUID, Location[]> selections = new HashMap<>(); // border corners, key = owner

    private double pullStart, tetherDistance, maxPullSpeed, anchorHeight;
    private int timeoutSeconds, maxPets;
    private boolean allowSelfRelease;
    private int defaultDressStyle;
    private boolean dressByDefault;
    private boolean internalTp; // true while the plugin itself teleports a caged pet
    private boolean blockFlying;
    private int tickCount;
    private File dataFile;
    private final Map<UUID, Bond> dormant = new LinkedHashMap<>(); // saved pets, key = pet

    // ------------------------------------------------------------------ setup

    @Override
    public void onEnable() {
        saveDefaultConfig();
        anchorKey = new NamespacedKey(this, "anchor");
        remoteKey = new NamespacedKey(this, "remote");
        slowKey = new NamespacedKey(this, "slowed");
        wandKey = new NamespacedKey(this, "wand");
        loadSettings();
        loadData();
        if (getConfig().getBoolean("backup-on-start", true) && dataFile.exists()) backupNow(false);
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, this::tick, 1L, 1L);
        for (Player online : Bukkit.getOnlinePlayers()) tryActivate(online);
    }

    @Override
    public void onDisable() {
        for (Player pl : Bukkit.getOnlinePlayers()) {
            if (pl.getOpenInventory().getTopInventory().getHolder() instanceof GiftBox) pl.closeInventory();
        }
        for (Pet p : new ArrayList<>(pets.values())) suspend(p);
    }

    private void loadSettings() {
        reloadConfig();
        timeoutSeconds = getConfig().getInt("request-timeout-seconds", 30);
        maxPets = getConfig().getInt("pet-limit", 0); // 0 = no limit
        pullStart = getConfig().getDouble("pull-start-distance", 4.0);
        tetherDistance = getConfig().getDouble("tether-teleport-distance", 25.0);
        maxPullSpeed = getConfig().getDouble("max-pull-speed", 0.6);
        anchorHeight = getConfig().getDouble("anchor-height-offset", 1.1);
        allowSelfRelease = getConfig().getBoolean("pet-can-unleash-self", false);
        int style = getConfig().getInt("dress-style", 1) - 1;
        defaultDressStyle = Math.max(0, Math.min(style, DressStyles.STYLES.length - 1));
        dressByDefault = getConfig().getBoolean("dress-on-by-default", false);
        blockFlying = getConfig().getBoolean("block-flying-while-leashed", true);
        logActions = getConfig().getBoolean("log-actions", true);
        pinUnlockMinutes = Math.max(1, getConfig().getInt("pin-unlock-minutes", 10));
        Dress.followPassenger = !"teleport".equalsIgnoreCase(getConfig().getString("dress-follow", "passenger"));
        Dress.heightAdjust = (float) getConfig().getDouble("dress-height-adjust", 0.0);
    }

    /** All messages go only to the people involved, never to the whole server. */
    private void send(Player p, String mini) {
        p.sendMessage(MM.deserialize(mini));
    }

    private void log(String line) {
        if (!logActions) return;
        try {
            File dir = new File(getDataFolder(), "logs");
            dir.mkdirs();
            String text = java.time.LocalTime.now().withNano(0) + " " + line + System.lineSeparator();
            java.nio.file.Files.writeString(new File(dir, java.time.LocalDate.now() + ".log").toPath(), text,
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (IOException ex) {
            getLogger().warning("Couldn't write the log: " + ex.getMessage());
        }
    }

    // --------------------------------------------------------------- commands

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String name = command.getName().toLowerCase();

        if (name.equals("playerleash")) {
            if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
                loadSettings();
                sender.sendMessage(Component.text("PlayerLeash reloaded."));
            } else if (args.length == 1 && args[0].equalsIgnoreCase("backup")) {
                String made = backupNow(true);
                sender.sendMessage(Component.text(made == null ? "Backup failed (see the console)." : "Saved backups/" + made));
            } else if (args.length == 1 && args[0].equalsIgnoreCase("backups")) {
                List<String> names = backupNames();
                if (names.isEmpty()) sender.sendMessage(Component.text("No backups yet."));
                for (String n : names.subList(0, Math.min(10, names.size()))) sender.sendMessage(Component.text(n));
            } else if (args.length == 2 && args[0].equalsIgnoreCase("restore")) {
                sender.sendMessage(Component.text(restoreBackup(args[1])
                        ? "Restored " + args[1] + ". A backup of the previous state was made first."
                        : "No such backup. See /playerleash backups"));
            } else if (args.length == 1 && args[0].equalsIgnoreCase("list")) {
                if (sender instanceof Player staff) openAdmin(staff, 0);
                else sender.sendMessage(Component.text("Players only."));
            } else if (args.length >= 1 && args[0].equalsIgnoreCase("log")) {
                int n = 15;
                if (args.length >= 2) {
                    try {
                        n = Math.max(1, Math.min(50, Integer.parseInt(args[1])));
                    } catch (NumberFormatException ignored) { }
                }
                File f = new File(new File(getDataFolder(), "logs"), java.time.LocalDate.now() + ".log");
                try {
                    List<String> lines = f.exists() ? java.nio.file.Files.readAllLines(f.toPath()) : List.of();
                    if (lines.isEmpty()) sender.sendMessage(Component.text("Nothing logged today."));
                    for (String line : lines.subList(Math.max(0, lines.size() - n), lines.size())) {
                        sender.sendMessage(Component.text(line));
                    }
                } catch (IOException ex) {
                    sender.sendMessage(Component.text("Couldn't read the log."));
                }
            } else {
                sender.sendMessage(Component.text("Usage: /playerleash reload | log [lines] | list | backup | backups | restore <file>"));
            }
            return true;
        }

        if (!(sender instanceof Player player)) {
            sender.sendMessage(Component.text("Players only."));
            return true;
        }

        switch (name) {
            case "leash" -> handleLeashCommand(player, args);
            case "unleash" -> handleUnleashCommand(player, args);
            case "pets" -> handlePetsCommand(player, args);
            case "callowner" -> handleCallOwner(player);
            case "pc" -> handlePetChat(player, args);
            case "gifts" -> {
                Pet mine = pets.get(player.getUniqueId());
                if (mine == null) send(player, "<gray>You aren't anyone's pet.");
                else openGift(player, mine);
            }
            case "petremote" -> {
                if (controlled(player.getUniqueId()).isEmpty()) {
                    send(player, "<red>You have no pets.");
                } else {
                    giveRemote(player);
                    send(player, "<green>Here is your Pet Controller.");
                }
            }
            default -> { return false; }
        }
        return true;
    }

    private String status(Pet p) {
        List<String> s = new ArrayList<>();
        s.add(p.freeWill ? "free will" : p.leashed ? "leashed" : "walking free");
        if (p.cage != null) s.add("caged " + p.cage.size() + "x" + p.cage.size());
        if (p.sitting) s.add("sitting");
        if (p.carried) s.add("carried");
        if (p.heel) s.add("heel");
        if (p.stay) s.add("stay area");
        if (p.cuffed) s.add("cuffed");
        if (p.blind) s.add("blindfolded");
        return String.join(", ", s);
    }

    private Pet findControlled(Player who, String name) {
        for (Pet p : controlled(who.getUniqueId())) {
            if (nameOf(p.petId).equalsIgnoreCase(name)) return p;
        }
        return null;
    }

    private void handlePetsCommand(Player player, String[] args) {
        UUID me = player.getUniqueId();
        String sub = args.length == 0 ? "list" : args[0].toLowerCase();
        if (java.util.Set.of("bring", "go", "task", "home", "kennel", "gift", "transfer", "share", "guest", "unshare", "perm", "find").contains(sub)
                && !pinGate(player)) return;
        switch (sub) {
            case "pin" -> handlePin(player, args);
            case "bring", "go" -> {
                Pet found = args.length == 2 ? findControlled(player, args[1]) : null;
                Player pet = found == null ? null : Bukkit.getPlayer(found.petId);
                if (found == null || pet == null) {
                    send(player, "<red>That pet isn't online.");
                    return;
                }
                if (denied(found, player, CoPerm.MOVE)) return;
                if (found.cage != null) {
                    send(player, "<red>" + pet.getName() + " is in a cage. Open it first.");
                    return;
                }
                if (sub.equals("bring")) {
                    if (found.carried) {
                        send(player, "<gray>You're already carrying " + pet.getName() + ".");
                        return;
                    }
                    found.sitting = false;
                    found.comeUntil = 0;
                    pet.teleport(player.getLocation());
                } else {
                    if (player.isInsideVehicle() || !player.getPassengers().isEmpty()) {
                        send(player, "<red>You can't teleport while riding or carrying someone.");
                        return;
                    }
                    player.teleport(pet.getLocation());
                }
                log(player.getName() + " -> " + pet.getName() + ": " + sub);
            }
            case "settings" -> openSettings(player);
            case "region" -> {
                if (args.length == 2 && args[1].equalsIgnoreCase("wand")) {
                    giveWand(player);
                    send(player, "<green>Left-click one corner and right-click the opposite corner with the stick. Then press Region lock in a pet's menu.");
                } else if (args.length == 2 && args[1].equalsIgnoreCase("clear")) {
                    selections.remove(me);
                    send(player, "<green>Your marked border is cleared.");
                } else {
                    send(player, "<yellow>Usage: /pets region wand | /pets region clear");
                }
            }
            case "task" -> {
                Pet found = args.length >= 3 ? findControlled(player, args[1]) : null;
                if (found == null) {
                    send(player, "<yellow>Usage: /pets task <pet> fetch|mine <amount> <item>  or  /pets task <pet> clear [number]");
                    return;
                }
                if (denied(found, player, CoPerm.ITEMS)) return;
                if (args[2].equalsIgnoreCase("clear")) {
                    if (args.length == 4) {
                        try {
                            int idx = Integer.parseInt(args[3]) - 1;
                            if (idx < 0 || idx >= found.tasks.size()) throw new NumberFormatException();
                            found.tasks.remove(idx);
                        } catch (NumberFormatException ex) {
                            send(player, "<red>There is no task with that number.");
                            return;
                        }
                    } else {
                        found.tasks.clear();
                    }
                    send(player, "<green>Done.");
                    saveData();
                    return;
                }
                boolean mine = args[2].equalsIgnoreCase("mine");
                if (args.length != 5 || (!mine && !args[2].equalsIgnoreCase("fetch"))) {
                    send(player, "<yellow>Usage: /pets task <pet> fetch|mine <amount> <item>");
                    return;
                }
                if (found.tasks.size() >= Pet.MAX_TASKS) {
                    send(player, "<red>They already have " + Pet.MAX_TASKS + " tasks.");
                    return;
                }
                int amount;
                try {
                    amount = Integer.parseInt(args[3]);
                } catch (NumberFormatException ex) {
                    send(player, "<red>The amount has to be a number.");
                    return;
                }
                Material m = Material.matchMaterial(args[4]);
                if (amount < 1 || amount > 2304 || m == null || (mine ? !m.isBlock() : !m.isItem())) {
                    send(player, "<red>I don't know that " + (mine ? "block" : "item") + ", or the amount is not 1 to 2304.");
                    return;
                }
                Task t = new Task(mine, m, amount, 0);
                found.tasks.add(t);
                Player pet = Bukkit.getPlayer(found.petId);
                send(player, "<green>Task given: " + t.title() + ".");
                if (pet != null) send(pet, "<gold>New task: " + t.title() + ".");
                log(player.getName() + " -> " + nameOf(found.petId) + ": task " + t.title());
                saveData();
            }
            case "home" -> {
                Pet found = args.length == 3 ? findControlled(player, args[1]) : null;
                Player pet = found == null ? null : Bukkit.getPlayer(found.petId);
                if (found == null || pet == null) {
                    send(player, "<yellow>Usage: /pets home <pet> set|clear|go");
                    return;
                }
                if (denied(found, player, CoPerm.MOVE)) return;
                switch (args[2].toLowerCase()) {
                    case "set" -> {
                        found.home = player.getLocation().clone();
                        send(player, "<green>" + pet.getName() + "'s home bed is where you stand.");
                    }
                    case "clear" -> {
                        found.home = null;
                        send(player, "<green>Home bed cleared.");
                    }
                    case "go" -> {
                        if (found.home == null) send(player, "<red>No home bed is set.");
                        else if (found.cage != null) send(player, "<red>They are in a cage.");
                        else {
                            found.sitting = false;
                            found.comeUntil = 0;
                            pet.teleport(found.home);
                        }
                    }
                    default -> send(player, "<yellow>Usage: /pets home <pet> set|clear|go");
                }
                log(player.getName() + " -> " + pet.getName() + ": home " + args[2]);
                saveData();
            }
            case "kennel" -> {
                Map<String, Location> mine = kennels.computeIfAbsent(me, k -> new LinkedHashMap<>());
                String what = args.length >= 2 ? args[1].toLowerCase() : "list";
                switch (what) {
                    case "set" -> {
                        if (args.length != 3 || !args[2].matches("[A-Za-z0-9_-]{1,16}")) {
                            send(player, "<yellow>Usage: /pets kennel set <name>  (letters, numbers, - and _, up to 16)");
                        } else if (mine.size() >= 10 && !mine.containsKey(args[2])) {
                            send(player, "<red>You can have 10 kennels at most.");
                        } else {
                            mine.put(args[2], player.getLocation().clone());
                            send(player, "<green>Kennel " + args[2] + " saved here.");
                            saveData();
                        }
                    }
                    case "remove" -> {
                        if (args.length == 3 && mine.remove(args[2]) != null) {
                            send(player, "<green>Kennel removed.");
                            saveData();
                        } else {
                            send(player, "<red>No kennel with that name.");
                        }
                    }
                    case "send" -> {
                        Pet found = args.length >= 4 ? findControlled(player, args[2]) : null;
                        Location spot = args.length >= 4 ? mine.get(args[3]) : null;
                        Player pet = found == null ? null : Bukkit.getPlayer(found.petId);
                        if (found == null || pet == null || spot == null) {
                            send(player, "<yellow>Usage: /pets kennel send <pet> <name> [cage]");
                            return;
                        }
                        if (denied(found, player, CoPerm.MOVE)) return;
                        if (found.cage != null || found.carried) {
                            send(player, "<red>They are caged or being carried.");
                            return;
                        }
                        found.sitting = false;
                        found.comeUntil = 0;
                        pet.teleport(spot);
                        if (args.length >= 5 && args[4].equalsIgnoreCase("cage")) toggleCage(player, pet, found);
                        log(player.getName() + " -> " + pet.getName() + ": kennel " + args[3]);
                        saveData();
                    }
                    default -> {
                        if (mine.isEmpty()) send(player, "<gray>No kennels yet. Stand somewhere and use /pets kennel set <name>.");
                        for (Map.Entry<String, Location> k : mine.entrySet()) {
                            Location l = k.getValue();
                            send(player, "<white>" + k.getKey() + " <gray>(" + l.getBlockX() + ", " + l.getBlockY() + ", " + l.getBlockZ() + ")");
                        }
                    }
                }
            }
            case "gift" -> {
                Pet found = args.length == 2 ? findControlled(player, args[1]) : null;
                if (found == null) {
                    send(player, "<yellow>Usage: /pets gift <pet>");
                    return;
                }
                if (denied(found, player, CoPerm.ITEMS)) return;
                openGift(player, found);
            }
            case "transfer" -> {
                Pet found = args.length == 3 ? findControlled(player, args[1]) : null;
                if (found == null || !found.masterId.equals(me)) {
                    send(player, "<yellow>Usage: /pets transfer <your pet> <player>  (only the main owner can hand over)");
                    return;
                }
                Player target = Bukkit.getPlayerExact(args[2]);
                if (target == null || target.equals(player) || target.getUniqueId().equals(found.petId)
                        || pets.containsKey(target.getUniqueId())) {
                    send(player, "<red>That player can't take over.");
                    return;
                }
                if (maxPets > 0 && ownedCount(target.getUniqueId()) >= maxPets) {
                    send(player, "<red>" + target.getName() + " has too many pets already.");
                    return;
                }
                transfers.put(target.getUniqueId(), new TransferReq(me, found.petId, System.currentTimeMillis() + timeoutSeconds * 1000L));
                send(player, "<green>Asked " + target.getName() + " to take over " + nameOf(found.petId) + ".");
                send(target, "<gold>" + player.getName() + " wants to hand " + nameOf(found.petId) + " over to you. Stand near them, then: "
                        + "<click:run_command:'/pets taccept " + player.getName() + "'><hover:show_text:'Accept'><green>[Accept]</green></hover></click> "
                        + "<click:run_command:'/pets tdecline " + player.getName() + "'><hover:show_text:'Decline'><red>[Decline]</red></hover></click>");
            }
            case "taccept", "tdecline" -> {
                TransferReq req = transfers.get(me);
                Player from = args.length == 2 ? Bukkit.getPlayerExact(args[1]) : null;
                if (req == null || from == null || !req.fromId().equals(from.getUniqueId())) {
                    send(player, "<red>You have no hand-over request from that player.");
                    return;
                }
                Pet p = pets.get(req.petId());
                Player pet = p == null ? null : Bukkit.getPlayer(p.petId);
                if (sub.equals("tdecline") || p == null || pet == null || !p.masterId.equals(from.getUniqueId())) {
                    transfers.remove(me);
                    send(player, "<gray>Declined.");
                    send(from, "<gray>" + player.getName() + " declined.");
                    return;
                }
                if (!pet.getWorld().equals(player.getWorld()) || pet.getLocation().distance(player.getLocation()) > 10) {
                    send(player, "<red>Stand within 10 blocks of " + pet.getName() + " first, then accept again.");
                    return;
                }
                transfers.remove(me);
                p.masterId = me;
                p.coOwners.remove(me);
                p.comeTarget = null;
                if (p.hitch != null) {
                    LeashHitch h = p.hitch;
                    p.hitch = null;
                    cleanupHitch(h);
                }
                if (p.carried) {
                    p.carried = false;
                    from.removePassenger(pet);
                }
                if (p.leashed) relink(p);
                giveRemote(player);
                if (controlled(from.getUniqueId()).isEmpty()) removeRemotes(from);
                send(player, "<green>" + pet.getName() + " is now yours.");
                send(from, "<green>" + pet.getName() + " now belongs to " + player.getName() + ".");
                send(pet, "<yellow>You now belong to " + player.getName() + ".");
                log("TRANSFER " + from.getName() + " -> " + player.getName() + " for " + pet.getName());
                saveData();
            }
            case "perm" -> {
                Pet found = args.length >= 3 ? findControlled(player, args[1]) : null;
                UUID who = null;
                if (found != null) for (UUID u : found.coOwners) if (nameOf(u).equalsIgnoreCase(args[2])) who = u;
                if (found == null || !found.masterId.equals(me) || who == null) {
                    send(player, "<yellow>Usage: /pets perm <pet> <co-owner> [move|cage|cuffs|locks|looks|items] [on|off]");
                    return;
                }
                java.util.EnumSet<CoPerm> set = found.coPerms.computeIfAbsent(who, k -> java.util.EnumSet.allOf(CoPerm.class));
                if (args.length == 5) {
                    CoPerm cp = CoPerm.of(args[3]);
                    if (cp == null || !(args[4].equalsIgnoreCase("on") || args[4].equalsIgnoreCase("off"))) {
                        send(player, "<red>Use one of: move, cage, cuffs, locks, looks, items, then on or off.");
                        return;
                    }
                    if (args[4].equalsIgnoreCase("on")) set.add(cp); else set.remove(cp);
                    if (set.size() == CoPerm.values().length) found.coPerms.remove(who);
                    log(player.getName() + " set " + nameOf(who) + " " + cp.key() + " " + args[4] + " on " + nameOf(found.petId));
                    saveData();
                }
                java.util.EnumSet<CoPerm> now = found.coPerms.getOrDefault(who, java.util.EnumSet.allOf(CoPerm.class));
                send(player, "<gold>" + nameOf(who) + " on " + nameOf(found.petId) + ":");
                for (CoPerm cp : CoPerm.values()) {
                    send(player, (now.contains(cp) ? "<green>  yes " : "<red>  no  ") + "<white>" + cp.key() + " <gray>(" + cp.help + ")");
                }
            }
            case "find" -> {
                Pet found = args.length == 2 ? findControlled(player, args[1]) : null;
                if (found == null) {
                    send(player, "<yellow>Usage: /pets find <pet>");
                    return;
                }
                ping(player, found);
            }
            case "share", "guest" -> {
                Pet found = args.length >= 3 ? findControlled(player, args[1]) : null;
                int minutes = 0;
                if (sub.equals("guest")) {
                    minutes = 60;
                    if (args.length == 4) {
                        try {
                            minutes = Math.max(1, Math.min(1440, Integer.parseInt(args[3])));
                        } catch (NumberFormatException ex) {
                            send(player, "<red>The minutes have to be a number (1 to 1440).");
                            return;
                        }
                    }
                }
                if (args.length != (sub.equals("guest") ? 3 : 3) && !(sub.equals("guest") && args.length == 4)) found = null;
                if (found == null || !found.masterId.equals(me)) {
                    send(player, "<yellow>Usage: /pets share <your pet> <player>  (only the main owner can share)");
                    return;
                }
                Player target = Bukkit.getPlayerExact(args[2]);
                if (target == null || target.equals(player) || target.getUniqueId().equals(found.petId)
                        || found.coOwners.contains(target.getUniqueId())) {
                    send(player, "<red>That player can't be added.");
                    return;
                }
                shares.put(target.getUniqueId(), new ShareReq(me, found.petId, System.currentTimeMillis() + timeoutSeconds * 1000L, minutes));
                send(player, "<green>Asked " + target.getName() + " to share " + nameOf(found.petId) + ".");
                send(target, "<gold>" + player.getName() + " wants to share control of " + nameOf(found.petId) + " with you"
                        + (minutes > 0 ? " for " + minutes + " minutes. " : ". ")
                        + "<click:run_command:'/pets accept " + player.getName() + "'><hover:show_text:'Accept'><green>[Accept]</green></hover></click> "
                        + "<click:run_command:'/pets decline " + player.getName() + "'><hover:show_text:'Decline'><red>[Decline]</red></hover></click>");
            }
            case "accept", "decline" -> {
                ShareReq req = shares.get(me);
                Player owner = args.length == 2 ? Bukkit.getPlayerExact(args[1]) : null;
                if (req == null || owner == null || !req.masterId().equals(owner.getUniqueId())) {
                    send(player, "<red>You have no request from that player.");
                    return;
                }
                shares.remove(me);
                Pet p = pets.get(req.petId());
                if (sub.equals("decline") || p == null) {
                    send(player, "<gray>Declined.");
                    send(owner, "<gray>" + player.getName() + " declined.");
                    return;
                }
                p.coOwners.add(me);
                if (req.minutes() > 0) p.guestUntil.put(me, System.currentTimeMillis() + req.minutes() * 60000L);
                else p.guestUntil.remove(me);
                giveRemote(player);
                send(player, "<green>You can now control " + nameOf(p.petId) + " with the Pet Controller. Only " + owner.getName() + " can disown them.");
                send(owner, "<green>" + player.getName() + " now shares control of " + nameOf(p.petId) + ".");
                Player pet = Bukkit.getPlayer(p.petId);
                if (pet != null) send(pet, "<yellow>" + player.getName() + " can now control you too.");
                log("SHARE " + owner.getName() + " -> " + player.getName() + " for " + nameOf(p.petId));
                saveData();
            }
            case "unshare" -> {
                Pet found = args.length == 3 ? findControlled(player, args[1]) : null;
                if (found == null || !found.masterId.equals(me)) {
                    send(player, "<yellow>Usage: /pets unshare <your pet> <player>");
                    return;
                }
                UUID removed = null;
                for (UUID u : found.coOwners) if (nameOf(u).equalsIgnoreCase(args[2])) removed = u;
                if (removed == null) {
                    send(player, "<red>That player isn't a co-owner.");
                    return;
                }
                found.coOwners.remove(removed);
                found.coPerms.remove(removed);
                found.guestUntil.remove(removed);
                send(player, "<green>" + nameOf(removed) + " no longer shares " + nameOf(found.petId) + ".");
                Player gone = Bukkit.getPlayer(removed);
                if (gone != null) {
                    send(gone, "<gray>You no longer share control of " + nameOf(found.petId) + ".");
                    if (controlled(removed).isEmpty()) removeRemotes(gone);
                }
                log("UNSHARE " + player.getName() + " -> " + nameOf(removed) + " for " + nameOf(found.petId));
                saveData();
            }
            default -> {
                List<Pet> online = controlled(me);
                List<Bond> offline = dormantOf(me);
                if (online.isEmpty() && offline.isEmpty()) {
                    send(player, "<gray>You have no pets.");
                    return;
                }
                send(player, "<gold>Your pets:");
                for (Pet p : online) {
                    String n = nameOf(p.petId);
                    String tag = p.masterId.equals(me) ? "" : " <dark_aqua>(shared)";
                    send(player, "<white>" + n + tag + " <gold>Lv" + p.level() + " <gray>(" + status(p) + ") "
                            + "<click:run_command:'/pets bring " + n + "'><hover:show_text:'Teleport " + n + " to you'><green>[Bring]</green></hover></click> "
                            + "<click:run_command:'/pets go " + n + "'><hover:show_text:'Teleport to " + n + "'><aqua>[Go]</aqua></hover></click>");
                }
                for (Bond b : offline) {
                    send(player, "<white>" + b.petName() + " <dark_gray>(offline)");
                }
            }
        }
    }

    private boolean denied(Pet p, Player who, CoPerm perm) {
        if (p.allows(who.getUniqueId(), perm)) return false;
        send(who, "<red>The owner didn't give you that permission (" + perm.key() + ").");
        return true;
    }

    private CoPerm permFor(int slot) {
        return switch (slot) {
            case PetMenu.SLOT_WALK, PetMenu.SLOT_SIT, PetMenu.SLOT_TELEPORT, PetMenu.SLOT_FACE, PetMenu.SLOT_COME,
                 PetMenu.SLOT_FREEWILL, PetMenu.SLOT_STAY, PetMenu.SLOT_HEEL, PetMenu.SLOT_SPEED, PetMenu.SLOT_LEASH_LEN,
                 PetMenu.SLOT_HOME, PetMenu.SLOT_GOHOME, PetMenu.SLOT_REGION, PetMenu.SLOT_AUTOSIT -> CoPerm.MOVE;
            case PetMenu.SLOT_CAGE, PetMenu.SLOT_CAGE_SIZE, PetMenu.SLOT_CAGE_MAT -> CoPerm.CAGE;
            case PetMenu.SLOT_CUFFS, PetMenu.SLOT_CUFF_FX -> CoPerm.CUFFS;
            case PetMenu.SLOT_NOBREAK, PetMenu.SLOT_NOATTACK, PetMenu.SLOT_BLIND -> CoPerm.LOCKS;
            case PetMenu.SLOT_DRESS, PetMenu.SLOT_ROPE, PetMenu.SLOT_BELL, PetMenu.SLOT_MARKER -> CoPerm.LOOKS;
            case PetMenu.SLOT_INVENTORY, PetMenu.SLOT_GIFT, PetMenu.SLOT_TASK -> CoPerm.ITEMS;
            default -> null;
        };
    }

    private static String direction(double dx, double dz) {
        String[] names = {"north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west"};
        double bearing = Math.toDegrees(Math.atan2(dx, -dz));
        return names[(int) Math.floorMod(Math.round(bearing / 45.0), 8L)];
    }

    private void ping(Player owner, Pet p) {
        Player pet = Bukkit.getPlayer(p.petId);
        if (pet == null) {
            send(owner, "<gray>They aren't online.");
            return;
        }
        Location here = owner.getLocation();
        Location there = pet.getLocation();
        if (!here.getWorld().equals(there.getWorld())) {
            send(owner, "<yellow>" + pet.getName() + " is in " + there.getWorld().getName() + " (" + there.getBlockX() + ", "
                    + there.getBlockY() + ", " + there.getBlockZ() + ").");
            return;
        }
        double dx = there.getX() - here.getX();
        double dz = there.getZ() - here.getZ();
        send(owner, "<yellow>" + pet.getName() + " is " + (int) here.distance(there) + " blocks to the " + direction(dx, dz)
                + " (" + there.getBlockX() + ", " + there.getBlockY() + ", " + there.getBlockZ() + ").");
        owner.setCompassTarget(there);
        pings.put(owner.getUniqueId(), new Ping(p.petId, System.currentTimeMillis() + 8000L));
    }

    // ------------------------------------------------------------------ PIN lock

    private static String hashPin(String salt, String pin) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] out = md.digest((salt + ":" + pin).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(out);
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private boolean pinMatches(UUID id, String pin) {
        String stored = pins.get(id);
        if (stored == null) return true;
        String[] parts = stored.split(":", 2);
        return parts.length == 2 && parts[1].equals(hashPin(parts[0], pin));
    }

    private boolean pinGate(Player p) {
        UUID id = p.getUniqueId();
        if (!pins.containsKey(id)) return true;
        Long until = unlockedUntil.get(id);
        if (until != null && until > System.currentTimeMillis()) return true;
        send(p, "<red>Your pets are locked. Unlock with /pets pin unlock <pin>");
        return false;
    }

    private void handlePin(Player player, String[] args) {
        UUID id = player.getUniqueId();
        String what = args.length >= 2 ? args[1].toLowerCase() : "";
        long now = System.currentTimeMillis();
        Long out = pinLockedOut.get(id);
        if (out != null && out > now && (what.equals("unlock") || what.equals("clear"))) {
            send(player, "<red>Too many wrong tries. Wait a few minutes.");
            return;
        }
        switch (what) {
            case "set" -> {
                if (args.length != 3 || !args[2].matches("\\d{4,8}")) {
                    send(player, "<yellow>Usage: /pets pin set <4 to 8 digits>");
                    return;
                }
                if (pins.containsKey(id) && !pinGate(player)) return;
                String salt = java.util.UUID.randomUUID().toString().substring(0, 8);
                pins.put(id, salt + ":" + hashPin(salt, args[2]));
                unlockedUntil.put(id, now + pinUnlockMinutes * 60000L);
                send(player, "<green>PIN set. Your pets lock again " + pinUnlockMinutes + " minutes after you unlock them. "
                        + "<gray>(Commands show in the server's command log, so don't reuse a PIN you care about.)");
                saveData();
            }
            case "unlock", "clear" -> {
                if (args.length != 3 || !pins.containsKey(id)) {
                    send(player, pins.containsKey(id) ? "<yellow>Usage: /pets pin " + what + " <pin>" : "<gray>You have no PIN.");
                    return;
                }
                if (!pinMatches(id, args[2])) {
                    int fails = pinFails.merge(id, 1, Integer::sum);
                    log("PIN FAIL " + player.getName());
                    if (fails >= 5) {
                        pinFails.remove(id);
                        pinLockedOut.put(id, now + 300000L);
                        send(player, "<red>Wrong PIN. Locked out for 5 minutes.");
                    } else {
                        send(player, "<red>Wrong PIN.");
                    }
                    return;
                }
                pinFails.remove(id);
                if (what.equals("clear")) {
                    pins.remove(id);
                    unlockedUntil.remove(id);
                    send(player, "<green>PIN removed.");
                    saveData();
                } else {
                    unlockedUntil.put(id, now + pinUnlockMinutes * 60000L);
                    send(player, "<green>Unlocked for " + pinUnlockMinutes + " minutes.");
                }
            }
            case "lock" -> {
                unlockedUntil.remove(id);
                send(player, "<green>Locked.");
            }
            default -> send(player, "<yellow>Usage: /pets pin set <pin> | unlock <pin> | lock | clear <pin>");
        }
    }

    // ------------------------------------------------------------------ backups

    private File backupDir() {
        File dir = new File(getDataFolder(), "backups");
        dir.mkdirs();
        return dir;
    }

    private String backupNow(boolean flush) {
        try {
            if (flush) saveData();
            if (dataFile == null || !dataFile.exists()) return null;
            String name = "pets-" + java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss")) + ".yml";
            java.nio.file.Files.copy(dataFile.toPath(), new File(backupDir(), name).toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            File[] all = backupDir().listFiles((d, n) -> n.startsWith("pets-") && n.endsWith(".yml"));
            if (all != null && all.length > 20) {
                java.util.Arrays.sort(all);
                for (int i = 0; i < all.length - 20; i++) all[i].delete();
            }
            return name;
        } catch (IOException ex) {
            getLogger().warning("Couldn't back up pets.yml: " + ex.getMessage());
            return null;
        }
    }

    private List<String> backupNames() {
        File[] all = backupDir().listFiles((d, n) -> n.startsWith("pets-") && n.endsWith(".yml"));
        List<String> names = new ArrayList<>();
        if (all != null) {
            java.util.Arrays.sort(all);
            for (int i = all.length - 1; i >= 0; i--) names.add(all[i].getName());
        }
        return names;
    }

    private boolean restoreBackup(String name) {
        if (!name.matches("pets-[0-9_-]+\\.yml")) return false;
        File src = new File(backupDir(), name);
        if (!src.exists()) return false;
        backupNow(true);
        for (Pet p : new ArrayList<>(pets.values())) suspend(p);
        try {
            java.nio.file.Files.copy(src.toPath(), dataFile.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ex) {
            getLogger().warning("Couldn't restore: " + ex.getMessage());
            return false;
        }
        loadData();
        for (Player pl : Bukkit.getOnlinePlayers()) tryActivate(pl);
        log("RESTORE " + name);
        return true;
    }

    private void openGift(Player viewer, Pet p) {
        if (p.giftViewer != null) {
            Player v = Bukkit.getPlayer(p.giftViewer);
            if (v != null && v.getOpenInventory().getTopInventory().getHolder() instanceof GiftBox) {
                send(viewer, "<gray>Someone else has the gift box open right now.");
                return;
            }
        }
        p.giftViewer = viewer.getUniqueId();
        viewer.openInventory(GiftBox.create(p, nameOf(p.petId)).getInventory());
    }

    private void saveGiftBox(GiftBox gb, org.bukkit.entity.HumanEntity who) {
        gb.saved = true;
        Pet p = pets.get(gb.petId);
        ItemStack[] contents = gb.getInventory().getContents();
        if (p == null) {
            if (who instanceof Player pl) {
                for (ItemStack it : contents) {
                    if (it == null) continue;
                    pl.getInventory().addItem(it).values().forEach(left -> pl.getWorld().dropItemNaturally(pl.getLocation(), left));
                }
            }
            return;
        }
        p.gifts.clear();
        for (ItemStack it : contents) if (it != null && !it.getType().isAir()) p.gifts.add(it.clone());
        p.giftViewer = null;
        Player pet = Bukkit.getPlayer(p.petId);
        if (pet != null && !who.getUniqueId().equals(p.petId) && !p.gifts.isEmpty()) {
            send(pet, "<light_purple>A gift is waiting for you. Open it with /gifts.");
        }
        log(who.getName() + " gift box of " + nameOf(p.petId) + ": " + p.gifts.size() + " stacks");
        saveData();
    }

    @EventHandler
    public void onGiftClose(org.bukkit.event.inventory.InventoryCloseEvent e) {
        if (e.getInventory().getHolder() instanceof GiftBox gb && !gb.saved) saveGiftBox(gb, e.getPlayer());
    }

    private void returnGifts(Pet p, Player pet) {
        for (ItemStack it : p.gifts) {
            pet.getInventory().addItem(it).values().forEach(left -> pet.getWorld().dropItemNaturally(pet.getLocation(), left));
        }
        p.gifts.clear();
    }

    @EventHandler
    public void onRespawn(org.bukkit.event.player.PlayerRespawnEvent e) {
        Pet p = pets.get(e.getPlayer().getUniqueId());
        if (p != null && p.home != null && p.home.getWorld() != null) e.setRespawnLocation(p.home);
    }

    private void openAdmin(Player staff, int page) {
        List<AdminMenu.Entry> all = new ArrayList<>();
        for (Pet p : pets.values()) {
            all.add(new AdminMenu.Entry(p.petId, nameOf(p.petId), nameOf(p.masterId), true, status(p) + ", Lv" + p.level()));
        }
        for (Bond b : dormant.values()) {
            all.add(new AdminMenu.Entry(b.petId(), b.petName(), b.masterName(), false, "offline"));
        }
        staff.openInventory(AdminMenu.create(page, all).getInventory());
    }

    @EventHandler
    public void onAdminClick(InventoryClickEvent e) {
        Inventory top = e.getView().getTopInventory();
        if (!(top.getHolder() instanceof AdminMenu am)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player staff) || !staff.hasPermission("playerleash.admin")
                || e.getClickedInventory() != top) return;
        int slot = e.getSlot();
        if (slot == AdminMenu.PREV && am.page > 0) {
            openAdmin(staff, am.page - 1);
        } else if (slot == AdminMenu.NEXT) {
            openAdmin(staff, am.page + 1);
        } else if (slot < AdminMenu.PER_PAGE && slot < am.entries.size()) {
            AdminMenu.Entry en = am.entries.get(slot);
            if (e.isShiftClick()) {
                freeByName(en.petName(), null);
                send(staff, "<green>" + en.petName() + " was released.");
                log("ADMIN RELEASE " + staff.getName() + " -> " + en.petName());
                openAdmin(staff, am.page);
            } else {
                Player target = Bukkit.getPlayer(en.petId());
                if (target == null) {
                    send(staff, "<gray>" + en.petName() + " is offline.");
                } else {
                    staff.closeInventory();
                    staff.teleport(target);
                }
            }
        }
    }

    private void handleCallOwner(Player pet) {
        Pet p = pets.get(pet.getUniqueId());
        if (p == null) {
            send(pet, "<gray>You aren't anyone's pet.");
            return;
        }
        long now = System.currentTimeMillis();
        if (now - p.lastCall < 10000L) {
            send(pet, "<gray>Wait a few seconds before calling again.");
            return;
        }
        p.lastCall = now;
        List<UUID> who = new ArrayList<>(p.coOwners);
        who.add(0, p.masterId);
        for (UUID u : who) {
            Player boss = Bukkit.getPlayer(u);
            if (boss == null) continue;
            send(boss, "<gold>" + pet.getName() + " is calling you. "
                    + "<click:run_command:'/pets go " + pet.getName() + "'><hover:show_text:'Teleport to them'><aqua>[Go to them]</aqua></hover></click> "
                    + "<click:run_command:'/pets bring " + pet.getName() + "'><hover:show_text:'Teleport them to you'><green>[Bring them]</green></hover></click>");
            boss.playSound(boss.getLocation(), org.bukkit.Sound.BLOCK_NOTE_BLOCK_BELL, 1f, 1.5f);
        }
        send(pet, "<gray>You called for your owner.");
        log("CALL " + pet.getName());
    }

    private void handlePetChat(Player sender, String[] args) {
        if (args.length == 0) {
            send(sender, "<yellow>Usage: /pc <message>  (owners can also use /pc <pet> <message>)");
            return;
        }
        List<Pet> groups = new ArrayList<>();
        int start = 0;
        Pet own = pets.get(sender.getUniqueId());
        if (own != null) {
            groups.add(own);
        } else {
            Pet named = args.length >= 2 ? findControlled(sender, args[0]) : null;
            if (named != null) {
                groups.add(named);
                start = 1;
            } else {
                groups.addAll(controlled(sender.getUniqueId()));
            }
        }
        if (groups.isEmpty()) {
            send(sender, "<gray>You have nobody to talk to.");
            return;
        }
        Component line = MM.deserialize("<dark_purple>[Pet chat] <white>" + sender.getName() + "<gray>: ")
                .append(Component.text(String.join(" ", java.util.Arrays.copyOfRange(args, start, args.length))));
        java.util.Set<UUID> heard = new java.util.HashSet<>();
        for (Pet g : groups) {
            heard.add(g.petId);
            heard.add(g.masterId);
            heard.addAll(g.coOwners);
        }
        heard.add(sender.getUniqueId());
        for (UUID u : heard) {
            Player pl = Bukkit.getPlayer(u);
            if (pl != null) pl.sendMessage(line);
        }
    }

    private void giveWand(Player player) {
        for (ItemStack it : player.getInventory().getContents()) {
            if (it != null && it.hasItemMeta() && it.getItemMeta().getPersistentDataContainer().has(wandKey, PersistentDataType.BYTE)) return;
        }
        ItemStack wand = new ItemStack(Material.STICK);
        ItemMeta meta = wand.getItemMeta();
        meta.displayName(MM.deserialize("<!italic><gold>Border Stick"));
        meta.lore(List.of(MM.deserialize("<!italic><gray>Left-click a block: corner 1"),
                MM.deserialize("<!italic><gray>Right-click a block: corner 2")));
        meta.getPersistentDataContainer().set(wandKey, PersistentDataType.BYTE, (byte) 1);
        wand.setItemMeta(meta);
        player.getInventory().addItem(wand).values()
                .forEach(left -> player.getWorld().dropItemNaturally(player.getLocation(), left));
    }

    private void openSettings(Player player) {
        Pet d = defaults.computeIfAbsent(player.getUniqueId(), id -> {
            Pet t = new Pet(id, id);
            t.dressStyle = defaultDressStyle;
            t.dressOn = dressByDefault;
            return t;
        });
        player.openInventory(SettingsMenu.create(player.getUniqueId(), d).getInventory());
    }

    private void notifyControllers(Pet p, String message) {
        Player boss = Bukkit.getPlayer(p.masterId);
        if (boss != null) send(boss, message);
        for (UUID u : p.coOwners) {
            Player co = Bukkit.getPlayer(u);
            if (co != null) send(co, message);
        }
    }

    private void addXp(Pet p, Player pet, int xp) {
        int before = p.level();
        p.xp += xp;
        send(pet, "<gray>+" + xp + " XP");
        if (p.level() > before) {
            send(pet, "<gold>Level up! You are now level " + p.level() + " (" + p.levelTitle() + ").");
            notifyControllers(p, "<gold>" + pet.getName() + " reached level " + p.level() + " (" + p.levelTitle() + ").");
            log("LEVEL " + pet.getName() + " -> " + p.level());
        }
    }

    private void addProgress(Pet p, Player pet, boolean mine, Material material, int amount) {
        if (p.tasks.isEmpty()) return;
        List<Task> finished = new ArrayList<>();
        Task first = null;
        for (Task t : p.tasks) {
            if (t.mine != mine || t.material != material) continue;
            if (first == null) first = t;
            t.progress += amount;
            if (t.done()) finished.add(t);
        }
        if (first == null) return;
        if (finished.isEmpty()) {
            pet.sendActionBar(MM.deserialize("<gold>Task: " + first.title() + " <white>" + first.progress + "/" + first.amount));
            return;
        }
        for (Task t : finished) {
            p.tasks.remove(t);
            send(pet, "<green>Task complete: " + t.title() + ".");
            notifyControllers(p, "<green>" + pet.getName() + " finished the task: " + t.title() + ".");
            log("TASK DONE " + pet.getName() + ": " + t.title());
            addXp(p, pet, 10 + Math.min(t.amount, 64) / 2);
        }
        saveData();
    }

    @EventHandler(ignoreCancelled = true)
    public void onTaskPickup(org.bukkit.event.entity.EntityPickupItemEvent e) {
        if (!(e.getEntity() instanceof Player pl)) return;
        Pet p = pets.get(pl.getUniqueId());
        if (p == null || p.tasks.isEmpty()) return;
        ItemStack st = e.getItem().getItemStack();
        addProgress(p, pl, false, st.getType(), st.getAmount());
    }

    @EventHandler(priority = org.bukkit.event.EventPriority.MONITOR, ignoreCancelled = true)
    public void onTaskBreak(BlockBreakEvent e) {
        Pet p = pets.get(e.getPlayer().getUniqueId());
        if (p == null || p.tasks.isEmpty()) return;
        addProgress(p, e.getPlayer(), true, e.getBlock().getType(), 1);
    }

    @EventHandler
    public void onWand(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        ItemStack it = e.getItem();
        if (it == null || !it.hasItemMeta()
                || !it.getItemMeta().getPersistentDataContainer().has(wandKey, PersistentDataType.BYTE)) return;
        Action a = e.getAction();
        if (e.getClickedBlock() == null || (a != Action.LEFT_CLICK_BLOCK && a != Action.RIGHT_CLICK_BLOCK)) return;
        e.setCancelled(true);
        Player pl = e.getPlayer();
        Location[] sel = selections.computeIfAbsent(pl.getUniqueId(), k -> new Location[2]);
        Location at = e.getClickedBlock().getLocation();
        boolean first = a == Action.LEFT_CLICK_BLOCK;
        sel[first ? 0 : 1] = at;
        send(pl, "<green>Corner " + (first ? 1 : 2) + " set (" + at.getBlockX() + ", " + at.getBlockZ() + ").");
        if (sel[0] != null && sel[1] != null) {
            Region rg = Region.of(sel[0], sel[1]);
            send(pl, rg == null ? "<red>The corners are in different worlds."
                    : "<gray>Border: " + rg.describe() + ". Press Region lock in a pet's menu to use it.");
        }
    }

    private String slotName(int slot) {
        return switch (slot) {
            case PetMenu.SLOT_WALK -> "walk free / leash";
            case PetMenu.SLOT_SIT -> "sit";
            case PetMenu.SLOT_TELEPORT -> "teleport to me";
            case PetMenu.SLOT_FACE -> "face me";
            case PetMenu.SLOT_CAGE -> "cage";
            case PetMenu.SLOT_FREEWILL -> "free will";
            case PetMenu.SLOT_DRESS -> "dress";
            case PetMenu.SLOT_CAGE_SIZE -> "cage size";
            case PetMenu.SLOT_CAGE_MAT -> "cage material";
            case PetMenu.SLOT_NOBREAK -> "no break";
            case PetMenu.SLOT_NOATTACK -> "no attack";
            case PetMenu.SLOT_CUFFS -> "handcuffs";
            case PetMenu.SLOT_INVENTORY -> "view inventory";
            case PetMenu.SLOT_LEASH_LEN -> "leash length";
            case PetMenu.SLOT_SPEED -> "walk speed";
            case PetMenu.SLOT_COME -> "come here";
            case PetMenu.SLOT_CARRY -> "carry";
            case PetMenu.SLOT_CUFF_FX -> "cuff effects";
            case PetMenu.SLOT_STAY -> "stay area";
            case PetMenu.SLOT_HEEL -> "heel";
            case PetMenu.SLOT_BELL -> "bell";
            case PetMenu.SLOT_BLIND -> "blindfold";
            case PetMenu.SLOT_REGION -> "region lock";
            case PetMenu.SLOT_TASK -> "task";
            case PetMenu.SLOT_ROPE -> "rope style";
            case PetMenu.SLOT_AUTOSIT -> "auto-sit";
            case PetMenu.SLOT_MARKER -> "marker";
            case PetMenu.SLOT_PING -> "find";
            case PetMenu.SLOT_ALERT -> "distance alert";
            case PetMenu.SLOT_HOME -> "home bed";
            case PetMenu.SLOT_GOHOME -> "go home";
            case PetMenu.SLOT_GIFT -> "gift box";
            case PetMenu.SLOT_KENNEL -> "kennels";
            case PetMenu.SLOT_LEVEL -> "level";
            default -> "slot " + slot;
        };
    }

    private void handleLeashCommand(Player player, String[] args) {
        if (args.length == 1 && args[0].equalsIgnoreCase("settings")) {
            openSettings(player);
            return;
        }
        if (args.length == 0) {
            send(player, "<yellow>Usage: /leash <player>");
            return;
        }
        String sub = args[0].toLowerCase();
        if ((sub.equals("accept") || sub.equals("decline")) && args.length >= 2) {
            Player master = Bukkit.getPlayerExact(args[1]);
            Request r = requests.get(player.getUniqueId());
            if (master == null || r == null || !r.masterId().equals(master.getUniqueId())
                    || r.expiresAt() < System.currentTimeMillis()) {
                send(player, "<red>No open request from that player.");
                return;
            }
            requests.remove(player.getUniqueId());
            if (sub.equals("accept")) {
                startLeash(master, player);
            } else {
                send(player, "<gray>You declined.");
                send(master, "<red>" + player.getName() + " declined your request.");
            }
            return;
        }
        Player target = Bukkit.getPlayerExact(args[0]);
        if (target == null) {
            send(player, "<red>Player not found.");
            return;
        }
        requestLeash(player, target);
    }

    private void handleUnleashCommand(Player player, String[] args) {
        UUID me = player.getUniqueId();

        // The player is a pet (on the leash now, or waiting for their owner to come online)
        Pet asPet = pets.get(me);
        Bond waiting = dormant.get(me);
        if (asPet != null || waiting != null) {
            if (!allowSelfRelease) {
                String owner = asPet != null ? nameOf(asPet.masterId) : waiting.masterName();
                send(player, "<red>Only " + owner + " can disown you.");
                return;
            }
            if (asPet != null) {
                release(asPet, true);
            } else {
                dormant.remove(me);
                saveData();
                send(player, "<green>You're free.");
            }
            return;
        }

        // Staff can free anyone by name
        if (args.length >= 1 && player.hasPermission("playerleash.admin")) {
            if (freeByName(args[0], null) != 0) {
                send(player, "<gray>Freed " + args[0] + ".");
                return;
            }
        }

        // Owners free their own pets
        List<Pet> mine = petsOf(me);
        List<Bond> waitingMine = dormantOf(me);
        if (mine.isEmpty() && waitingMine.isEmpty()) {
            send(player, "<red>You have no pets.");
            return;
        }
        if (args.length == 0) {
            for (Pet p : mine) release(p, true);
            for (Bond b : waitingMine) {
                dormant.remove(b.petId());
                send(player, "<gray>" + b.petName() + " is no longer your pet.");
            }
            saveData();
            return;
        }
        int result = freeByName(args[0], me);
        if (result == 0) send(player, "<red>That player isn't your pet.");
        else if (result == 2) send(player, "<gray>" + args[0] + " is no longer your pet.");
    }

    // ------------------------------------------------------- leash lifecycle

    private List<Pet> controlled(UUID id) {
        List<Pet> list = new ArrayList<>();
        for (Pet p : pets.values()) if (p.masterId.equals(id) || p.coOwners.contains(id)) list.add(p);
        return list;
    }

    private boolean canControl(Pet p, UUID id) {
        return p.masterId.equals(id) || p.coOwners.contains(id);
    }

    private List<Pet> petsOf(UUID masterId) {
        List<Pet> list = new ArrayList<>();
        for (Pet p : pets.values()) if (p.masterId.equals(masterId)) list.add(p);
        return list;
    }

    private void requestLeash(Player master, Player target) {
        if (!master.hasPermission("playerleash.use")) return;
        if (master.equals(target)) {
            send(master, "<red>You can't do that to yourself.");
            return;
        }
        if (master.hasPermission("playerleash.force") || master.isOp()) {
            startLeash(master, target);
            return;
        }
        requests.put(target.getUniqueId(),
                new Request(master.getUniqueId(), System.currentTimeMillis() + timeoutSeconds * 1000L));
        send(master, "<gray>Asked <white>" + target.getName() + "<gray> if you can leash them.");
        String n = master.getName();
        send(target, "<gold>" + n + " wants to put you on a leash. "
                + "<click:run_command:'/leash accept " + n + "'><hover:show_text:'Accept'><green>[Accept]</green></hover></click> "
                + "<click:run_command:'/leash decline " + n + "'><hover:show_text:'Decline'><red>[Decline]</red></hover></click>");
    }

    private void startLeash(Player master, Player target) {
        if (!master.isOnline() || !target.isOnline()) return;
        if (isPet(master.getUniqueId())) {
            send(master, "<red>You're on a leash yourself.");
            return;
        }
        if (isPet(target.getUniqueId()) || isOwner(target.getUniqueId())) {
            send(master, "<red>That player is already part of a leash.");
            return;
        }
        if (maxPets > 0 && ownedCount(master.getUniqueId()) >= maxPets) {
            send(master, "<red>You already have the maximum number of pets.");
            return;
        }
        if (!master.getWorld().equals(target.getWorld())
                || master.getLocation().distanceSquared(target.getLocation()) > 64) {
            send(master, "<red>You need to be closer to " + target.getName() + ".");
            send(target, "<red>You need to be closer to " + master.getName() + ".");
            return;
        }

        Pet pet = new Pet(master.getUniqueId(), target.getUniqueId());
        try {
            pet.anchor = spawnAnchor(neck(target));
        } catch (Exception ex) {
            send(master, "<red>Couldn't create the leash here.");
            return;
        }
        if (!pet.anchor.setLeashHolder(master)) {
            pet.anchor.remove();
            send(master, "<red>Couldn't attach the leash.");
            return;
        }
        pets.put(target.getUniqueId(), pet);
        anchorIndex.put(pet.anchor.getUniqueId(), target.getUniqueId());
        pet.dressStyle = defaultDressStyle;
        pet.dressOn = dressByDefault;
        Pet starter = defaults.get(master.getUniqueId());
        if (starter != null) pet.copySettingsFrom(starter);
        if (pet.ropeStyle != 0) relink(pet);
        saveData();
        log("LEASH " + master.getName() + " -> " + target.getName());
        giveRemote(master);
        send(master, "<green>" + target.getName() + " is now on your leash. Use the compass (Pet Controller) to command them.");
        send(target, allowSelfRelease
                ? "<yellow>You're on " + master.getName() + "'s leash. Type <white>/unleash<yellow> any time to free yourself."
                : "<yellow>You're on " + master.getName() + "'s leash. Only they can disown you.");
    }

    /** Takes the pet apart (rope, cage, dress, flight lock) without touching the saved records. */
    private void teardown(Pet p) {
        p.leashed = false;
        p.comeUntil = 0;
        Player self = Bukkit.getPlayer(p.petId);
        if (p.carried) {
            p.carried = false;
            Player boss = Bukkit.getPlayer(p.masterId);
            if (boss != null && self != null) boss.removePassenger(self);
        }
        if (self != null && p.blind) self.removePotionEffect(org.bukkit.potion.PotionEffectType.BLINDNESS);
        if (p.markerOn) {
            p.markerOn = false;
            if (self != null) self.setGlowing(false);
        }
        if (p.slowApplied) {
            p.slowApplied = false;
            if (self != null) {
                self.setWalkSpeed(0.2f);
                self.getPersistentDataContainer().remove(slowKey);
            }
        }
        removeAnchor(p);
        if (p.cage != null) {
            p.cage.restore();
            p.cage = null;
        }
        if (p.dress != null) {
            p.dress.remove();
            p.dress = null;
        }
        LeashHitch h = p.hitch;
        p.hitch = null;
        cleanupHitch(h);
        if (p.flightBlocked) {
            p.flightBlocked = false;
            Player pl = Bukkit.getPlayer(p.petId);
            if (pl != null) pl.setAllowFlight(p.hadFlight);
        }
    }

    /** Frees the pet for good. */
    private void release(Pet p, boolean notify) {
        Player gifted = Bukkit.getPlayer(p.petId);
        if (gifted != null && !p.gifts.isEmpty()) returnGifts(p, gifted);
        log("RELEASE " + nameOf(p.masterId) + " -> " + nameOf(p.petId));
        pets.remove(p.petId);
        dormant.remove(p.petId);
        teardown(p);

        Player master = Bukkit.getPlayer(p.masterId);
        Player pet = Bukkit.getPlayer(p.petId);
        if (notify) {
            if (pet != null) send(pet, "<green>You're free.");
            if (master != null && pet != null) send(master, "<gray>" + pet.getName() + " is no longer your pet.");
        }
        if (master != null && petsOf(p.masterId).isEmpty()) {
            removeRemotes(master);
        }
        saveData();
    }

    /** One of the two players went offline: take the leash apart but remember the pet. */
    private void suspend(Pet p) {
        Bond bond = snapshot(p);
        log("PAUSED " + nameOf(p.masterId) + " -> " + nameOf(p.petId));
        pets.remove(p.petId);
        teardown(p);
        dormant.put(p.petId, bond);
        Player master = Bukkit.getPlayer(p.masterId);
        if (master != null && petsOf(p.masterId).isEmpty()) {
            removeRemotes(master);
        }
        saveData();
    }

    private Chicken spawnAnchor(Location loc) {
        return loc.getWorld().spawn(loc, Chicken.class, c -> {
            c.setInvisible(true);
            c.setSilent(true);
            c.setInvulnerable(true);
            c.setAI(false);
            c.setGravity(false);
            c.setCollidable(false);
            c.setPersistent(false);
            c.setBaby();
            c.setAgeLock(true);
            c.getPersistentDataContainer().set(anchorKey, PersistentDataType.BYTE, (byte) 1);
        });
    }

    private void removeAnchor(Pet p) {
        if (p.anchor == null) return;
        anchorIndex.remove(p.anchor.getUniqueId());
        try {
            p.anchor.setLeashHolder(null);
        } catch (Exception ignored) {
            // already gone
        }
        p.anchor.remove();
        p.anchor = null;
    }

    private Location neck(Player pet) {
        return pet.getLocation().add(0, anchorHeight, 0);
    }

    private void ensureAnchor(Pet p, Player pet) {
        if (p.anchor != null && p.anchor.isValid()) return;
        if (p.anchor != null) anchorIndex.remove(p.anchor.getUniqueId());
        p.anchor = spawnAnchor(neck(pet));
        anchorIndex.put(p.anchor.getUniqueId(), p.petId);
    }

    /** Puts the rope back on the master (or fence knot), pulling the pet close first if needed. */
    private void relink(Pet p) {
        if (!pets.containsKey(p.petId) || !p.leashed) return;
        Player master = Bukkit.getPlayer(p.masterId);
        Player pet = Bukkit.getPlayer(p.petId);
        if (master == null || pet == null) return;

        if (p.hitch != null && !p.hitch.isValid()) p.hitch = null;
        Entity holder = p.hitch != null ? p.hitch : master;
        Location hl = holder.getLocation();

        if (!pet.getWorld().equals(hl.getWorld()) || pet.getLocation().distanceSquared(hl) > 64) {
            pet.teleport(hl);
        }
        ensureAnchor(p, pet);
        p.anchor.teleport(neck(pet));
        p.anchor.setLeashHolder(p.ropeStyle == 0 ? holder : null);
    }

    /** free = true takes the rope off completely: no pull, no distance limit. */
    private void setFree(Pet p, boolean free) {
        if (free) {
            p.leashed = false;
            removeAnchor(p);
            LeashHitch h = p.hitch;
            p.hitch = null;
            cleanupHitch(h);
        } else {
            p.leashed = true;
            relink(p);
        }
    }

    /** Free will: the pet can do anything, but is still owned (the leash ownership and remote stay). */
    private void setFreeWill(Pet p, boolean on) {
        p.freeWill = on;
        if (on) {
            p.sitting = false;
            setFree(p, true);
        } else if (p.cage != null) {
            p.wasLeashed = true; // the leash comes back when the cage opens
        } else {
            setFree(p, false);
        }
    }

    private void cleanupHitch(LeashHitch h) {
        if (h == null || !h.isValid()) return;
        for (Pet q : pets.values()) if (h.equals(q.hitch)) return;
        for (Entity en : h.getNearbyEntities(12, 12, 12)) {
            if (en instanceof Mob m && m.isLeashed() && h.equals(m.getLeashHolder())) return;
        }
        h.remove();
    }

    // ------------------------------------------------------------------- tick

    private void tick() {
        long now = System.currentTimeMillis();
        requests.values().removeIf(r -> r.expiresAt() < now);
        shares.values().removeIf(r -> r.expiresAt() < now);
        transfers.values().removeIf(r -> r.expiresAt() < now);
        if (tickCount % 20 == 0) {
            for (Pet gp : new ArrayList<>(pets.values())) {
                for (Map.Entry<UUID, Long> g : new ArrayList<>(gp.guestUntil.entrySet())) {
                    if (g.getValue() > now) continue;
                    gp.guestUntil.remove(g.getKey());
                    gp.coOwners.remove(g.getKey());
                    gp.coPerms.remove(g.getKey());
                    Player gone = Bukkit.getPlayer(g.getKey());
                    if (gone != null) {
                        send(gone, "<gray>Your guest pass for " + nameOf(gp.petId) + " ended.");
                        if (controlled(g.getKey()).isEmpty()) removeRemotes(gone);
                    }
                    notifyControllers(gp, "<gray>" + nameOf(g.getKey()) + "'s guest pass for " + nameOf(gp.petId) + " ended.");
                    saveData();
                }
            }
        }
        if (!pings.isEmpty() && tickCount % 4 == 0) {
            for (Map.Entry<UUID, Ping> en : new ArrayList<>(pings.entrySet())) {
                Player owner = Bukkit.getPlayer(en.getKey());
                Player target = Bukkit.getPlayer(en.getValue().petId());
                if (owner == null || target == null || en.getValue().until() < now) {
                    pings.remove(en.getKey());
                    if (owner != null) owner.setCompassTarget(owner.getWorld().getSpawnLocation());
                    continue;
                }
                if (!owner.getWorld().equals(target.getWorld())) continue;
                owner.setCompassTarget(target.getLocation());
                Location from = owner.getLocation().add(0, 1.0, 0);
                Vector dir = target.getLocation().add(0, 1.0, 0).toVector().subtract(from.toVector());
                double len = dir.length();
                if (len < 1) continue;
                dir.normalize();
                for (double d = 1.5; d <= Math.min(len, 9); d += 0.6) {
                    owner.spawnParticle(org.bukkit.Particle.DUST, from.clone().add(dir.clone().multiply(d)), 1, 0, 0, 0, 0,
                            new org.bukkit.Particle.DustOptions(org.bukkit.Color.YELLOW, 1.2f));
                }
            }
        }
        tickCount++;

        for (Pet p : new ArrayList<>(pets.values())) {
            Player pet = Bukkit.getPlayer(p.petId);
            Player master = Bukkit.getPlayer(p.masterId);
            if (pet == null || master == null) {
                suspend(p);
                continue;
            }

            if (tickCount % 10 == 0) refreshInventoryView(p, master, pet);
            refreshOutfit(p);
            if (p.dress != null) p.dress.update(pet);

            // No flying while on the leash (creative flight, /fly, elytra).
            boolean noFly = blockFlying && p.leashed
                    && pet.getGameMode() != GameMode.CREATIVE && pet.getGameMode() != GameMode.SPECTATOR;
            if (noFly) {
                if (!p.flightBlocked) {
                    p.flightBlocked = true;
                    p.hadFlight = pet.getAllowFlight();
                }
                if (pet.getAllowFlight() || pet.isFlying()) {
                    pet.setFlying(false);
                    pet.setAllowFlight(false);
                }
                if (pet.isGliding()) pet.setGliding(false);
            } else if (p.flightBlocked) {
                p.flightBlocked = false;
                pet.setAllowFlight(p.hadFlight);
            }

            // Walk speed.
            if (p.speedLevel > 0) {
                float want = Pet.SPEEDS[p.speedLevel];
                if (Math.abs(pet.getWalkSpeed() - want) > 0.001f) pet.setWalkSpeed(want);
                if (!p.slowApplied) {
                    p.slowApplied = true;
                    pet.getPersistentDataContainer().set(slowKey, PersistentDataType.BYTE, (byte) 1);
                }
            } else if (p.slowApplied) {
                p.slowApplied = false;
                pet.setWalkSpeed(0.2f);
                pet.getPersistentDataContainer().remove(slowKey);
            }

            // Blindfold: keep the dark screen on.
            if (p.blind && !pet.hasPotionEffect(org.bukkit.potion.PotionEffectType.BLINDNESS)) {
                pet.addPotionEffect(new org.bukkit.potion.PotionEffect(org.bukkit.potion.PotionEffectType.BLINDNESS,
                        org.bukkit.potion.PotionEffect.INFINITE_DURATION, 0, false, false, false));
            }

            // Carrying: the pet rides on the owner.
            if (p.carried) {
                if (p.cage != null || p.freeWill) {
                    p.carried = false;
                    master.removePassenger(pet);
                } else if (!master.getPassengers().contains(pet) && !master.addPassenger(pet)) {
                    p.carried = false;
                }
            }

            // Marker, distance alert and auto-sit.
            if (p.marker && !p.markerOn) {
                pet.setGlowing(true);
                p.markerOn = true;
            } else if (!p.marker && p.markerOn) {
                pet.setGlowing(false);
                p.markerOn = false;
            }
            if (p.alertIdx > 0 && tickCount % 20 == 0 && pet.getWorld().equals(master.getWorld())) {
                double far = pet.getLocation().distance(master.getLocation());
                int limit = Pet.ALERT_DIST[p.alertIdx];
                if (far > limit && !p.alerted) {
                    p.alerted = true;
                    notifyControllers(p, "<red>" + pet.getName() + " is " + (int) far + " blocks away.");
                } else if (far <= limit - 5) {
                    p.alerted = false;
                }
            }
            if (p.sitting) p.lastMoveTick = tickCount;
            if (p.autoSitIdx > 0 && !p.sitting && p.cage == null && !p.carried && !pet.isInsideVehicle()
                    && tickCount - p.lastMoveTick >= Pet.AUTOSIT_SECS[p.autoSitIdx] * 20L) {
                p.sitting = true;
                send(pet, "<gray>You sat down after standing still.");
            }

            // Task progress on the action bar.
            if (!p.tasks.isEmpty() && tickCount % 20 == 0) {
                Task shown = p.tasks.get((int) ((tickCount / 20) % p.tasks.size()));
                pet.sendActionBar(MM.deserialize("<gold>Task: " + shown.title() + " <white>" + shown.progress + "/" + shown.amount
                        + (p.tasks.size() > 1 ? " <gray>(+" + (p.tasks.size() - 1) + " more)" : "")));
            }

            // Border: bring them back inside.
            if (p.regionOn && p.region != null && !p.carried && !p.region.contains(pet.getLocation())) {
                teleportInternal(pet, p.region.clamp(pet.getLocation()));
            }

            // Caged: pull them back to the middle if they somehow get outside.
            if (p.cage != null && !p.cage.inside(pet.getLocation())) {
                Location c = p.cage.center();
                c.setYaw(pet.getLocation().getYaw());
                c.setPitch(pet.getLocation().getPitch());
                teleportInternal(pet, c);
            }

            // Come here: walk to the owner at a normal pace.
            Player goal = p.comeTarget == null ? null : Bukkit.getPlayer(p.comeTarget);
            if (goal == null) goal = master;
            if (p.comeUntil > now) {
                if (p.cage != null || p.freeWill || p.carried || pet.isInsideVehicle()) {
                    p.comeUntil = 0;
                } else if (!pet.getWorld().equals(goal.getWorld())) {
                    pet.teleport(goal);
                    p.comeUntil = 0;
                } else {
                    Location here = pet.getLocation();
                    Vector dir = goal.getLocation().toVector().subtract(here.toVector());
                    double dy = dir.getY();
                    dir.setY(0);
                    double flat = dir.length();
                    if (flat < 2.0) {
                        p.comeUntil = 0;
                    } else {
                        Vector v = dir.multiply(0.22 / flat);
                        double vy = pet.getVelocity().getY();
                        if (pet.isOnGround() && dy > 0.6) vy = 0.42;
                        v.setY(vy);
                        pet.setVelocity(v);
                        p.sitting = false;
                    }
                }
            }

            // Heel and stay area (only while there is no rope).
            boolean idle = p.cage == null && !p.freeWill && !p.carried && !p.sitting
                    && p.comeUntil <= now && !pet.isInsideVehicle();
            if (idle && !p.leashed && p.heel) {
                if (!pet.getWorld().equals(master.getWorld())) {
                    pet.teleport(master);
                } else {
                    double d = pet.getLocation().distance(master.getLocation());
                    if (d > 30) {
                        pet.teleport(master);
                    } else {
                        if (d > 5.0) p.heelMoving = true;
                        if (d < 3.0) p.heelMoving = false;
                        if (p.heelMoving) walkToward(pet, master.getLocation(), 0.22);
                    }
                }
            }
            if (idle && !p.leashed && p.stay && p.stayLoc != null && pet.getWorld().equals(p.stayLoc.getWorld())) {
                double dx = pet.getLocation().getX() - p.stayLoc.getX();
                double dz = pet.getLocation().getZ() - p.stayLoc.getZ();
                double flat = Math.sqrt(dx * dx + dz * dz);
                int radius = Pet.STAY_RADII[p.stayRadiusIdx];
                if (flat > radius + 8) {
                    pet.teleport(p.stayLoc);
                } else if (flat > radius) {
                    walkToward(pet, p.stayLoc, 0.25);
                }
            }

            // Walking free: no rope, no pull, no distance limit.
            if (!p.leashed) continue;

            ensureAnchor(p, pet);
            p.anchor.teleport(neck(pet));

            if (p.hitch != null && !p.hitch.isValid()) p.hitch = null;
            if (p.ropeStyle == 0 && !p.anchor.isLeashed()) relink(p);
            if (p.ropeStyle != 0) drawRope(p, master, pet);

            Location target = (p.hitch != null ? p.hitch : master).getLocation();
            if (!pet.getWorld().equals(target.getWorld())) {
                pet.teleport(target);
                continue;
            }
            double dist = pet.getLocation().distance(target);
            double pullDist = Pet.LEASH_LENGTHS[p.leashLevel] < 0 ? pullStart : Pet.LEASH_LENGTHS[p.leashLevel];
            if (dist > Math.max(tetherDistance, pullDist + 10)) {
                pet.teleport(target);
                continue;
            }
            if (!p.sitting && p.comeUntil <= now && !pet.isInsideVehicle() && dist > pullDist) {
                // Pull sideways only. Up and down is left to gravity, so a pet can never be dragged into the air.
                Vector dir = target.toVector().subtract(pet.getLocation().toVector());
                dir.setY(0);
                double flat = dir.length();
                if (flat > 0.01) {
                    double speed = Math.min(maxPullSpeed, 0.1 + (dist - pullDist) * 0.12);
                    Vector v = dir.multiply(speed / flat);
                    double vy = pet.getVelocity().getY();
                    // Hop up a step only from the ground, when the owner is clearly higher up.
                    if (pet.isOnGround() && target.getY() - pet.getLocation().getY() > 0.6) vy = 0.42;
                    v.setY(vy);
                    pet.setVelocity(v);
                }
            }
        }
    }

    /** Draws the particle rope for the non-vanilla styles. */
    private void drawRope(Pet p, Player master, Player pet) {
        if (tickCount % 2 != 0) return;
        Location a = p.hitch != null && p.hitch.isValid() ? p.hitch.getLocation().add(0, 0.3, 0) : master.getLocation().add(0, 1.0, 0);
        Location b = neck(pet);
        if (a.getWorld() == null || !a.getWorld().equals(b.getWorld())) return;
        double len = a.distance(b);
        if (len < 0.3) return;
        int n = Math.max(2, (int) (len / 0.3));
        Vector step = b.toVector().subtract(a.toVector()).multiply(1.0 / n);
        for (int i = 0; i <= n; i++) {
            Location l = a.clone().add(step.clone().multiply(i));
            l.add(0, -0.25 * Math.sin(Math.PI * i / n) * Math.min(1.0, len / 4.0), 0);
            switch (p.ropeStyle) {
                case 8 -> {
                    if (i % 3 == 0) l.getWorld().spawnParticle(org.bukkit.Particle.HEART, l, 1, 0, 0, 0, 0);
                }
                case 9 -> {
                    if (i % 2 == 0) l.getWorld().spawnParticle(org.bukkit.Particle.END_ROD, l, 1, 0, 0, 0, 0);
                }
                default -> {
                    org.bukkit.Color c;
                    if (p.ropeStyle == 7) {
                        int rgb = java.awt.Color.HSBtoRGB(((i * 0.05f) + tickCount * 0.01f) % 1f, 0.8f, 1f);
                        c = org.bukkit.Color.fromRGB(rgb & 0xFFFFFF);
                    } else {
                        int[] palette = {0, 0xFF69B4, 0xE02020, 0x3060F0, 0x9040D0, 0xF0C020, 0x30C040};
                        c = org.bukkit.Color.fromRGB(palette[p.ropeStyle]);
                    }
                    l.getWorld().spawnParticle(org.bukkit.Particle.DUST, l, 1, 0, 0, 0, 0, new org.bukkit.Particle.DustOptions(c, 1.1f));
                }
            }
        }
    }

    /** Walks the player toward a spot at about walking pace (sideways only, hops up steps). */
    private void walkToward(Player pet, Location to, double speed) {
        Vector dir = to.toVector().subtract(pet.getLocation().toVector());
        double dy = dir.getY();
        dir.setY(0);
        double flat = dir.length();
        if (flat < 0.01) return;
        Vector v = dir.multiply(speed / flat);
        double vy = pet.getVelocity().getY();
        if (pet.isOnGround() && dy > 0.6) vy = 0.42;
        v.setY(vy);
        pet.setVelocity(v);
    }

    // ---------------------------------------------------------------- remote

    private boolean isRemote(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return false;
        return item.getItemMeta().getPersistentDataContainer().has(remoteKey, PersistentDataType.BYTE);
    }

    private void giveRemote(Player master) {
        for (ItemStack it : master.getInventory().getContents()) if (isRemote(it)) return;
        ItemStack remote = new ItemStack(Material.COMPASS);
        ItemMeta meta = remote.getItemMeta();
        meta.displayName(MM.deserialize("<!italic><light_purple>Pet Controller"));
        meta.lore(List.of(MM.deserialize("<!italic><gray>Right-click to command your pets")));
        meta.getPersistentDataContainer().set(remoteKey, PersistentDataType.BYTE, (byte) 1);
        remote.setItemMeta(meta);
        master.getInventory().addItem(remote).values()
                .forEach(left -> master.getWorld().dropItemNaturally(master.getLocation(), left));
    }

    private void removeRemotes(Player master) {
        Inventory inv = master.getInventory();
        for (int i = 0; i < inv.getSize(); i++) {
            if (isRemote(inv.getItem(i))) inv.setItem(i, null);
        }
    }

    private void openRemote(Player master) {
        if (!pinGate(master)) return;
        List<Pet> mine = controlled(master.getUniqueId());
        if (mine.isEmpty()) {
            send(master, "<red>You have no pets.");
            return;
        }
        if (mine.size() == 1) openControl(master, mine.get(0));
        else master.openInventory(PetMenu.select(master, mine).getInventory());
    }

    private void openControl(Player master, Pet p) {
        Player pet = Bukkit.getPlayer(p.petId);
        if (pet == null) return;
        master.openInventory(PetMenu.control(master, pet, p, new ArrayList<>(kennels.getOrDefault(master.getUniqueId(), Map.of()).keySet())).getInventory());
    }

    // ---------------------------------------------------------------- events

    @EventHandler
    public void onInteractEntity(PlayerInteractEntityEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        Entity clicked = e.getRightClicked();
        Player player = e.getPlayer();

        if (isAnchor(clicked)) {
            e.setCancelled(true);
            return;
        }

        if (clicked instanceof LeashHitch h) {
            boolean ours = false;
            for (Pet p : new ArrayList<>(pets.values())) {
                if (h.equals(p.hitch)) {
                    ours = true;
                    if (p.masterId.equals(player.getUniqueId())) {
                        p.hitch = null;
                        relink(p);
                    }
                }
            }
            if (ours) {
                e.setCancelled(true);
                cleanupHitch(h);
            }
            return;
        }

        if (clicked instanceof Player target
                && player.getInventory().getItemInMainHand().getType() == Material.LEAD) {
            e.setCancelled(true);
            requestLeash(player, target);
        }
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        Action a = e.getAction();
        Player player = e.getPlayer();

        if (a == Action.RIGHT_CLICK_BLOCK && e.getClickedBlock() != null
                && Tag.FENCES.isTagged(e.getClickedBlock().getType())) {
            Block fence = e.getClickedBlock();
            boolean hitched = false;
            for (Pet p : petsOf(player.getUniqueId())) {
                if (!p.leashed || p.hitch != null || p.anchor == null) continue;
                Player pet = Bukkit.getPlayer(p.petId);
                if (pet == null || !pet.getWorld().equals(fence.getWorld())) continue;
                if (pet.getLocation().distanceSquared(fence.getLocation().add(0.5, 0.5, 0.5)) > 64) {
                    send(player, "<red>" + pet.getName() + " is too far from that fence.");
                    continue;
                }
                p.hitch = getOrCreateHitch(fence);
                p.anchor.setLeashHolder(p.hitch);
                hitched = true;
            }
            if (hitched) {
                e.setCancelled(true);
                return;
            }
        }

        if ((a == Action.RIGHT_CLICK_AIR || a == Action.RIGHT_CLICK_BLOCK) && isRemote(e.getItem())) {
            e.setCancelled(true);
            openRemote(player);
        }
    }

    private LeashHitch getOrCreateHitch(Block b) {
        Location center = b.getLocation().add(0.5, 0.5, 0.5);
        for (Entity en : b.getWorld().getNearbyEntities(center, 0.6, 0.6, 0.6)) {
            if (en instanceof LeashHitch h) return h;
        }
        return b.getWorld().spawn(b.getLocation(), LeashHitch.class);
    }

    private boolean isAnchor(Entity en) {
        return anchorIndex.containsKey(en.getUniqueId())
                || en.getPersistentDataContainer().has(anchorKey, PersistentDataType.BYTE);
    }

    @EventHandler
    public void onUnleash(EntityUnleashEvent e) {
        if (isAnchor(e.getEntity())) e.setDropLeash(false); // the tick loop re-links when needed
    }

    @EventHandler
    public void onPlayerLeash(PlayerLeashEntityEvent e) {
        if (isAnchor(e.getEntity())) e.setCancelled(true);
    }

    @EventHandler
    public void onPlayerUnleash(PlayerUnleashEntityEvent e) {
        if (isAnchor(e.getEntity())) e.setCancelled(true);
    }

    @EventHandler
    public void onDamage(EntityDamageEvent e) {
        if (isAnchor(e.getEntity())) e.setCancelled(true);
    }

    @EventHandler
    public void onMove(PlayerMoveEvent e) {
        Pet p = pets.get(e.getPlayer().getUniqueId());
        if (p == null) return;
        Location from = e.getFrom();
        Location to = e.getTo();
        if (to == null) return;
        if (from.getX() != to.getX() || from.getZ() != to.getZ()) p.lastMoveTick = tickCount;
        if (p.bell && !p.sitting && tickCount - p.lastBellTick >= 8
                && (from.getX() != to.getX() || from.getZ() != to.getZ())) {
            p.lastBellTick = tickCount;
            to.getWorld().playSound(to, org.bukkit.Sound.BLOCK_NOTE_BLOCK_CHIME, 0.6f, 1.5f + (float) Math.random() * 0.5f);
        }
        if (p.regionOn && p.region != null && !p.region.contains(to) && p.region.contains(from)) {
            Location back = from.clone();
            back.setYaw(to.getYaw());
            back.setPitch(to.getPitch());
            e.setTo(back);
            return;
        }
        if (!p.sitting) return;
        boolean slid = from.getX() != to.getX() || from.getZ() != to.getZ();
        boolean jumped = to.getY() > from.getY();
        if (slid || jumped) {
            // Hold them in place sideways and stop jumping, but let gravity still work
            // (freezing the height made pets hover in the air).
            Location stay = to.clone();
            stay.setX(from.getX());
            stay.setZ(from.getZ());
            if (jumped) stay.setY(from.getY());
            e.setTo(stay);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        if (e.getPlayer().getOpenInventory().getTopInventory().getHolder() instanceof GiftBox gb && !gb.saved) {
            saveGiftBox(gb, e.getPlayer());
        }
        UUID id = e.getPlayer().getUniqueId();
        requests.remove(id);
        unlockedUntil.remove(id);
        pings.remove(id);
        // They stay owned: the leash is taken apart now and put back when both are online again.
        Pet asPet = pets.get(id);
        if (asPet != null) suspend(asPet);
        for (Pet p : petsOf(id)) suspend(p);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player joined = e.getPlayer();
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (!joined.isOnline()) return;
            tryActivate(joined);
            Pet mine = pets.get(joined.getUniqueId());
            if (joined.getPersistentDataContainer().has(slowKey, PersistentDataType.BYTE) && (mine == null || !mine.slowApplied)) {
                joined.setWalkSpeed(0.2f);
                joined.getPersistentDataContainer().remove(slowKey);
            }
        }, 20L);
    }

    @EventHandler
    public void onDrop(PlayerDropItemEvent e) {
        if (isRemote(e.getItemDrop().getItemStack()) || restrained(e.getPlayer())) e.setCancelled(true);
    }

    // ------------------------------------------------------- cuffs and carrying

    /** True while the player is cuffed and the cuff effects are on. */
    private boolean restrained(Player player) {
        Pet p = pets.get(player.getUniqueId());
        return p != null && p.cuffed && p.cuffEffects;
    }

    @EventHandler
    public void onCuffInteract(PlayerInteractEvent e) {
        if (restrained(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler
    public void onCuffInteractEntity(PlayerInteractEntityEvent e) {
        if (restrained(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler
    public void onCuffSwap(org.bukkit.event.player.PlayerSwapHandItemsEvent e) {
        if (restrained(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler
    public void onCuffConsume(org.bukkit.event.player.PlayerItemConsumeEvent e) {
        if (restrained(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler
    public void onCuffOpen(org.bukkit.event.inventory.InventoryOpenEvent e) {
        if (e.getPlayer() instanceof Player pl && restrained(pl)) e.setCancelled(true);
    }

    @EventHandler
    public void onCuffClick(InventoryClickEvent e) {
        if (e.getWhoClicked() instanceof Player pl && restrained(pl)) e.setCancelled(true);
    }

    @EventHandler
    public void onDismount(org.bukkit.event.entity.EntityDismountEvent e) {
        Pet p = pets.get(e.getEntity().getUniqueId());
        if (p != null && p.carried && e.isCancellable()) e.setCancelled(true);
    }

    // ------------------------------------------------------------- saved pets

    private boolean isPet(UUID id) {
        return pets.containsKey(id) || dormant.containsKey(id);
    }

    private boolean isOwner(UUID id) {
        return !petsOf(id).isEmpty() || !dormantOf(id).isEmpty();
    }

    private int ownedCount(UUID masterId) {
        return petsOf(masterId).size() + dormantOf(masterId).size();
    }

    private List<Bond> dormantOf(UUID masterId) {
        List<Bond> list = new ArrayList<>();
        for (Bond b : dormant.values()) if (b.masterId().equals(masterId)) list.add(b);
        return list;
    }

    private String nameOf(UUID id) {
        Player online = Bukkit.getPlayer(id);
        if (online != null) return online.getName();
        String name = Bukkit.getOfflinePlayer(id).getName();
        return name != null ? name : "unknown";
    }

    private Bond snapshot(Pet p) {
        org.bukkit.configuration.MemoryConfiguration st = new org.bukkit.configuration.MemoryConfiguration();
        p.save(st);
        return new Bond(p.masterId, p.petId, nameOf(p.petId), nameOf(p.masterId), st);
    }

    private void loadData() {
        dataFile = new File(getDataFolder(), "pets.yml");
        dormant.clear();
        defaults.clear();
        if (!dataFile.exists()) return;
        YamlConfiguration cfg = YamlConfiguration.loadConfiguration(dataFile);
        ConfigurationSection def = cfg.getConfigurationSection("defaults");
        if (def != null) {
            for (String key : def.getKeys(false)) {
                try {
                    UUID id = UUID.fromString(key);
                    ConfigurationSection d = def.getConfigurationSection(key);
                    if (d == null) continue;
                    Pet t = new Pet(id, id);
                    t.load(d);
                    defaults.put(id, t);
                } catch (IllegalArgumentException ex) {
                    getLogger().warning("Skipping a bad default in pets.yml: " + key);
                }
            }
        }
        pins.clear();
        ConfigurationSection pn = cfg.getConfigurationSection("pins");
        if (pn != null) {
            for (String k : pn.getKeys(false)) {
                try {
                    pins.put(UUID.fromString(k), pn.getString(k, ""));
                } catch (IllegalArgumentException ignored) { }
            }
        }
        kennels.clear();
        ConfigurationSection ken = cfg.getConfigurationSection("kennels");
        if (ken != null) {
            for (String owner : ken.getKeys(false)) {
                try {
                    UUID oid = UUID.fromString(owner);
                    ConfigurationSection mine = ken.getConfigurationSection(owner);
                    if (mine == null) continue;
                    Map<String, Location> map = new LinkedHashMap<>();
                    for (String name : mine.getKeys(false)) {
                        ConfigurationSection k = mine.getConfigurationSection(name);
                        org.bukkit.World w = k == null ? null : Bukkit.getWorld(UUID.fromString(k.getString("world", "")));
                        if (w != null) {
                            map.put(name, new Location(w, k.getDouble("x"), k.getDouble("y"), k.getDouble("z"),
                                    (float) k.getDouble("yaw"), 0f));
                        }
                    }
                    kennels.put(oid, map);
                } catch (IllegalArgumentException ex) {
                    getLogger().warning("Skipping bad kennels in pets.yml: " + owner);
                }
            }
        }
        ConfigurationSection sec = cfg.getConfigurationSection("bonds");
        if (sec == null) return;
        for (String key : sec.getKeys(false)) {
            try {
                ConfigurationSection b = sec.getConfigurationSection(key);
                if (b == null) continue;
                UUID petId = UUID.fromString(key);
                UUID masterId = UUID.fromString(b.getString("master", ""));
                dormant.put(petId, new Bond(masterId, petId,
                        b.getString("pet-name", "unknown"), b.getString("master-name", "unknown"), b));
            } catch (IllegalArgumentException ex) {
                getLogger().warning("Skipping a bad entry in pets.yml: " + key);
            }
        }
    }

    private void saveData() {
        if (dataFile == null) return;
        YamlConfiguration cfg = new YamlConfiguration();
        for (Pet p : pets.values()) writeBond(cfg, snapshot(p));
        for (Bond b : dormant.values()) writeBond(cfg, b);
        for (Map.Entry<UUID, Pet> en : defaults.entrySet()) {
            en.getValue().save(cfg.createSection("defaults." + en.getKey()));
        }
        for (Map.Entry<UUID, String> en : pins.entrySet()) cfg.set("pins." + en.getKey(), en.getValue());
        for (Map.Entry<UUID, Map<String, Location>> en : kennels.entrySet()) {
            for (Map.Entry<String, Location> k : en.getValue().entrySet()) {
                Location l = k.getValue();
                if (l.getWorld() == null) continue;
                String base = "kennels." + en.getKey() + "." + k.getKey() + ".";
                cfg.set(base + "world", l.getWorld().getUID().toString());
                cfg.set(base + "x", l.getX());
                cfg.set(base + "y", l.getY());
                cfg.set(base + "z", l.getZ());
                cfg.set(base + "yaw", (double) l.getYaw());
            }
        }
        try {
            getDataFolder().mkdirs();
            cfg.save(dataFile);
        } catch (IOException ex) {
            getLogger().warning("Couldn't save pets.yml: " + ex.getMessage());
        }
    }

    private void writeBond(YamlConfiguration cfg, Bond b) {
        String base = "bonds." + b.petId() + ".";
        for (Map.Entry<String, Object> en : b.state().getValues(true).entrySet()) {
            if (en.getValue() instanceof ConfigurationSection) continue;
            cfg.set(base + en.getKey(), en.getValue());
        }
        cfg.set(base + "master", b.masterId().toString());
        cfg.set(base + "pet-name", b.petName());
        cfg.set(base + "master-name", b.masterName());
    }

    /** When a saved pet and their owner are both online, put the leash back on. */
    private void tryActivate(Player joined) {
        for (Bond b : new ArrayList<>(dormant.values())) {
            if (!b.masterId().equals(joined.getUniqueId()) && !b.petId().equals(joined.getUniqueId())) continue;
            Player master = Bukkit.getPlayer(b.masterId());
            Player pet = Bukkit.getPlayer(b.petId());
            if (master == null || pet == null) continue;
            activate(b, master, pet);
        }
    }

    private void activate(Bond b, Player master, Player target) {
        dormant.remove(b.petId());
        if (pets.containsKey(b.petId())) return;
        Pet pet = new Pet(b.masterId(), b.petId());
        pet.load(b.state());
        pets.put(b.petId(), pet);
        if (pet.leashed) relink(pet);
        giveRemote(master);
        send(master, "<green>" + target.getName() + " is on your leash again.");
        send(target, "<yellow>You're back on " + master.getName() + "'s leash.");
        log("ACTIVE " + master.getName() + " -> " + target.getName());
        saveData();
    }

    /** 0 = nobody found, 1 = freed a pet who is online, 2 = freed a saved pet who was waiting. */
    private int freeByName(String name, UUID ownerOnly) {
        for (Pet p : new ArrayList<>(pets.values())) {
            if (!nameOf(p.petId).equalsIgnoreCase(name)) continue;
            if (ownerOnly != null && !p.masterId.equals(ownerOnly)) continue;
            release(p, true);
            return 1;
        }
        for (Bond b : new ArrayList<>(dormant.values())) {
            if (!b.petName().equalsIgnoreCase(name)) continue;
            if (ownerOnly != null && !b.masterId().equals(ownerOnly)) continue;
            dormant.remove(b.petId());
            Player pet = Bukkit.getPlayer(b.petId());
            if (pet != null) {
                for (Object o : b.state().getList("gifts", List.of())) {
                    if (o instanceof ItemStack it) pet.getInventory().addItem(it).values().forEach(left -> pet.getWorld().dropItemNaturally(pet.getLocation(), left));
                }
            }
            saveData();
            if (pet != null) send(pet, "<green>You're free.");
            return 2;
        }
        return 0;
    }

    /** Keeps an open "view inventory" screen up to date. */
    private void refreshInventoryView(Pet p, Player master, Player pet) {
        Inventory top = master.getOpenInventory().getTopInventory();
        if (top.getHolder(false) instanceof PetInvView v && v.petId.equals(p.petId)) {
            v.refresh(pet);
        }
    }

    // ------------------------------------------------------------------- cage

    private void teleportInternal(Player pet, Location to) {
        internalTp = true;
        try {
            pet.teleport(to);
        } finally {
            internalTp = false;
        }
    }

    private void toggleCage(Player master, Player pet, Pet p) {
        if (p.cage == null) {
            p.wasLeashed = p.leashed;
            p.sitting = false;
            if (p.carried) {
                p.carried = false;
                master.removePassenger(pet);
            }
            setFree(p, true);
            p.cage = Cage.build(pet.getLocation(), p.cageSize, Pet.CAGE_MATERIALS[p.cageMat]);
            send(master, "<green>" + pet.getName() + " is locked in a cage.");
            send(pet, "<yellow>You were put in a cage. You can still use commands, but you can't get out.");
        } else {
            p.cage.restore();
            p.cage = null;
            if (!p.freeWill && p.wasLeashed) setFree(p, false);
            send(master, "<green>" + pet.getName() + "'s cage is open.");
            send(pet, "<green>The cage is open.");
        }
    }

    /** Applies a new size or material to a cage that is already up. */
    private void rebuildCage(Player pet, Pet p) {
        if (p.cage == null) return;
        Location c = p.cage.center();
        p.cage.restore();
        p.cage = Cage.build(c, p.cageSize, Pet.CAGE_MATERIALS[p.cageMat]);
        if (!p.cage.inside(pet.getLocation())) {
            c.setYaw(pet.getLocation().getYaw());
            c.setPitch(pet.getLocation().getPitch());
            teleportInternal(pet, c);
        }
    }

    /** Puts on, takes off or rebuilds the pieces the pet wears (dress and handcuffs). */
    private void refreshOutfit(Pet p) {
        boolean showDress = p.dressOn && !(p.cage != null && p.cage.size() == 1);
        if (!showDress && !p.cuffed && !p.blind) {
            if (p.dress != null) {
                p.dress.remove();
                p.dress = null;
            }
            return;
        }
        if (p.dress == null) p.dress = new Dress();
        p.dress.configure(showDress ? p.dressStyle : -1, p.cuffed, p.blind);
    }

    private boolean isCageBlock(Block b) {
        for (Pet p : pets.values()) {
            if (p.cage != null && p.cage.protects(b)) return true;
        }
        return false;
    }

    private boolean isCaged(Player player) {
        Pet p = pets.get(player.getUniqueId());
        return p != null && p.cage != null;
    }

    @EventHandler
    public void onTeleport(PlayerTeleportEvent e) {
        if (internalTp) return;
        Pet p = pets.get(e.getPlayer().getUniqueId());
        if (p == null) return;
        if (p.cage != null) {
            e.setCancelled(true);
            send(e.getPlayer(), "<red>You can't teleport out of the cage.");
            return;
        }
        if (p.regionOn && p.region != null && e.getTo() != null && !p.region.contains(e.getTo())) {
            e.setCancelled(true);
            if (e.getCause() != PlayerTeleportEvent.TeleportCause.PLUGIN) {
                send(e.getPlayer(), "<red>That is outside the area you're allowed in.");
            }
        }
    }

    @EventHandler
    public void onBlockBreak(BlockBreakEvent e) {
        Pet p = pets.get(e.getPlayer().getUniqueId());
        if (isCaged(e.getPlayer()) || isCageBlock(e.getBlock()) || (p != null && p.noBreak) || restrained(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler
    public void onPetAttack(org.bukkit.event.entity.EntityDamageByEntityEvent e) {
        if (!(e.getEntity() instanceof Player)) return;
        Entity damager = e.getDamager();
        if (damager instanceof org.bukkit.entity.Projectile proj && proj.getShooter() instanceof Entity shooter) {
            damager = shooter;
        }
        Pet p = pets.get(damager.getUniqueId());
        if (p != null && p.noAttack) e.setCancelled(true);
    }

    @EventHandler
    public void onBlockPlace(BlockPlaceEvent e) {
        if (isCaged(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler
    public void onEntityExplode(EntityExplodeEvent e) {
        e.blockList().removeIf(this::isCageBlock);
    }

    @EventHandler
    public void onBlockExplode(BlockExplodeEvent e) {
        e.blockList().removeIf(this::isCageBlock);
    }

    @EventHandler
    public void onEntityChangeBlock(EntityChangeBlockEvent e) {
        if (isCageBlock(e.getBlock())) e.setCancelled(true);
    }

    @EventHandler
    public void onPistonExtend(BlockPistonExtendEvent e) {
        for (Block b : e.getBlocks()) {
            if (isCageBlock(b)) {
                e.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler
    public void onPistonRetract(BlockPistonRetractEvent e) {
        for (Block b : e.getBlocks()) {
            if (isCageBlock(b)) {
                e.setCancelled(true);
                return;
            }
        }
    }

    // ------------------------------------------------------------- menu clicks

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        Object holder = e.getView().getTopInventory().getHolder();
        if (holder instanceof PetMenu || holder instanceof PetInvView || holder instanceof SettingsMenu || holder instanceof AdminMenu) e.setCancelled(true);
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        Inventory top = e.getView().getTopInventory();
        if (top.getHolder() instanceof PetInvView) {
            e.setCancelled(true);
            return;
        }
        if (!(top.getHolder() instanceof PetMenu menu)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player master)) return;
        if (!master.getUniqueId().equals(menu.masterId)) return;
        if (e.getClickedInventory() != top) return;
        int slot = e.getSlot();

        if (menu.kind == PetMenu.Kind.SELECT) {
            List<Pet> mine = controlled(master.getUniqueId());
            if (slot >= 0 && slot < mine.size()) openControl(master, mine.get(slot));
            return;
        }

        Pet p = pets.get(menu.petId);
        Player pet = Bukkit.getPlayer(menu.petId);
        if (p == null || pet == null || !canControl(p, master.getUniqueId())) {
            master.closeInventory();
            return;
        }

        CoPerm need = permFor(slot);
        if (need != null && denied(p, master, need)) return;

        boolean locked = (p.freeWill || p.cage != null) && (slot == PetMenu.SLOT_WALK || slot == PetMenu.SLOT_SIT
                || slot == PetMenu.SLOT_TELEPORT || slot == PetMenu.SLOT_FACE
                || slot == PetMenu.SLOT_COME || slot == PetMenu.SLOT_CARRY
                || slot == PetMenu.SLOT_STAY || slot == PetMenu.SLOT_HEEL || slot == PetMenu.SLOT_GOHOME);
        if (locked) {
            send(master, p.cage != null ? "<gray>Open the cage first." : "<gray>Turn off free will first.");
            return;
        }

        switch (slot) {
            case PetMenu.SLOT_WALK -> {
                if (!p.leashed) {
                    p.stay = false;
                    p.heel = false;
                }
                setFree(p, p.leashed);
                send(master, p.leashed ? "<green>" + pet.getName() + " is back on the leash."
                        : "<green>" + pet.getName() + " can walk free.");
                send(pet, p.leashed ? "<yellow>You're back on the leash."
                        : "<green>You can walk free.");
                openControl(master, p);
            }
            case PetMenu.SLOT_SIT -> {
                p.sitting = !p.sitting;
                send(pet, p.sitting ? "<yellow>You were told to stay." : "<yellow>You may move again.");
                openControl(master, p);
            }
            case PetMenu.SLOT_TELEPORT -> {
                p.sitting = false;
                pet.teleport(master.getLocation());
            }
            case PetMenu.SLOT_FACE -> {
                Location l = pet.getLocation();
                l.setDirection(master.getEyeLocation().toVector().subtract(pet.getEyeLocation().toVector()));
                pet.teleport(l);
            }
            case PetMenu.SLOT_CAGE -> {
                toggleCage(master, pet, p);
                openControl(master, p);
            }
            case PetMenu.SLOT_DRESS -> {
                if (e.getClick().isRightClick()) {
                    p.dressStyle = (p.dressStyle + 1) % DressStyles.STYLES.length;
                    p.dressOn = true;
                } else {
                    p.dressOn = !p.dressOn;
                }
                openControl(master, p);
            }
            case PetMenu.SLOT_LEASH_LEN -> {
                p.leashLevel = (p.leashLevel + 1) % Pet.LEASH_NAMES.length;
                openControl(master, p);
            }
            case PetMenu.SLOT_SPEED -> {
                p.speedLevel = (p.speedLevel + 1) % Pet.SPEED_NAMES.length;
                openControl(master, p);
            }
            case PetMenu.SLOT_COME -> {
                p.comeTarget = master.getUniqueId();
                p.sitting = false;
                p.comeUntil = System.currentTimeMillis() + 20000L;
                master.closeInventory();
            }
            case PetMenu.SLOT_CARRY -> {
                if (!master.getUniqueId().equals(p.masterId)) {
                    send(master, "<gray>Only the main owner can carry them.");
                    return;
                }
                if (p.carried) {
                    p.carried = false;
                    master.removePassenger(pet);
                } else if (master.getPassengers().isEmpty() && !master.isInsideVehicle()) {
                    p.sitting = false;
                    p.carried = master.addPassenger(pet);
                    if (!p.carried) send(master, "<red>You can't carry them right now.");
                } else {
                    send(master, "<red>You can only carry one, and not while riding.");
                }
                openControl(master, p);
            }
            case PetMenu.SLOT_STAY -> {
                if (e.getClick().isRightClick()) {
                    p.stayRadiusIdx = (p.stayRadiusIdx + 1) % Pet.STAY_RADII.length;
                } else if (p.stay) {
                    p.stay = false;
                } else {
                    p.stay = true;
                    p.heel = false;
                    p.sitting = false;
                    p.stayLoc = pet.getLocation().clone();
                    setFree(p, true);
                }
                openControl(master, p);
            }
            case PetMenu.SLOT_HEEL -> {
                p.heel = !p.heel;
                if (p.heel) {
                    p.stay = false;
                    p.sitting = false;
                    setFree(p, true);
                }
                openControl(master, p);
            }
            case PetMenu.SLOT_BELL -> {
                p.bell = !p.bell;
                openControl(master, p);
            }
            case PetMenu.SLOT_BLIND -> {
                p.blind = !p.blind;
                if (!p.blind) pet.removePotionEffect(org.bukkit.potion.PotionEffectType.BLINDNESS);
                openControl(master, p);
            }
            case PetMenu.SLOT_HOME -> {
                if (e.getClick().isRightClick()) p.home = null;
                else p.home = master.getLocation().clone();
                openControl(master, p);
            }
            case PetMenu.SLOT_GOHOME -> {
                if (p.home == null) {
                    send(master, "<red>Set a home bed first.");
                } else {
                    p.sitting = false;
                    p.comeUntil = 0;
                    pet.teleport(p.home);
                }
            }
            case PetMenu.SLOT_GIFT -> {
                openGift(master, p);
                return;
            }
            case PetMenu.SLOT_AUTOSIT -> {
                p.autoSitIdx = (p.autoSitIdx + 1) % Pet.AUTOSIT_SECS.length;
                p.lastMoveTick = tickCount;
                openControl(master, p);
            }
            case PetMenu.SLOT_MARKER -> {
                p.marker = !p.marker;
                openControl(master, p);
            }
            case PetMenu.SLOT_PING -> {
                ping(master, p);
                master.closeInventory();
                return;
            }
            case PetMenu.SLOT_ALERT -> {
                p.alertIdx = (p.alertIdx + 1) % Pet.ALERT_DIST.length;
                p.alerted = false;
                openControl(master, p);
            }
            case PetMenu.SLOT_ROPE -> {
                p.ropeStyle = (p.ropeStyle + 1) % Pet.ROPE_NAMES.length;
                if (p.leashed) relink(p);
                openControl(master, p);
            }
            case PetMenu.SLOT_TASK -> {
                p.tasks.clear();
                openControl(master, p);
            }
            case PetMenu.SLOT_REGION -> {
                if (p.regionOn) {
                    p.regionOn = false;
                } else {
                    Location[] sel = selections.get(master.getUniqueId());
                    Region rg = sel == null ? null : Region.of(sel[0], sel[1]);
                    if (rg == null) {
                        giveWand(master);
                        send(master, "<yellow>Mark the border first: left-click one corner and right-click the opposite corner with the stick, then press Region lock again.");
                        master.closeInventory();
                        return;
                    }
                    p.region = rg;
                    p.regionOn = true;
                }
                openControl(master, p);
            }
            case PetMenu.SLOT_CUFF_FX -> {
                p.cuffEffects = !p.cuffEffects;
                openControl(master, p);
            }
            case PetMenu.SLOT_CAGE_SIZE -> {
                int idx = 0;
                for (int i = 0; i < Pet.CAGE_SIZES.length; i++) if (Pet.CAGE_SIZES[i] == p.cageSize) idx = i;
                p.cageSize = Pet.CAGE_SIZES[(idx + 1) % Pet.CAGE_SIZES.length];
                rebuildCage(pet, p);
                openControl(master, p);
            }
            case PetMenu.SLOT_CAGE_MAT -> {
                p.cageMat = (p.cageMat + 1) % Pet.CAGE_MATERIALS.length;
                rebuildCage(pet, p);
                openControl(master, p);
            }
            case PetMenu.SLOT_NOBREAK -> {
                p.noBreak = !p.noBreak;
                openControl(master, p);
            }
            case PetMenu.SLOT_NOATTACK -> {
                p.noAttack = !p.noAttack;
                openControl(master, p);
            }
            case PetMenu.SLOT_CUFFS -> {
                p.cuffed = !p.cuffed;
                openControl(master, p);
            }
            case PetMenu.SLOT_INVENTORY -> {
                master.openInventory(new PetInvView(master, pet).getInventory());
            }
            case PetMenu.SLOT_FREEWILL -> {
                setFreeWill(p, !p.freeWill);
                send(master, p.freeWill ? "<green>" + pet.getName() + " has free will. You still own them."
                        : "<green>Free will is off. " + pet.getName() + " is back on the leash.");
                send(pet, p.freeWill ? "<green>You can do anything now. " + master.getName() + " still owns you."
                        : "<yellow>Free will is off. You're back on the leash.");
                openControl(master, p);
            }
            case PetMenu.SLOT_RELEASE -> {
                if (!master.getUniqueId().equals(p.masterId)) {
                    send(master, "<gray>Only the main owner can disown.");
                    return;
                }
                master.closeInventory();
                release(p, true);
            }
            default -> { }
        }
        log(master.getName() + " -> " + pet.getName() + " [" + slotName(slot) + "] now: " + status(p));
        saveData();
    }

    @EventHandler
    public void onSettingsClick(InventoryClickEvent e) {
        Inventory top = e.getView().getTopInventory();
        if (!(top.getHolder() instanceof SettingsMenu sm)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player pl) || !pl.getUniqueId().equals(sm.owner) || e.getClickedInventory() != top) return;
        Pet d = defaults.get(sm.owner);
        if (d == null) return;
        switch (e.getSlot()) {
            case SettingsMenu.LEASH -> d.leashLevel = (d.leashLevel + 1) % Pet.LEASH_NAMES.length;
            case SettingsMenu.SPEED -> d.speedLevel = (d.speedLevel + 1) % Pet.SPEED_NAMES.length;
            case SettingsMenu.ROPE -> d.ropeStyle = (d.ropeStyle + 1) % Pet.ROPE_NAMES.length;
            case SettingsMenu.CAGE_SIZE -> {
                int idx = 0;
                for (int i = 0; i < Pet.CAGE_SIZES.length; i++) if (Pet.CAGE_SIZES[i] == d.cageSize) idx = i;
                d.cageSize = Pet.CAGE_SIZES[(idx + 1) % Pet.CAGE_SIZES.length];
            }
            case SettingsMenu.CAGE_MAT -> d.cageMat = (d.cageMat + 1) % Pet.CAGE_MATERIALS.length;
            case SettingsMenu.DRESS -> {
                if (e.getClick().isRightClick()) {
                    d.dressStyle = (d.dressStyle + 1) % DressStyles.STYLES.length;
                    d.dressOn = true;
                } else {
                    d.dressOn = !d.dressOn;
                }
            }
            case SettingsMenu.NOBREAK -> d.noBreak = !d.noBreak;
            case SettingsMenu.NOATTACK -> d.noAttack = !d.noAttack;
            case SettingsMenu.CUFFFX -> d.cuffEffects = !d.cuffEffects;
            case SettingsMenu.BELL -> d.bell = !d.bell;
            case SettingsMenu.APPLY -> {
                int n = 0;
                for (Pet p : petsOf(sm.owner)) {
                    p.copySettingsFrom(d);
                    if (p.leashed) relink(p);
                    Player target = Bukkit.getPlayer(p.petId);
                    if (p.cage != null && target != null) rebuildCage(target, p);
                    n++;
                }
                send(pl, "<green>Applied to " + n + " pet" + (n == 1 ? "" : "s") + ".");
                log(pl.getName() + " applied their setup to " + n + " pets");
            }
            default -> { return; }
        }
        saveData();
        pl.openInventory(SettingsMenu.create(sm.owner, d).getInventory());
    }

}
