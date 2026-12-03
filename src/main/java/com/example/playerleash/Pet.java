package com.example.playerleash;

import org.bukkit.Material;
import org.bukkit.entity.Chicken;
import org.bukkit.entity.LeashHitch;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** State for one owned player. */
final class Pet {
    UUID masterId;
    final UUID petId;

    /** Invisible entity that carries the rope. Null while the pet walks free. */
    Chicken anchor;

    /** Fence knot the pet is tied to, or null when held by the master. */
    LeashHitch hitch;

    /** True while the rope is attached (false = walking free, no distance limit). */
    boolean leashed = true;

    /** True while the pet is told to stay in place. */
    boolean sitting;

    /** The block pieces worn by the pet (dress and/or handcuffs), or null when there are none. */
    Dress dress;

    /** Maid dress switched on (it is hidden while in a 1x1 cage). */
    boolean dressOn;

    /** Handcuffs switched on. */
    boolean cuffed;

    /** Pet can't break blocks / can't hit players. */
    boolean noBreak, noAttack;

    /** How far the pet can go before the pull starts: index into LEASH_LENGTHS (0 = use config value). */
    int leashLevel = 1;
    static final String[] LEASH_NAMES = {"Short", "Normal", "Long", "Very long"};
    static final double[] LEASH_LENGTHS = {2.5, -1, 8.0, 14.0}; // -1 = value from config.yml

    /** Walk speed: 0 normal, 1 slow, 2 very slow. */
    int speedLevel;
    static final String[] SPEED_NAMES = {"Normal", "Slow", "Very slow"};
    static final float[] SPEEDS = {0.2f, 0.1f, 0.05f};
    boolean slowApplied;

    /** While cuffed (and this is on) the pet can't use items, drop things or open inventories. */
    boolean cuffEffects = true;

    /** Stay area: the pet may not wander further than stayRadius() from stayLoc. */
    boolean stay;
    org.bukkit.Location stayLoc;
    int stayRadiusIdx = 1;
    static final int[] STAY_RADII = {5, 10, 20, 40};

    /** Heel mode: the pet follows the owner without a rope. */
    boolean heel;
    boolean heelMoving;

    /** Bell: jingles when the pet moves. */
    boolean bell;
    long lastBellTick;

    /** Blindfold: a band across the eyes and the screen goes dark. */
    boolean blind;

    /** Pet is riding on the owner. */
    boolean carried;

    /** Time (ms) until which the pet is being walked to the owner. 0 = not. */
    long comeUntil;

    /** Cage settings: size 1, 3, 5, 7 or 9, and material (index into CAGE_MATERIALS). */
    int cageSize = 3;
    int cageMat;

    static final Material[] CAGE_MATERIALS = {Material.GLASS, Material.PINK_STAINED_GLASS, Material.PINK_WOOL, Material.IRON_BARS};
    static final String[] CAGE_MATERIAL_NAMES = {"Glass", "Pink glass", "Pink wool", "Iron bars"};
    static final int[] CAGE_SIZES = {1, 3, 5, 7, 9};

    /** Which dress style the owner picked (index into DressStyles). */
    int dressStyle;

    /** The cage around the pet, or null when not caged. */
    Cage cage;

    /** Whether the pet was on the leash before being caged. */
    boolean wasLeashed;

    /** True while the pet may do anything. They are still owned. */
    boolean freeWill;

    /** True while we are holding the pet's flight ability off (they are on the leash). */
    boolean flightBlocked;

    /** Whether the pet could fly before we switched it off, so we can give it back. */
    boolean hadFlight;

    /** Other players the owner let control this pet (everything except disowning and sharing). */
    final Set<UUID> coOwners = new HashSet<>();

    /** Who "Come here" walks the pet to (the player who pressed it). Null = the owner. */
    UUID comeTarget;

    /** Border: the pet can't leave this area while regionOn. */
    boolean regionOn;
    Region region;

    /** The job the owner gave the pet, or null. */
    final List<Task> tasks = new ArrayList<>();
    static final int MAX_TASKS = 5;

    /** Experience from finished tasks. */
    int xp;
    static final String[] LEVEL_TITLES = {"Rookie", "Trainee", "Helper", "Loyal", "Trusted", "Elite"};

    static int levelFor(int xp) {
        return 1 + (int) Math.floor(Math.sqrt(xp / 20.0));
    }

    static int xpFor(int level) {
        return (level - 1) * (level - 1) * 20;
    }

    int level() {
        return levelFor(xp);
    }

    String levelTitle() {
        return LEVEL_TITLES[Math.min(level(), LEVEL_TITLES.length) - 1];
    }

