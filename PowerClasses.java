package me.powerclasses;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

public final class PowerClasses extends JavaPlugin {
    public static final int START_POWER = 2, MAX_POWER = 4;

    private NamespacedKey classKey, powerKey, itemKey;
    private Abilities abilities;
    private Rules rules;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        classKey = new NamespacedKey(this, "class");
        powerKey = new NamespacedKey(this, "power");
        itemKey = new NamespacedKey(this, "item");
        abilities = new Abilities(this);
        rules = new Rules(this, abilities);
        getServer().getPluginManager().registerEvents(rules, this);
        getServer().getPluginManager().registerEvents(abilities, this);

        ShapedRecipe recipe = new ShapedRecipe(new NamespacedKey(this, "reroll"), rerollItem());
        recipe.shape(" D ", "DKD", " D ");
        recipe.setIngredient('D', Material.DIAMOND_BLOCK);
        recipe.setIngredient('K', Material.TRIAL_KEY);
        getServer().addRecipe(recipe);

        Bukkit.getOnlinePlayers().forEach(this::initialise);
        getServer().getScheduler().runTaskTimer(this, () -> {
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (p.isDead()) continue;
                abilities.tick(p);
                rules.enforceLimits(p);
            }
        }, 1L, 2L);
    }

    @Override
    public void onDisable() {
        Bukkit.getOnlinePlayers().forEach(abilities::cleanup);
    }

    // ---- player data (saved inside the player's own data file) ----

    public void initialise(Player p) {
        if (classOf(p) == null) {
            setPower(p, START_POWER);
            setClass(p, randomNormalClass(null));
        }
    }

    public PlayerClass classOf(Player p) {
        String s = p.getPersistentDataContainer().get(classKey, PersistentDataType.STRING);
        return s == null ? null : PlayerClass.parse(s);
    }

    public void setClass(Player p, PlayerClass c) {
        abilities.cleanup(p);
        p.getPersistentDataContainer().set(classKey, PersistentDataType.STRING, c.name());
        msg(p, "Your class is now " + c.title() + ".", NamedTextColor.GOLD);
        msg(p, "Passive (2 power): " + c.passive, NamedTextColor.GRAY);
        msg(p, "Ultimate (4 power): " + c.ultimate, NamedTextColor.GRAY);
    }

    public int power(Player p) {
        return p.getPersistentDataContainer().getOrDefault(powerKey, PersistentDataType.INTEGER, START_POWER);
    }

    public void setPower(Player p, int value) {
        p.getPersistentDataContainer().set(powerKey, PersistentDataType.INTEGER,
                Math.max(0, Math.min(MAX_POWER, value)));
    }

    public boolean passive(Player p, PlayerClass c) {
        return classOf(p) == c && power(p) >= START_POWER;
    }

    public boolean ult(Player p, PlayerClass c) {
        return classOf(p) == c && power(p) >= MAX_POWER;
    }

    public PlayerClass randomNormalClass(PlayerClass not) {
        List<PlayerClass> pool = new ArrayList<>();
        for (PlayerClass c : PlayerClass.values()) if (!c.exclusive && c != not) pool.add(c);
        return pool.get(ThreadLocalRandom.current().nextInt(pool.size()));
    }

    // ---- cooldowns (persisted, so relogging does not reset them) ----

    public long remaining(Player p, String name) {
        PersistentDataContainer data = p.getPersistentDataContainer();
        long until = data.getOrDefault(new NamespacedKey(this, "cd_" + name), PersistentDataType.LONG, 0L);
        return Math.max(0, until - System.currentTimeMillis());
    }

    public void cooldown(Player p, String name, double seconds) {
        p.getPersistentDataContainer().set(new NamespacedKey(this, "cd_" + name), PersistentDataType.LONG,
                System.currentTimeMillis() + (long) (seconds * 1000));
    }

    public double seconds(String path) {
        return getConfig().getDouble(path);
    }

    // ---- custom items ----

    private ItemStack custom(Material material, String id, String name, String lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text(name, NamedTextColor.LIGHT_PURPLE));
        meta.lore(List.of(Component.text(lore, NamedTextColor.GRAY)));
        meta.setEnchantmentGlintOverride(true);
        meta.getPersistentDataContainer().set(itemKey, PersistentDataType.STRING, id);
        item.setItemMeta(meta);
        return item;
    }

    public ItemStack powerOrb() {
        return custom(Material.HEART_OF_THE_SEA, "orb", "Power Orb", "Right-click to gain 1 power");
    }

    public ItemStack rerollItem() {
        return custom(Material.ECHO_SHARD, "reroll", "Class Reroll", "Right-click for a different class");
    }

    public ItemStack classItem(PlayerClass c) {
        return custom(Material.NETHER_STAR, "class:" + c.name(), c.title() + " Class",
                "Exclusive. Right-click to claim");
    }

    public String itemId(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return null;
        return item.getItemMeta().getPersistentDataContainer().get(itemKey, PersistentDataType.STRING);
    }

    public void give(Player p, ItemStack item) {
        for (ItemStack left : p.getInventory().addItem(item).values()) drop(p, left);
    }

    public void drop(Player p, ItemStack item) {
        Item dropped = p.getWorld().dropItem(p.getLocation(), item);
        dropped.setPickupDelay(40);
        if (itemId(item) != null) {
            dropped.setUnlimitedLifetime(true);
            dropped.setInvulnerable(true);
        }
    }

    public static void msg(CommandSender to, String text, NamedTextColor colour) {
        to.sendMessage(Component.text(text, colour));
    }

    // ---- commands ----

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String name = command.getName();
        // Admin commands also work from the server console.
        if (name.equals("setclass")) return setClassCommand(sender, args);
        if (name.equals("classgive")) return giveCommand(sender, args);
        if (name.equals("power") && args.length > 0) return setPowerCommand(sender, args);
        if (!(sender instanceof Player p)) {
            msg(sender, "Players only.", NamedTextColor.RED);
            return true;
        }
        initialise(p);
        switch (name) {
            case "ultimate" -> abilities.activate(p);
            case "power" -> {
                PlayerClass c = classOf(p);
                msg(p, c.title() + " | Power " + power(p) + "/" + MAX_POWER, NamedTextColor.GOLD);
                msg(p, "Passive (2): " + c.passive, NamedTextColor.GRAY);
                msg(p, "Ultimate (4): " + c.ultimate, NamedTextColor.GRAY);
            }
            case "withdraw" -> {
                if (args.length != 1 || !args[0].matches("[1-4]")) return false;
                int amount = Integer.parseInt(args[0]);
                if (rules.inCombat(p)) msg(p, "Not while in combat.", NamedTextColor.RED);
                else if (amount > power(p)) msg(p, "You only have " + power(p) + " power.", NamedTextColor.RED);
                else {
                    setPower(p, power(p) - amount);
                    ItemStack orbs = powerOrb();
                    orbs.setAmount(amount);
                    give(p, orbs);
                    msg(p, "Withdrew " + amount + ". Power: " + power(p), NamedTextColor.YELLOW);
                }
            }
            case "withdrawclass" -> {
                PlayerClass c = classOf(p);
                if (!c.exclusive) msg(p, "You don't have an exclusive class.", NamedTextColor.RED);
                else {
                    setClass(p, randomNormalClass(null));
                    give(p, classItem(c));
                }
            }
            case "mauler" -> {
                if (args.length != 1) return false;
                abilities.enchantMace(p, args[0]);
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    private Player online(CommandSender sender, String name) {
        Player target = Bukkit.getPlayerExact(name);
        if (target == null) msg(sender, "Player not online.", NamedTextColor.RED);
        else initialise(target);
        return target;
    }

    private boolean setPowerCommand(CommandSender sender, String[] args) {
        if (!sender.hasPermission("powerclasses.admin")) {
            msg(sender, "Only OPs can set power. Use /power to view yours.", NamedTextColor.RED);
            return true;
        }
        if (args.length != 3 || !args[0].equalsIgnoreCase("set") || !args[1].matches("[0-4]")) return false;
        Player target = online(sender, args[2]);
        if (target == null) return true;
        setPower(target, Integer.parseInt(args[1]));
        msg(sender, target.getName() + " now has " + power(target) + " power.", NamedTextColor.GREEN);
        msg(target, "Your power was set to " + power(target) + ".", NamedTextColor.YELLOW);
        return true;
    }

    private boolean setClassCommand(CommandSender sender, String[] args) {
        if (!sender.hasPermission("powerclasses.admin")) return true;
        if (args.length != 2) return false;
        PlayerClass c = PlayerClass.parse(args[0]);
        if (c == null) return false;
        Player target = online(sender, args[1]);
        if (target == null) return true;
        setClass(target, c);
        msg(sender, target.getName() + " is now " + c.title() + ".", NamedTextColor.GREEN);
        return true;
    }

    private boolean giveCommand(CommandSender sender, String[] args) {
        if (!sender.hasPermission("powerclasses.admin")) return true;
        if (args.length != 2) return false;
        String wanted = args[0].toLowerCase(java.util.Locale.ROOT);
        PlayerClass c = PlayerClass.parse(wanted);
        ItemStack item = switch (wanted) {
            case "reroll" -> rerollItem();
            case "orb" -> powerOrb();
            default -> c != null && c.exclusive ? classItem(c) : null;
        };
        if (item == null) return false;
        Player target = online(sender, args[1]);
        if (target == null) return true;
        if (c != null && hasExclusive(target)) {
            msg(sender, target.getName() + " already has an exclusive class or class item.", NamedTextColor.RED);
            return true;
        }
        give(target, item);
        msg(sender, "Gave " + wanted + " to " + target.getName() + ".", NamedTextColor.GREEN);
        return true;
    }

    private boolean hasExclusive(Player p) {
        if (classOf(p).exclusive) return true;
        for (ItemStack item : p.getInventory().getContents()) {
            String id = itemId(item);
            if (id != null && id.startsWith("class:")) return true;
        }
        return false;
    }
}
