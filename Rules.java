package me.powerclasses;

import com.destroystokyo.paper.event.player.PlayerLaunchProjectileEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.EnderPearl;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityToggleGlideEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Power, items, inventory limits and combat restrictions. */
public final class Rules implements Listener {
    private final PowerClasses plugin;
    private final Abilities abilities;
    private final Map<UUID, Long> combatUntil = new HashMap<>();
    private final Map<UUID, UUID> lastAttacker = new HashMap<>();
    private final Set<UUID> combatLoggers = new HashSet<>();

    Rules(PowerClasses plugin, Abilities abilities) {
        this.plugin = plugin;
        this.abilities = abilities;
    }

    boolean inCombat(Player p) {
        return combatUntil.getOrDefault(p.getUniqueId(), 0L) > System.currentTimeMillis();
    }

    private void tag(Player p) {
        if (!inCombat(p)) PowerClasses.msg(p, "You are in combat. Do not log out.", NamedTextColor.RED);
        combatUntil.put(p.getUniqueId(),
                System.currentTimeMillis() + (long) (plugin.seconds("combat-tag") * 1000));
        if (p.isGliding()) p.setGliding(false);
    }

    static Player attackerOf(Entity damager) {
        if (damager instanceof Player p) return p;
        if (damager instanceof Projectile pr && pr.getShooter() instanceof Player p) return p;
        return null;
    }

    // Runs before the abilities, so a reflected (cancelled) hit still counts as combat.
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onCombat(EntityDamageByEntityEvent e) {
        Player attacker = attackerOf(e.getDamager());
        if (attacker == null || !(e.getEntity() instanceof Player victim) || attacker.equals(victim)) return;
        tag(attacker);
        tag(victim);
        lastAttacker.put(victim.getUniqueId(), attacker.getUniqueId());
    }

    @EventHandler
    public void onPearl(PlayerLaunchProjectileEvent e) {
        if (e.getProjectile() instanceof EnderPearl && inCombat(e.getPlayer())) {
            e.setCancelled(true);
            PowerClasses.msg(e.getPlayer(), "No ender pearls in combat.", NamedTextColor.RED);
        }
    }

    @EventHandler
    public void onGlide(EntityToggleGlideEvent e) {
        if (e.isGliding() && e.getEntity() instanceof Player p && inCombat(p)) e.setCancelled(true);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        plugin.initialise(e.getPlayer());
        long mace = plugin.remaining(e.getPlayer(), "mace");
        if (mace > 0) e.getPlayer().setCooldown(Material.MACE, (int) (mace / 50));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        boolean punish = inCombat(p) && !p.isDead() && !Bukkit.isStopping()
                && e.getReason() != PlayerQuitEvent.QuitReason.KICKED;
        if (punish) {
            combatLoggers.add(p.getUniqueId());
            p.setHealth(0); // fires the death event below
            Bukkit.broadcast(net.kyori.adventure.text.Component.text(
                    p.getName() + " logged out in combat.", NamedTextColor.RED));
        }
        abilities.cleanup(p);
        combatUntil.remove(p.getUniqueId());
        lastAttacker.remove(p.getUniqueId());
        combatLoggers.remove(p.getUniqueId());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent e) {
        Player p = e.getPlayer();
        abilities.revertDrops(e.getDrops());
        if (e.getKeepInventory()) abilities.cleanup(p);
        boolean byPlayer = p.getKiller() != null && !p.getKiller().equals(p);
        if (combatLoggers.contains(p.getUniqueId())) byPlayer = lastAttacker.containsKey(p.getUniqueId());
        if (byPlayer && plugin.power(p) > 0) {
            plugin.setPower(p, plugin.power(p) - 1);
            plugin.drop(p, plugin.powerOrb());
            PowerClasses.msg(p, "You lost 1 power. Power: " + plugin.power(p), NamedTextColor.RED);
        }
        combatUntil.remove(p.getUniqueId());
        lastAttacker.remove(p.getUniqueId());
    }

