package me.powerclasses;

import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.GameMode;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.Block;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

public final class Abilities implements Listener {
    private static final class Combo {
        UUID target;
        int hits;
        long lastHit;
        long critUntil;
    }

    private final PowerClasses plugin;
    private final NamespacedKey upgradedKey, maulerKey, arrowKey, axeKey;
    private final Map<UUID, Combo> combos = new HashMap<>();
    private final Map<String, Long> exchanges = new HashMap<>();
    private final Map<UUID, Float> charge = new HashMap<>();
    private final Map<UUID, Float> fall = new HashMap<>();
    private final Map<UUID, Long> stunned = new HashMap<>();
    private final Set<UUID> beaming = new HashSet<>();
    private boolean synthetic; // true while the plugin itself is dealing damage

    Abilities(PowerClasses plugin) {
        this.plugin = plugin;
        upgradedKey = new NamespacedKey(plugin, "upgraded_armour");
        maulerKey = new NamespacedKey(plugin, "mauler_enchant");
        arrowKey = new NamespacedKey(plugin, "bonus_arrow");
        axeKey = new NamespacedKey(plugin, "reaper_axe_speed");
    }

    private static long now() {
        return System.currentTimeMillis();
    }

    private boolean isStunned(Entity e) {
        return stunned.getOrDefault(e.getUniqueId(), 0L) > now();
    }

    // ------------------------------------------------------------ repeating tick