    /** Parade: follow this player (the pet in front) instead of the owner. */
    UUID followId;
    boolean parade;

    /** Patrol: walk between the points of this route (an owner's route name), or null. */
    String patrolRoute;
    int patrolIdx;
    long patrolWait;

    /** Glowing outline so the pet is easy to find. */
    boolean marker;
    boolean markerOn;

    /** Warn the owner when the pet is further away than ALERT_DIST[alertIdx] (0 = off). */
    int alertIdx;
    static final int[] ALERT_DIST = {0, 30, 60, 100};
    boolean alerted;

    /** Sit down automatically after standing still for AUTOSIT_SECS[autoSitIdx] seconds (0 = off). */
    int autoSitIdx;
    static final int[] AUTOSIT_SECS = {0, 30, 60, 120, 300};
    long lastMoveTick;

    /** What each co-owner may do. Missing = everything. */
    final java.util.Map<UUID, java.util.EnumSet<CoPerm>> coPerms = new java.util.HashMap<>();

    /** Guests: co-owners whose access ends at this time (ms). */
    final java.util.Map<UUID, Long> guestUntil = new java.util.HashMap<>();

    boolean allows(UUID who, CoPerm perm) {
        if (who.equals(masterId)) return true;
        if (!coOwners.contains(who)) return false;
        java.util.EnumSet<CoPerm> set = coPerms.get(who);
        return set == null || set.contains(perm);
    }

    /** Where the pet respawns, or null. */
    Location home;

    /** Presents waiting for the pet. */
    final List<ItemStack> gifts = new ArrayList<>();
    UUID giftViewer;

    long lastCall;


    /** Copies the settings an owner can choose in advance (the setup wizard). */
    void copySettingsFrom(Pet d) {
        leashLevel = d.leashLevel;
        speedLevel = d.speedLevel;
        cageSize = d.cageSize;
        cageMat = d.cageMat;
        dressOn = d.dressOn;
        dressStyle = d.dressStyle;
        noBreak = d.noBreak;
        noAttack = d.noAttack;
        cuffEffects = d.cuffEffects;
        bell = d.bell;
        alertIdx = d.alertIdx;
        autoSitIdx = d.autoSitIdx;
    }

    void save(ConfigurationSection c) {
        c.set("leashed", cage != null ? wasLeashed : leashed);
        c.set("free-will", freeWill);
        c.set("dress", dressOn);
        c.set("dress-style", dressStyle);
        c.set("cuffed", cuffed);
        c.set("no-break", noBreak);
        c.set("no-attack", noAttack);
        c.set("cage-size", cageSize);
        c.set("cage-material", cageMat);
        c.set("leash-level", leashLevel);
        c.set("speed-level", speedLevel);
        c.set("cuff-effects", cuffEffects);
        c.set("heel", heel);
        c.set("bell", bell);
        c.set("blind", blind);
        c.set("stay-radius", stayRadiusIdx);
        if (stay && stayLoc != null && stayLoc.getWorld() != null) {
            c.set("stay-world", stayLoc.getWorld().getUID().toString());
            c.set("stay-x", stayLoc.getX());
            c.set("stay-y", stayLoc.getY());
            c.set("stay-z", stayLoc.getZ());
        } else {
            c.set("stay-world", "");
        }
        List<String> co = new ArrayList<>();
        for (UUID u : coOwners) co.add(u.toString());
        c.set("co-owners", co);
        c.set("region-on", regionOn);
        if (region != null) region.save(c.createSection("region"));
        for (int i = 0; i < tasks.size(); i++) {
            if (!tasks.get(i).done()) tasks.get(i).save(c.createSection("tasks." + i));
        }
        c.set("xp", xp);
        c.set("marker", marker);
        c.set("patrol-route", patrolRoute == null ? "" : patrolRoute);
        c.set("alert", alertIdx);
        c.set("auto-sit", autoSitIdx);
        for (Map.Entry<UUID, java.util.EnumSet<CoPerm>> en : coPerms.entrySet()) {
            List<String> names = new ArrayList<>();
            for (CoPerm cp : en.getValue()) names.add(cp.name());
            c.set("co-perms." + en.getKey(), names);
        }
        for (Map.Entry<UUID, Long> en : guestUntil.entrySet()) c.set("guest-until." + en.getKey(), en.getValue());
        if (home != null && home.getWorld() != null) {
            c.set("home-world", home.getWorld().getUID().toString());
            c.set("home-x", home.getX());
            c.set("home-y", home.getY());
            c.set("home-z", home.getZ());
            c.set("home-yaw", (double) home.getYaw());
        } else {
            c.set("home-world", "");
        }
        c.set("gifts", new ArrayList<>(gifts));
    }