    @EventHandler
    public void onUse(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        ItemStack item = e.getItem();
        String id = plugin.itemId(item);
        if (id == null) return;
        e.setCancelled(true);
        if (e.getHand() != EquipmentSlot.HAND && e.getHand() != EquipmentSlot.OFF_HAND) return;
        Player p = e.getPlayer();
        plugin.initialise(p);
        PlayerClass current = plugin.classOf(p);

        if (id.equals("orb")) {
            if (plugin.power(p) >= PowerClasses.MAX_POWER) {
                PowerClasses.msg(p, "Your power is already maxed.", NamedTextColor.RED);
                return;
            }
            item.subtract();
            plugin.setPower(p, plugin.power(p) + 1);
            PowerClasses.msg(p, "Power: " + plugin.power(p), NamedTextColor.GREEN);
        } else if (id.equals("reroll")) {
            if (current.exclusive) {
                PowerClasses.msg(p, "Use /withdrawclass first.", NamedTextColor.RED);
                return;
            }
            item.subtract();
            plugin.setClass(p, plugin.randomNormalClass(current));
        } else if (id.startsWith("class:")) {
            PlayerClass wanted = PlayerClass.parse(id.substring(6));
            if (wanted == null) return;
            if (current.exclusive) {
                PowerClasses.msg(p, "You already have an exclusive class.", NamedTextColor.RED);
                return;
            }
            item.subtract();
            plugin.setClass(p, wanted);
        }
    }

    // Custom items must not be used up as crafting ingredients.
    @EventHandler
    public void onCraft(PrepareItemCraftEvent e) {
        for (ItemStack item : e.getInventory().getMatrix()) {
            if (plugin.itemId(item) != null) {
                e.getInventory().setResult(null);
                return;
            }
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onCrafter(CrafterCraftEvent e) {
        if (e.getBlock().getState() instanceof org.bukkit.block.Container c) {
            for (ItemStack item : c.getInventory().getContents()) {
                if (plugin.itemId(item) != null) e.setCancelled(true);
            }
        }
    }

    private boolean isExclusiveItem(ItemStack item) {
        String id = plugin.itemId(item);
        return id != null && id.startsWith("class:");
    }

    @EventHandler(ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent e) {
        if (!(e.getEntity() instanceof Player p)) return;
        ItemStack item = e.getItem().getItemStack();
        boolean totem = item.getType() == Material.TOTEM_OF_UNDYING;
        boolean exclusive = isExclusiveItem(item);
        if (!totem && !exclusive) return;
        PlayerClass c = plugin.classOf(p);
        if (exclusive && (item.getAmount() > 1 || (c != null && c.exclusive))) e.setCancelled(true);
        for (ItemStack held : p.getInventory().getContents()) {
            if (held == null) continue;
            if (totem && held.getType() == Material.TOTEM_OF_UNDYING) e.setCancelled(true);
            if (exclusive && isExclusiveItem(held)) e.setCancelled(true);
        }
    }

    /** One totem; one exclusive class, counting both the active class and class items. */
    void enforceLimits(Player p) {
        PlayerInventory inv = p.getInventory();
        PlayerClass c = plugin.classOf(p);
        int totems = 0;
        int exclusives = c != null && c.exclusive ? 1 : 0;
        for (int slot = 0; slot < inv.getSize(); slot++) {
            ItemStack item = inv.getItem(slot);
            if (item == null || item.isEmpty()) continue;
            boolean totem = item.getType() == Material.TOTEM_OF_UNDYING;
            if (!totem && !isExclusiveItem(item)) continue;
            int used = totem ? totems : exclusives;
            int keep = Math.min(item.getAmount(), Math.max(0, 1 - used));
            if (totem) totems += keep;
            else exclusives += keep;
            if (keep == item.getAmount()) continue;
            ItemStack extra = item.clone();
            extra.setAmount(item.getAmount() - keep);
            if (keep == 0) inv.setItem(slot, null);
            else {
                item.setAmount(keep);
                inv.setItem(slot, item);
            }
            plugin.drop(p, extra);
        }
    }
}