    void tick(Player p) {
        if (plugin.classOf(p) == null) return;

        if (plugin.passive(p, PlayerClass.JUGGERNAUT)) {
            PotionEffect res = p.getPotionEffect(PotionEffectType.RESISTANCE);
            if (res == null) {
                p.addPotionEffect(new PotionEffect(PotionEffectType.RESISTANCE,
                        PotionEffect.INFINITE_DURATION, 0, true, false, true));
            }
        } else {
            removeResistance(p);
        }

        if (plugin.ult(p, PlayerClass.ASSASSIN) && p.hasPotionEffect(PotionEffectType.INVISIBILITY)) {
            p.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 30, 2, true, false, true));
        }

        updateArmour(p);
        updateMaces(p);
        updateAxe(p);
    }

    private void removeResistance(Player p) {
        PotionEffect res = p.getPotionEffect(PotionEffectType.RESISTANCE);
        if (res != null && res.isInfinite() && res.getAmplifier() == 0) {
            p.removePotionEffect(PotionEffectType.RESISTANCE);
        }
    }

    /** Remove everything temporary: used on quit, class change and shutdown. */
    void cleanup(Player p) {
        removeResistance(p);
        AttributeInstance speed = p.getAttribute(Attribute.ATTACK_SPEED);
        if (speed != null) speed.removeModifier(axeKey);
        PlayerInventory inv = p.getInventory();
        for (int slot = 0; slot < inv.getSize(); slot++) {
            ItemStack item = inv.getItem(slot);
            if (isUpgraded(item)) inv.setItem(slot, downgrade(item));
        }
        combos.remove(p.getUniqueId());
        charge.remove(p.getUniqueId());
        fall.remove(p.getUniqueId());
        beaming.remove(p.getUniqueId());
    }

    // ------------------------------------------------------------ Juggernaut armour

    private boolean isUpgraded(ItemStack item) {
        return item != null && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(upgradedKey, PersistentDataType.BYTE);
    }

    private static Material netheriteFor(Material m) {
        return switch (m) {
            case DIAMOND_HELMET -> Material.NETHERITE_HELMET;
            case DIAMOND_CHESTPLATE -> Material.NETHERITE_CHESTPLATE;
            case DIAMOND_LEGGINGS -> Material.NETHERITE_LEGGINGS;
            case DIAMOND_BOOTS -> Material.NETHERITE_BOOTS;
            default -> null;
        };
    }

    private static Material diamondFor(Material m) {
        return switch (m) {
            case NETHERITE_HELMET -> Material.DIAMOND_HELMET;
            case NETHERITE_CHESTPLATE -> Material.DIAMOND_CHESTPLATE;
            case NETHERITE_LEGGINGS -> Material.DIAMOND_LEGGINGS;
            case NETHERITE_BOOTS -> Material.DIAMOND_BOOTS;
            default -> m;
        };
    }

    private ItemStack downgrade(ItemStack item) {
        ItemStack out = item.withType(diamondFor(item.getType()));
        ItemMeta meta = out.getItemMeta();
        meta.getPersistentDataContainer().remove(upgradedKey);
        if (meta instanceof Damageable d) {
            d.setDamage(Math.min(d.getDamage(), out.getType().getMaxDurability() - 1));
        }
        out.setItemMeta(meta);
        return out;
    }

    private void updateArmour(Player p) {
        boolean eligible = plugin.ult(p, PlayerClass.JUGGERNAUT);
        PlayerInventory inv = p.getInventory();
        ItemStack[] armour = inv.getArmorContents();
        boolean changed = false;
        for (int i = 0; i < armour.length; i++) {
            ItemStack item = armour[i];
            if (item == null) continue;
            Material upgrade = netheriteFor(item.getType());
            if (eligible && upgrade != null) {
                ItemStack out = item.withType(upgrade);
                ItemMeta meta = out.getItemMeta();
                meta.getPersistentDataContainer().set(upgradedKey, PersistentDataType.BYTE, (byte) 1);
                out.setItemMeta(meta);
                armour[i] = out;
                changed = true;
            } else if (!eligible && isUpgraded(item)) {
                armour[i] = downgrade(item);
                changed = true;
            }
        }
        if (changed) inv.setArmorContents(armour);

        // Upgraded pieces taken off turn back into diamond.
        ItemStack[] storage = inv.getStorageContents();
        for (int i = 0; i < storage.length; i++) {
            if (isUpgraded(storage[i])) inv.setItem(i, downgrade(storage[i]));
        }
        if (isUpgraded(inv.getItemInOffHand())) inv.setItemInOffHand(downgrade(inv.getItemInOffHand()));
        if (isUpgraded(p.getItemOnCursor())) p.setItemOnCursor(downgrade(p.getItemOnCursor()));
    }

    void revertDrops(List<ItemStack> drops) {
        for (int i = 0; i < drops.size(); i++) {
            if (isUpgraded(drops.get(i))) drops.set(i, downgrade(drops.get(i)));
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onDropArmour(PlayerDropItemEvent e) {
        ItemStack item = e.getItemDrop().getItemStack();
        if (isUpgraded(item)) e.getItemDrop().setItemStack(downgrade(item));
    }

    // ------------------------------------------------------------ Mauler enchants

    void enchantMace(Player p, String choice) {
        Enchantment wanted = choice.equalsIgnoreCase("breach") ? Enchantment.BREACH
                : choice.equalsIgnoreCase("density") ? Enchantment.DENSITY : null;
        ItemStack mace = p.getInventory().getItemInMainHand();
        if (!plugin.passive(p, PlayerClass.MAULER) || wanted == null || mace.getType() != Material.MACE) {
            PowerClasses.msg(p, "Needs Mauler with 2+ power, a held mace, and breach or density.", NamedTextColor.RED);
            return;
        }
        ItemMeta meta = mace.getItemMeta();
        String ours = meta.getPersistentDataContainer().get(maulerKey, PersistentDataType.STRING);
        boolean natural = (ours == null && (meta.hasEnchant(Enchantment.BREACH) || meta.hasEnchant(Enchantment.DENSITY)));
        if (natural) {
            PowerClasses.msg(p, "This mace already has Breach or Density.", NamedTextColor.RED);
            return;
        }
        meta.removeEnchant(Enchantment.BREACH);
        meta.removeEnchant(Enchantment.DENSITY);
        meta.addEnchant(wanted, 2, true);
        meta.getPersistentDataContainer().set(maulerKey, PersistentDataType.STRING, choice.toLowerCase(Locale.ROOT));
        mace.setItemMeta(meta);
        PowerClasses.msg(p, "Mace enchanted.", NamedTextColor.GREEN);
    }

    /** The class enchant disappears if anyone other than an active Mauler holds the mace. */
    private void updateMaces(Player p) {
        if (plugin.passive(p, PlayerClass.MAULER)) return;
        for (ItemStack item : p.getInventory().getContents()) {
            if (item == null || item.getType() != Material.MACE || !item.hasItemMeta()) continue;
            ItemMeta meta = item.getItemMeta();
            String ours = meta.getPersistentDataContainer().get(maulerKey, PersistentDataType.STRING);
            if (ours == null) continue;
            meta.removeEnchant(ours.equals("breach") ? Enchantment.BREACH : Enchantment.DENSITY);
            meta.getPersistentDataContainer().remove(maulerKey);
            item.setItemMeta(meta);
        }
    }

    // ------------------------------------------------------------ Reaper axe speed

    private void updateAxe(Player p) {
        AttributeInstance speed = p.getAttribute(Attribute.ATTACK_SPEED);
        if (speed == null) return;
        // Swords attack at 1.6. These are the amounts each axe is missing.
        double bonus = !plugin.ult(p, PlayerClass.REAPER) ? 0
                : switch (p.getInventory().getItemInMainHand().getType()) {
                    case WOODEN_AXE, STONE_AXE, COPPER_AXE -> 0.8;
                    case IRON_AXE -> 0.7;
                    case GOLDEN_AXE, DIAMOND_AXE, NETHERITE_AXE -> 0.6;
                    default -> 0;
                };
        AttributeModifier current = speed.getModifier(axeKey);
        if (current != null && current.getAmount() == bonus) return;
        if (current != null) speed.removeModifier(axeKey);
        if (bonus > 0) {
            speed.addTransientModifier(new AttributeModifier(axeKey, bonus,
                    AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.ANY));
        }
    }

    // ------------------------------------------------------------ attacking

    @EventHandler(ignoreCancelled = true)
    public void onPreAttack(PrePlayerAttackEntityEvent e) {
        Player p = e.getPlayer();
        if (isStunned(p)) {
            e.setCancelled(true);
            return;
        }
        if (p.getInventory().getItemInMainHand().getType() == Material.MACE
                && e.getAttacked() instanceof LivingEntity) {
            long left = plugin.remaining(p, "mace");
            if (left > 0) {
                e.setCancelled(true);
                p.sendActionBar(Component.text("Mace cooldown: " + (left + 999) / 1000 + "s", NamedTextColor.RED));
                return;
            }
        }
        // Read these now: the game resets them as the hit is processed.
        charge.put(p.getUniqueId(), p.getAttackCooldown());
        fall.put(p.getUniqueId(), p.getFallDistance());
    }

    private void startMaceCooldown(Player p) {
        double s = plugin.seconds(plugin.passive(p, PlayerClass.MAULER) ? "mauler-mace-cooldown" : "mace-cooldown");
        plugin.cooldown(p, "mace", s);
        p.setCooldown(Material.MACE, (int) (s * 20));
    }

    private static String pair(Entity a, Entity b) {
        String x = a.getUniqueId().toString(), y = b.getUniqueId().toString();
        return x.compareTo(y) < 0 ? x + y : y + x;
    }

    /** Damage bonuses. */
    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onBoost(EntityDamageByEntityEvent e) {
        if (synthetic) return;

        if (e.getDamager() instanceof Trident t && t.getShooter() instanceof Player thrower
                && plugin.passive(thrower, PlayerClass.ATHERIAL)) {
            e.setDamage(Math.max(e.getDamage(), 11.0));
            disableShield(e.getEntity());
            return;
        }

        if (!(e.getDamager() instanceof Player p) || !(e.getEntity() instanceof LivingEntity target)) return;
        if (e.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK) return;
        float strength = charge.getOrDefault(p.getUniqueId(), 1f);
        Material weapon = p.getInventory().getItemInMainHand().getType();

        if (weapon == Material.TRIDENT && plugin.passive(p, PlayerClass.ATHERIAL)) {
            // Trident 9 -> netherite sword with Sharpness V 11.
            e.setDamage(e.getDamage() + 2.0 * strength * (e.isCritical() ? 1.5 : 1));
            disableShield(target);
        }

        if (plugin.passive(p, PlayerClass.ASSASSIN)) {
            Combo combo = combos.get(p.getUniqueId());
            if (combo != null && combo.critUntil > now() && !e.isCritical()) {
                e.setDamage(e.getDamage() * 1.5);
                target.getWorld().spawnParticle(Particle.CRIT, target.getLocation().add(0, 1, 0), 20);
            }
        }

        if (target instanceof Player && plugin.ult(p, PlayerClass.ASSASSIN)
                && p.hasPotionEffect(PotionEffectType.INVISIBILITY)
                && plugin.remaining(p, "assassin") == 0
                && exchanges.getOrDefault(pair(p, target), 0L) < now()) {
            e.setDamage(e.getDamage() * 2);
            plugin.cooldown(p, "assassin", plugin.seconds("assassin.double-damage-cooldown"));
            p.sendActionBar(Component.text("Double damage!", NamedTextColor.DARK_PURPLE));
        }
    }

    private void disableShield(Entity target) {
        if (target instanceof Player v && v.isBlocking()) {
            v.setCooldown(Material.SHIELD, 100);
            v.clearActiveItem();
        }
    }

    /** Juggernaut: the hit goes back to the attacker. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onReflect(EntityDamageByEntityEvent e) {
        if (synthetic || !(e.getEntity() instanceof Player victim) || !plugin.ult(victim, PlayerClass.JUGGERNAUT)) return;
        LivingEntity attacker = null;
        if (e.getDamager() instanceof LivingEntity l) attacker = l;
        else if (e.getDamager() instanceof Projectile pr && pr.getShooter() instanceof LivingEntity l) attacker = l;
        if (attacker == null || attacker.equals(victim) || plugin.remaining(victim, "reflect") > 0) return;

        double amount = e.getDamage();
        LivingEntity back = attacker;
        e.setCancelled(true);
        plugin.cooldown(victim, "reflect", plugin.seconds("juggernaut.reflect-cooldown"));
        if (e.getDamager() instanceof Player p && p.getInventory().getItemInMainHand().getType() == Material.MACE) {
            startMaceCooldown(p);
        }
        victim.sendActionBar(Component.text("Hit reflected!", NamedTextColor.GOLD));
        plugin.getServer().getScheduler().runTask(plugin, () -> hurt(back, amount, victim));
    }

    private void hurt(LivingEntity target, double amount, Player source) {
        if (target.isDead() || !target.isValid()) return;
        synthetic = true;
        try {
            target.damage(amount, source);
        } finally {
            synthetic = false;
        }
    }

    /** Effects of a hit that actually landed. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onLanded(EntityDamageByEntityEvent e) {
        if (synthetic) return;
        Player p = Rules.attackerOf(e.getDamager());
        if (p == null || !(e.getEntity() instanceof LivingEntity target) || p.equals(target)) return;

        // Being hit breaks your own combo.
        if (target instanceof Player v) {
            Combo theirs = combos.get(v.getUniqueId());
            if (theirs != null) theirs.hits = 0;
            exchanges.put(pair(p, v), now() + (long) (plugin.seconds("assassin.exchange-reset") * 1000));
        }

        if (!(e.getDamager() instanceof Player) || e.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK) return;
        Material weapon = p.getInventory().getItemInMainHand().getType();
        float strength = charge.getOrDefault(p.getUniqueId(), 1f);

        if (plugin.passive(p, PlayerClass.ASSASSIN) && strength >= 0.85f) {
            Combo c = combos.computeIfAbsent(p.getUniqueId(), k -> new Combo());
            boolean continues = target.getUniqueId().equals(c.target)
                    && now() - c.lastHit <= plugin.seconds("assassin.combo-window") * 1000;
            c.hits = continues ? c.hits + 1 : 1;
            c.target = target.getUniqueId();
            c.lastHit = now();
            if (c.hits >= 3 && c.critUntil <= now()) {
                c.critUntil = now() + (long) (plugin.seconds("assassin.crit-duration") * 1000);
                c.hits = 0;
                p.sendActionBar(Component.text("Combo! Crits active", NamedTextColor.RED));
            }
        }

        // Charge check stops spam-clicking from shredding armour.
        if (target instanceof Player v && plugin.passive(p, PlayerClass.REAPER) && strength >= 0.85f) {
            for (EquipmentSlot slot : new EquipmentSlot[]{EquipmentSlot.HEAD, EquipmentSlot.CHEST,
                    EquipmentSlot.LEGS, EquipmentSlot.FEET}) {
                ItemStack piece = v.getInventory().getItem(slot);
                if (piece != null && !piece.isEmpty() && piece.getType().getMaxDurability() > 0) {
                    v.damageItemStack(slot, ThreadLocalRandom.current().nextInt(1, 5));
                }
            }
        }

        if (weapon == Material.MACE) {
            float height = fall.getOrDefault(p.getUniqueId(), 0f);
            startMaceCooldown(p);
            if (target instanceof Player v && plugin.ult(p, PlayerClass.MAULER) && height >= 5) {
                double s = 2 + 0.5 * Math.floor(height - 5);
                double max = plugin.seconds("mauler.max-stun");
                if (max > 0) s = Math.min(s, max);
                stunned.put(v.getUniqueId(), now() + (long) (s * 1000));
                v.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, (int) (s * 20), 6, false, false, true));
                v.clearActiveItem();
                v.sendActionBar(Component.text("Stunned for " + s + "s", NamedTextColor.RED));
            }
        }
    }

    // ------------------------------------------------------------ stun

    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        if (!isStunned(e.getPlayer())) return;
        Location from = e.getFrom(), to = e.getTo();
        // Allow looking around and falling, but not walking or jumping.
        if (from.getX() != to.getX() || from.getZ() != to.getZ() || to.getY() > from.getY()) {
            Location held = to.clone();
            held.setX(from.getX());
            held.setZ(from.getZ());
            held.setY(Math.min(from.getY(), to.getY()));
            e.setTo(held);
        }
    }

    @EventHandler
    public void onStunnedUse(PlayerInteractEvent e) {
        if (isStunned(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler
    public void onDeathClearsStun(PlayerDeathEvent e) {
        stunned.remove(e.getPlayer().getUniqueId());
        combos.remove(e.getPlayer().getUniqueId());
    }

    // ------------------------------------------------------------ Sharpshooter

    private void markArrow(AbstractArrow arrow) {
        arrow.getPersistentDataContainer().set(arrowKey, PersistentDataType.BYTE, (byte) 1);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onShoot(EntityShootBowEvent e) {
        if (!(e.getEntity() instanceof Player p) || !plugin.passive(p, PlayerClass.SHARPSHOOTER)) return;
        if (!(e.getProjectile() instanceof AbstractArrow first)) return; // not fireworks
        markArrow(first);
        Vector velocity = first.getVelocity().clone()
                .add(new Vector(random(0.08), random(0.08), random(0.08)));
        Class<? extends AbstractArrow> type = first instanceof SpectralArrow ? SpectralArrow.class : Arrow.class;
        AbstractArrow second = p.launchProjectile(type, velocity);
        if (e.getConsumable() != null) {
            ItemStack ammo = e.getConsumable().clone();
            ammo.setAmount(1);
            second.setItemStack(ammo);
        }
        second.setCritical(first.isCritical());
        second.setDamage(first.getDamage());
        second.setFireTicks(first.getFireTicks());
        second.setPickupStatus(AbstractArrow.PickupStatus.DISALLOWED);
        markArrow(second);
    }

    private static double random(double spread) {
        return ThreadLocalRandom.current().nextDouble(-spread, spread);
    }

    // Without this the second arrow bounces off during the brief post-hit immunity.
    @EventHandler(ignoreCancelled = true)
    public void onArrowHit(ProjectileHitEvent e) {
        if (e.getHitEntity() instanceof LivingEntity target
                && e.getEntity().getPersistentDataContainer().has(arrowKey, PersistentDataType.BYTE)) {
            target.setNoDamageTicks(0);
        }
    }

    private void beam(Player p) {
        int total = (int) (plugin.seconds("sharpshooter.beam-duration") * 20);
        beaming.add(p.getUniqueId());
        new BukkitRunnable() {
            int age;

            @Override
            public void run() {
                if (age >= total || !p.isOnline() || p.isDead() || !beaming.contains(p.getUniqueId())
                        || !plugin.ult(p, PlayerClass.SHARPSHOOTER)) {
                    beaming.remove(p.getUniqueId());
                    plugin.cooldown(p, "beam", plugin.seconds("sharpshooter.beam-cooldown"));
                    cancel();
                    return;
                }
                Arrow arrow = p.launchProjectile(Arrow.class, p.getEyeLocation().getDirection().multiply(3.5));
                arrow.setDamage(plugin.seconds("sharpshooter.beam-arrow-damage"));
                arrow.setPickupStatus(AbstractArrow.PickupStatus.DISALLOWED);
                markArrow(arrow);
                plugin.getServer().getScheduler().runTaskLater(plugin, arrow::remove, 60L);
                age += 4;
            }
        }.runTaskTimer(plugin, 0L, 4L);
    }

    // ------------------------------------------------------------ Void

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onLowHealth(EntityDamageEvent e) {
        if (!(e.getEntity() instanceof Player p) || !plugin.passive(p, PlayerClass.VOID)) return;
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (!p.isOnline() || p.isDead() || p.getHealth() >= 6 || plugin.remaining(p, "escape") > 0) return;
            plugin.cooldown(p, "escape", plugin.seconds("void.escape-cooldown"));
            randomTeleport(p);
            p.addPotionEffect(new PotionEffect(PotionEffectType.REGENERATION, 400, 1));
            p.addPotionEffect(new PotionEffect(PotionEffectType.ABSORPTION, 2400, 3));
            p.addPotionEffect(new PotionEffect(PotionEffectType.RESISTANCE, 6000, 0));
            p.addPotionEffect(new PotionEffect(PotionEffectType.FIRE_RESISTANCE, 6000, 0));
        });
    }

    private void randomTeleport(Player p) {
        ThreadLocalRandom r = ThreadLocalRandom.current();
        Location start = p.getLocation();
        for (int attempt = 0; attempt < 32; attempt++) {
            Location to = start.clone().add(r.nextDouble(-8, 8), r.nextInt(-4, 5), r.nextDouble(-8, 8));
            Block feet = to.getBlock();
            Block floor = feet.getRelative(0, -1, 0);
            if (floor.getType().isSolid() && feet.isPassable() && !feet.isLiquid()
                    && feet.getRelative(0, 1, 0).isPassable() && !feet.getRelative(0, 1, 0).isLiquid()
                    && to.getWorld().getWorldBorder().isInside(to)) {
                to.setY(feet.getY());
                p.teleport(to);
                return;
            }
        }
    }

    // ------------------------------------------------------------ ultimates

    /** Sneak + swap-hands (default: Shift + F). */
    @EventHandler(ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent e) {
        Player p = e.getPlayer();
        if (!p.isSneaking()) return;
        PlayerClass c = plugin.classOf(p);
        if (c == PlayerClass.SHARPSHOOTER || c == PlayerClass.ATHERIAL || c == PlayerClass.VOID) {
            e.setCancelled(true);
            activate(p);
        }
    }

    private boolean ready(Player p, String name) {
        long left = plugin.remaining(p, name);
        if (left == 0) return true;
        p.sendActionBar(Component.text("Ultimate ready in " + (left + 999) / 1000 + "s", NamedTextColor.RED));
        return false;
    }

    void activate(Player p) {
        PlayerClass c = plugin.classOf(p);
        if (c == null || p.isDead() || p.getGameMode() == GameMode.SPECTATOR || isStunned(p)) return;
        if (plugin.power(p) < PowerClasses.MAX_POWER) {
            PowerClasses.msg(p, "You need 4 power for your ultimate.", NamedTextColor.RED);
            return;
        }
        switch (c) {
            case SHARPSHOOTER -> {
                if (!beaming.contains(p.getUniqueId()) && ready(p, "beam")) beam(p);
            }
            case ATHERIAL -> {
                if (ready(p, "lightning")) lightning(p);
            }
            case VOID -> {
                if (ready(p, "swap")) swap(p);
            }
            default -> PowerClasses.msg(p, "Your ultimate works automatically.", NamedTextColor.GRAY);
        }
    }

    private void lightning(Player p) {
        plugin.cooldown(p, "lightning", plugin.seconds("atherial.lightning-cooldown"));
        new BukkitRunnable() {
            int strikes;

            @Override
            public void run() {
                if (strikes++ >= 4 || !p.isOnline() || p.isDead()) {
                    cancel();
                    return;
                }
                for (Player other : p.getWorld().getPlayers()) {
                    if (other.equals(p) || other.isDead()
                            || other.getGameMode() == GameMode.CREATIVE || other.getGameMode() == GameMode.SPECTATOR
                            || other.getLocation().distanceSquared(p.getLocation()) > 400) continue;
                    // Visual bolt plus manual damage: no fires, no burnt loot.
                    other.getWorld().strikeLightningEffect(other.getLocation());
                    hurt(other, plugin.seconds("atherial.lightning-damage"), p);
                }
            }
        }.runTaskTimer(plugin, 0L, 11L);
    }

    private void swap(Player p) {
        double range = plugin.seconds("void.swap-range");
        Location eye = p.getEyeLocation();
        RayTraceResult hit = p.getWorld().rayTraceEntities(eye, eye.getDirection(), range, 0.3,
                entity -> entity instanceof Player other && !other.equals(p)
                        && other.getGameMode() != GameMode.SPECTATOR && p.canSee(other) && p.hasLineOfSight(other));
        if (hit == null || !(hit.getHitEntity() instanceof Player target)) {
            p.sendActionBar(Component.text("Look at a player", NamedTextColor.RED));
            return;
        }
        Location mine = p.getLocation(), theirs = target.getLocation();
        p.teleport(theirs);
        target.teleport(mine);
        target.addPotionEffect(new PotionEffect(PotionEffectType.WITHER, 100, 0));
        plugin.cooldown(p, "swap", plugin.seconds("void.swap-cooldown"));
    }
}
