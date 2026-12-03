package com.example.playerleash;

import java.util.Locale;

/** What an owner can allow or block for each co-owner. */
enum CoPerm {
    MOVE("walking, sitting, teleporting, heel, stay, speed, leash length, home"),
    CAGE("cage on/off, size and material"),
    CUFFS("handcuffs and cuff effects"),
    LOCKS("can't break, can't attack, blindfold"),
    LOOKS("dress, rope, bell, marker"),
    ITEMS("inventory, gift box, tasks");

    final String help;

    CoPerm(String help) {
        this.help = help;
    }

    String key() {
        return name().toLowerCase(Locale.ROOT);
    }

    static CoPerm of(String s) {
        for (CoPerm p : values()) if (p.key().equalsIgnoreCase(s)) return p;
        return null;
    }
}
