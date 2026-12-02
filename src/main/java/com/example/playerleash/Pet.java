package com.example.playerleash;

import org.bukkit.Material;
import org.bukkit.entity.Chicken;
import org.bukkit.entity.LeashHitch;

import java.util.UUID;

/** State for one owned player. */
final class Pet {
    final UUID masterId;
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

    Pet(UUID masterId, UUID petId) {
        this.masterId = masterId;
        this.petId = petId;
    }
}
