package me.powerclasses;

public enum PlayerClass {
    ASSASSIN(false, "3-hit combo gives 3s of crits", "Invisible: Speed III and double-damage opener"),
    JUGGERNAUT(false, "Permanent Resistance I", "Reflect a hit; diamond armour becomes netherite"),
    SHARPSHOOTER(false, "Arrows are doubled", "Arrow beam"),
    REAPER(false, "Hits wear down enemy armour", "Axes swing as fast as swords"),
    MAULER(false, "5s mace cooldown, /mauler enchants", "Mace smashes stun"),
    ATHERIAL(true, "Trident hits like a maxed sword and disables shields", "Lightning storm"),
    VOID(true, "Escape and heal below 3 hearts", "Swap places and wither");

    public final boolean exclusive;
    public final String passive;
    public final String ultimate;

    PlayerClass(boolean exclusive, String passive, String ultimate) {
        this.exclusive = exclusive;
        this.passive = passive;
        this.ultimate = ultimate;
    }

    public String title() {
        return name().charAt(0) + name().substring(1).toLowerCase(java.util.Locale.ROOT);
    }

    public static PlayerClass parse(String s) {
        for (PlayerClass c : values()) if (c.name().equalsIgnoreCase(s)) return c;
        return null;
    }
}