    void load(ConfigurationSection c) {
        freeWill = c.getBoolean("free-will", false);
        leashed = c.getBoolean("leashed", true) && !freeWill;
        dressOn = c.getBoolean("dress", false);
        dressStyle = Math.max(0, Math.min(c.getInt("dress-style", 0), DressStyles.STYLES.length - 1));
        cuffed = c.getBoolean("cuffed", false);
        noBreak = c.getBoolean("no-break", false);
        noAttack = c.getBoolean("no-attack", false);
        int size = c.getInt("cage-size", 3);
        cageSize = 3;
        for (int s : CAGE_SIZES) if (s == size) cageSize = s;
        cageMat = Math.max(0, Math.min(c.getInt("cage-material", 0), CAGE_MATERIALS.length - 1));
        leashLevel = Math.max(0, Math.min(c.getInt("leash-level", 1), LEASH_NAMES.length - 1));
        speedLevel = Math.max(0, Math.min(c.getInt("speed-level", 0), SPEED_NAMES.length - 1));
        cuffEffects = c.getBoolean("cuff-effects", true);
        heel = c.getBoolean("heel", false);
        bell = c.getBoolean("bell", false);
        blind = c.getBoolean("blind", false);
        stayRadiusIdx = Math.max(0, Math.min(c.getInt("stay-radius", 1), STAY_RADII.length - 1));
        String sw = c.getString("stay-world", "");
        if (!sw.isEmpty()) {
            try {
                org.bukkit.World w = Bukkit.getWorld(UUID.fromString(sw));
                if (w != null) {
                    stayLoc = new Location(w, c.getDouble("stay-x"), c.getDouble("stay-y"), c.getDouble("stay-z"));
                    stay = true;
                }
            } catch (IllegalArgumentException ignored) { }
        }
        coOwners.clear();
        for (String u : c.getStringList("co-owners")) {
            try {
                coOwners.add(UUID.fromString(u));
            } catch (IllegalArgumentException ignored) { }
        }
        region = Region.load(c.getConfigurationSection("region"));
        regionOn = c.getBoolean("region-on", false) && region != null;
        tasks.clear();
        ConfigurationSection ts = c.getConfigurationSection("tasks");
        if (ts != null) {
            for (String k : ts.getKeys(false)) {
                Task t = Task.load(ts.getConfigurationSection(k));
                if (t != null && tasks.size() < MAX_TASKS) tasks.add(t);
            }
        }
        xp = Math.max(0, c.getInt("xp", 0));
        marker = c.getBoolean("marker", false);
        String pr = c.getString("patrol-route", "");
        patrolRoute = pr.isEmpty() ? null : pr;
        alertIdx = Math.max(0, Math.min(c.getInt("alert", 0), ALERT_DIST.length - 1));
        autoSitIdx = Math.max(0, Math.min(c.getInt("auto-sit", 0), AUTOSIT_SECS.length - 1));
        coPerms.clear();
        ConfigurationSection cps = c.getConfigurationSection("co-perms");
        if (cps != null) {
            for (String k : cps.getKeys(false)) {
                try {
                    java.util.EnumSet<CoPerm> set = java.util.EnumSet.noneOf(CoPerm.class);
                    for (String n : cps.getStringList(k)) {
                        try {
                            set.add(CoPerm.valueOf(n));
                        } catch (IllegalArgumentException ignored) { }
                    }
                    coPerms.put(UUID.fromString(k), set);
                } catch (IllegalArgumentException ignored) { }
            }
        }
        guestUntil.clear();
        ConfigurationSection gus = c.getConfigurationSection("guest-until");
        if (gus != null) {
            for (String k : gus.getKeys(false)) {
                try {
                    guestUntil.put(UUID.fromString(k), gus.getLong(k));
                } catch (IllegalArgumentException ignored) { }
            }
        }
        home = null;
        String hw = c.getString("home-world", "");
        if (!hw.isEmpty()) {
            try {
                org.bukkit.World w = Bukkit.getWorld(UUID.fromString(hw));
                if (w != null) {
                    home = new Location(w, c.getDouble("home-x"), c.getDouble("home-y"), c.getDouble("home-z"),
                            (float) c.getDouble("home-yaw"), 0f);
                }
            } catch (IllegalArgumentException ignored) { }
        }
        gifts.clear();
        for (Object o : c.getList("gifts", List.of())) {
            if (o instanceof ItemStack it && !it.getType().isAir()) gifts.add(it);
        }
    }

    Pet(UUID masterId, UUID petId) {
        this.masterId = masterId;
        this.petId = petId;
    }
}
