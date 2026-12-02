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
    private record Bond(UUID masterId, UUID petId, String petName, String masterName,
                        boolean leashed, boolean freeWill, boolean dress, int dressStyle,
                        boolean cuffed, boolean noBreak, boolean noAttack, int cageSize, int cageMat,
                        int leashLevel, int speedLevel, boolean cuffEffects,
                        String stayWorld, double sx, double sy, double sz, int stayRadius,
                        boolean heel, boolean bell, boolean blind) {}

    private NamespacedKey anchorKey;
    private NamespacedKey remoteKey;
    private NamespacedKey slowKey;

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
        loadSettings();
        loadData();
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, this::tick, 1L, 1L);
        for (Player online : Bukkit.getOnlinePlayers()) tryActivate(online);
    }

    @Override
    public void onDisable() {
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
        Dress.followPassenger = !"teleport".equalsIgnoreCase(getConfig().getString("dress-follow", "passenger"));
        Dress.heightAdjust = (float) getConfig().getDouble("dress-height-adjust", 0.0);
    }

    /** All messages go only to the people involved, never to the whole server. */
    private void send(Player p, String mini) {
        p.sendMessage(MM.deserialize(mini));
    }

    // --------------------------------------------------------------- commands

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String name = command.getName().toLowerCase();

        if (name.equals("playerleash")) {
            if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
                loadSettings();
                sender.sendMessage(Component.text("PlayerLeash reloaded."));
            } else {
                sender.sendMessage(Component.text("Usage: /playerleash reload"));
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
            case "petremote" -> {
                if (petsOf(player.getUniqueId()).isEmpty()) {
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

    private void handlePetsCommand(Player player, String[] args) {
        UUID me = player.getUniqueId();
        if (args.length == 2 && (args[0].equalsIgnoreCase("bring") || args[0].equalsIgnoreCase("go"))) {
            Pet found = null;
            for (Pet p : petsOf(me)) {
                if (nameOf(p.petId).equalsIgnoreCase(args[1])) found = p;
            }
            Player pet = found == null ? null : Bukkit.getPlayer(found.petId);
            if (found == null || pet == null) {
                send(player, "<red>That pet isn't online.");
                return;
            }
            if (found.cage != null) {
                send(player, "<red>" + pet.getName() + " is in a cage. Open it first.");
                return;
            }
            if (args[0].equalsIgnoreCase("bring")) {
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
            return;
        }
        List<Pet> online = petsOf(me);
        List<Bond> offline = dormantOf(me);
        if (online.isEmpty() && offline.isEmpty()) {
            send(player, "<gray>You have no pets.");
            return;
        }
        send(player, "<gold>Your pets:");
        for (Pet p : online) {
            String n = nameOf(p.petId);
            send(player, "<white>" + n + " <gray>(" + status(p) + ") "
                    + "<click:run_command:'/pets bring " + n + "'><hover:show_text:'Teleport " + n + " to you'><green>[Bring]</green></hover></click> "
                    + "<click:run_command:'/pets go " + n + "'><hover:show_text:'Teleport to " + n + "'><aqua>[Go]</aqua></hover></click>");
        }
        for (Bond b : offline) {
            send(player, "<white>" + b.petName() + " <dark_gray>(offline)");
        }
    }

    private void handleLeashCommand(Player player, String[] args) {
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
        saveData();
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
        p.anchor.setLeashHolder(holder);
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

            // Caged: pull them back to the middle if they somehow get outside.
            if (p.cage != null && !p.cage.inside(pet.getLocation())) {
                Location c = p.cage.center();
                c.setYaw(pet.getLocation().getYaw());
                c.setPitch(pet.getLocation().getPitch());
                teleportInternal(pet, c);
            }

            // Come here: walk to the owner at a normal pace.
            if (p.comeUntil > now) {
                if (p.cage != null || p.freeWill || p.carried || pet.isInsideVehicle()) {
                    p.comeUntil = 0;
                } else if (!pet.getWorld().equals(master.getWorld())) {
                    pet.teleport(master);
                    p.comeUntil = 0;
                } else {
                    Location here = pet.getLocation();
                    Vector dir = master.getLocation().toVector().subtract(here.toVector());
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
            if (!p.anchor.isLeashed()) relink(p);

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
        List<Pet> mine = petsOf(master.getUniqueId());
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
        master.openInventory(PetMenu.control(master, pet, p).getInventory());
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
        if (p.bell && !p.sitting && tickCount - p.lastBellTick >= 8
                && (from.getX() != to.getX() || from.getZ() != to.getZ())) {
            p.lastBellTick = tickCount;
            to.getWorld().playSound(to, org.bukkit.Sound.BLOCK_NOTE_BLOCK_CHIME, 0.6f, 1.5f + (float) Math.random() * 0.5f);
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
        UUID id = e.getPlayer().getUniqueId();
        requests.remove(id);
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
        boolean leashed = p.cage != null ? p.wasLeashed : p.leashed;
        return new Bond(p.masterId, p.petId, nameOf(p.petId), nameOf(p.masterId),
                leashed, p.freeWill, p.dressOn, p.dressStyle,
                p.cuffed, p.noBreak, p.noAttack, p.cageSize, p.cageMat,
                p.leashLevel, p.speedLevel, p.cuffEffects,
                p.stay && p.stayLoc != null ? p.stayLoc.getWorld().getUID().toString() : "",
                p.stay && p.stayLoc != null ? p.stayLoc.getX() : 0, p.stay && p.stayLoc != null ? p.stayLoc.getY() : 0,
                p.stay && p.stayLoc != null ? p.stayLoc.getZ() : 0, p.stayRadiusIdx, p.heel, p.bell, p.blind);
    }

    private void loadData() {
        dataFile = new File(getDataFolder(), "pets.yml");
        dormant.clear();
        if (!dataFile.exists()) return;
        YamlConfiguration cfg = YamlConfiguration.loadConfiguration(dataFile);
        ConfigurationSection sec = cfg.getConfigurationSection("bonds");
        if (sec == null) return;
        for (String key : sec.getKeys(false)) {
            try {
                ConfigurationSection b = sec.getConfigurationSection(key);
                if (b == null) continue;
                UUID petId = UUID.fromString(key);
                UUID masterId = UUID.fromString(b.getString("master", ""));
                dormant.put(petId, new Bond(masterId, petId,
                        b.getString("pet-name", "unknown"), b.getString("master-name", "unknown"),
                        b.getBoolean("leashed", true), b.getBoolean("free-will", false),
                        b.getBoolean("dress", false), b.getInt("dress-style", 0),
                        b.getBoolean("cuffed", false), b.getBoolean("no-break", false), b.getBoolean("no-attack", false),
                        b.getInt("cage-size", 3), b.getInt("cage-material", 0),
                        b.getInt("leash-level", 1), b.getInt("speed-level", 0), b.getBoolean("cuff-effects", true),
                        b.getString("stay-world", ""), b.getDouble("stay-x"), b.getDouble("stay-y"), b.getDouble("stay-z"),
                        b.getInt("stay-radius", 1), b.getBoolean("heel", false), b.getBoolean("bell", false), b.getBoolean("blind", false)));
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
        try {
            getDataFolder().mkdirs();
            cfg.save(dataFile);
        } catch (IOException ex) {
            getLogger().warning("Couldn't save pets.yml: " + ex.getMessage());
        }
    }

    private void writeBond(YamlConfiguration cfg, Bond b) {
        String base = "bonds." + b.petId() + ".";
        cfg.set(base + "master", b.masterId().toString());
        cfg.set(base + "pet-name", b.petName());
        cfg.set(base + "master-name", b.masterName());
        cfg.set(base + "leashed", b.leashed());
        cfg.set(base + "free-will", b.freeWill());
        cfg.set(base + "dress", b.dress());
        cfg.set(base + "dress-style", b.dressStyle());
        cfg.set(base + "cuffed", b.cuffed());
        cfg.set(base + "no-break", b.noBreak());
        cfg.set(base + "no-attack", b.noAttack());
        cfg.set(base + "cage-size", b.cageSize());
        cfg.set(base + "cage-material", b.cageMat());
        cfg.set(base + "leash-level", b.leashLevel());
        cfg.set(base + "speed-level", b.speedLevel());
        cfg.set(base + "cuff-effects", b.cuffEffects());
        cfg.set(base + "stay-world", b.stayWorld());
        cfg.set(base + "stay-x", b.sx());
        cfg.set(base + "stay-y", b.sy());
        cfg.set(base + "stay-z", b.sz());
        cfg.set(base + "stay-radius", b.stayRadius());
        cfg.set(base + "heel", b.heel());
        cfg.set(base + "bell", b.bell());
        cfg.set(base + "blind", b.blind());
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
        pet.dressStyle = Math.max(0, Math.min(b.dressStyle(), DressStyles.STYLES.length - 1));
        pet.freeWill = b.freeWill();
        pet.leashed = b.leashed() && !b.freeWill();
        pets.put(b.petId(), pet);
        pet.dressOn = b.dress();
        pet.cuffed = b.cuffed();
        pet.noBreak = b.noBreak();
        pet.noAttack = b.noAttack();
        pet.cageSize = java.util.Arrays.stream(Pet.CAGE_SIZES).anyMatch(x -> x == b.cageSize()) ? b.cageSize() : 3;
        pet.leashLevel = Math.max(0, Math.min(b.leashLevel(), Pet.LEASH_NAMES.length - 1));
        pet.speedLevel = Math.max(0, Math.min(b.speedLevel(), Pet.SPEED_NAMES.length - 1));
        pet.cuffEffects = b.cuffEffects();
        pet.stayRadiusIdx = Math.max(0, Math.min(b.stayRadius(), Pet.STAY_RADII.length - 1));
        pet.heel = b.heel();
        pet.bell = b.bell();
        pet.blind = b.blind();
        if (!b.stayWorld().isEmpty()) {
            try {
                org.bukkit.World w = Bukkit.getWorld(UUID.fromString(b.stayWorld()));
                if (w != null) {
                    pet.stayLoc = new Location(w, b.sx(), b.sy(), b.sz());
                    pet.stay = true;
                }
            } catch (IllegalArgumentException ignored) { }
        }
        pet.cageMat = Math.max(0, Math.min(b.cageMat(), Pet.CAGE_MATERIALS.length - 1));
        if (pet.leashed) relink(pet);
        giveRemote(master);
        send(master, "<green>" + target.getName() + " is on your leash again.");
        send(target, "<yellow>You're back on " + master.getName() + "'s leash.");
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
            saveData();
            Player pet = Bukkit.getPlayer(b.petId());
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
        if (internalTp || !isCaged(e.getPlayer())) return;
        e.setCancelled(true);
        send(e.getPlayer(), "<red>You can't teleport out of the cage.");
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
        if (holder instanceof PetMenu || holder instanceof PetInvView) e.setCancelled(true);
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
            List<Pet> mine = petsOf(master.getUniqueId());
            if (slot >= 0 && slot < mine.size()) openControl(master, mine.get(slot));
            return;
        }

        Pet p = pets.get(menu.petId);
        Player pet = Bukkit.getPlayer(menu.petId);
        if (p == null || pet == null || !p.masterId.equals(master.getUniqueId())) {
            master.closeInventory();
            return;
        }

        boolean locked = (p.freeWill || p.cage != null) && (slot == PetMenu.SLOT_WALK || slot == PetMenu.SLOT_SIT
                || slot == PetMenu.SLOT_TELEPORT || slot == PetMenu.SLOT_FACE
                || slot == PetMenu.SLOT_COME || slot == PetMenu.SLOT_CARRY
                || slot == PetMenu.SLOT_STAY || slot == PetMenu.SLOT_HEEL);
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
                p.sitting = false;
                p.comeUntil = System.currentTimeMillis() + 20000L;
                master.closeInventory();
            }
            case PetMenu.SLOT_CARRY -> {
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
                master.closeInventory();
                release(p, true);
            }
            default -> { }
        }
        saveData();
    }
}
