package me.alex4386.plugin.typhon;

import me.alex4386.plugin.typhon.volcano.Volcano;
import me.alex4386.typhon.core.express.Alteration;
import me.alex4386.typhon.core.express.AlterationTable;
import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.gas.GasHazard;
import me.alex4386.typhon.core.geo.EffectRules;
import me.alex4386.typhon.core.geo.WorldEffect;
import me.alex4386.typhon.core.products.Breathing;
import me.alex4386.typhon.core.products.lahar.LaharHarm;
import me.alex4386.typhon.core.products.pdc.PdcHarm;
import me.alex4386.typhon.core.radiant.RadiantField;
import me.alex4386.typhon.core.radiant.RadiantHarm;
import me.alex4386.typhon.core.radiant.RadiantIgnition;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.world.WorldRuntime;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.GameMode;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.EnumMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What the ground's temperature and the gas over it do to players, mobs and items, on the fields
 * the core publishes ({@link FieldView}: lock-free, at most a tick old), and how the effects the
 * core makes near players ({@link WorldEffect}) are shown. Where and when is decided in core
 * ({@link EffectRules}, {@link GasHazard}); this class only applies it. The world settings
 * {@code effects.*} switch each effect off; they never touch the physics.
 *
 * <ul>
 * <li>no snow or ice forms on ground above freezing;
 * <li>a water or powder-snow bucket emptied where the ground boils water boils away;
 * <li>no mob spawns on ground above 50 °C or in gas at the nausea level;
 * <li>once a second, around each player: entities on hot ground catch fire, living things in the gas
 * are sickened or hurt, food dropped on hot ground takes a heat dose until it is cooked, and living
 * things take the dose of the heat radiated at them ({@link RadiantHarm}, {@code effects.radiantHarm}), and the doses
 * of a density current's heat and ash, and its push, while it passes them ({@link PdcHarm}, {@code effects.pdcHarm});
 * <li>each tick, the blocks radiant heat has brought to ignition catch fire where the block still
 * burns ({@link RadiantIgnition}, {@code effects.radiantIgnition}).
 * </ul>
 */
public final class TyphonEffects implements Listener {
    /** How far around a player (blocks) entities are looked at once a second. */
    private static final double REACH = 32;
    /** The heat dose an item has taken (K·s), kept on the item entity. */
    private static NamespacedKey COOK_DOSE;
    private static final Map<Material, Material> COOKED = new EnumMap<>(Material.class);

    static {
        COOKED.put(Material.PORKCHOP, Material.COOKED_PORKCHOP);
        COOKED.put(Material.BEEF, Material.COOKED_BEEF);
        COOKED.put(Material.RABBIT, Material.COOKED_RABBIT);
        COOKED.put(Material.CHICKEN, Material.COOKED_CHICKEN);
        COOKED.put(Material.COD, Material.COOKED_COD);
        COOKED.put(Material.SALMON, Material.COOKED_SALMON);
        COOKED.put(Material.MUTTON, Material.COOKED_MUTTON);
        COOKED.put(Material.POTATO, Material.BAKED_POTATO);
        COOKED.put(Material.KELP, Material.DRIED_KELP);
    }

    private static TyphonEffects listener;
    private static int taskId = -1;
    /** Entities already looked at in this second: two players near one mob do not burn it twice. */
    private static final Set<UUID> seen = ConcurrentHashMap.newKeySet();

    private TyphonEffects() {}

    static synchronized void initialize() {
        COOK_DOSE = new NamespacedKey(TyphonPlugin.plugin, "cook_dose");
        listener = new TyphonEffects();
        Bukkit.getPluginManager().registerEvents(listener, TyphonPlugin.plugin);
        taskId = TyphonScheduler.registerGlobalTask(TyphonEffects::second, 20L);
    }

    static synchronized void shutdown() {
        if (taskId != -1) TyphonScheduler.unregisterTask(taskId);
        taskId = -1;
        if (listener != null) HandlerList.unregisterAll(listener);
        listener = null;
    }

    private static FieldView view(World world) {
        WorldRuntime runtime = TyphonWorlds.opened(world);
        return runtime == null ? null : runtime.view();
    }

    private static SettingsLayer settings(World world) {
        WorldRuntime runtime = TyphonWorlds.opened(world);
        return runtime == null ? null : runtime.settings;
    }

    /** Elevation of a block above the world's datum (m), by the scale of the nearest volcano; the datum where there is none. */
    private static double elevationM(Block block) {
        Volcano near = TyphonWorlds.nearestVolcano(block);
        return near == null ? 0 : near.core.scale().elevationM(block.getY());
    }

    /** Blocks an entity at y stands above the surface of its column (negative: in a cave or a pit). */
    private static int aboveSurface(World world, int x, int y, int z) {
        return y - (world.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES) + 1);
    }

    // ---- events ----

    /** No snow or ice forms on warm ground (the state being formed is checked, not the old block). */
    @EventHandler(ignoreCancelled = true)
    public void onSnowForm(BlockFormEvent event) {
        Material formed = event.getNewState().getType();
        if (formed != Material.SNOW && formed != Material.SNOW_BLOCK && formed != Material.ICE && formed != Material.POWDER_SNOW) return;
        Block block = event.getBlock();
        FieldView view = view(block.getWorld());
        if (view != null && EffectRules.melts(view.groundC(block.getX(), block.getZ()))) event.setCancelled(true);
    }

    /** Water poured onto ground hotter than its boiling point boils away. */
    @EventHandler(ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        Material bucket = event.getBucket();
        if (bucket != Material.WATER_BUCKET && bucket != Material.POWDER_SNOW_BUCKET) return;
        Block target = event.getBlockClicked().getRelative(event.getBlockFace());
        World world = target.getWorld();
        FieldView view = view(world);
        SettingsLayer settings = settings(world);
        if (view == null || !settings.enabled(Settings.EFFECTS_EVAPORATION)) return;
        if (!EffectRules.onGround(aboveSurface(world, target.getX(), target.getY(), target.getZ()))) return;
        if (!EffectRules.boils(view.groundC(target.getX(), target.getZ()), elevationM(target))) return;
        TyphonUtils.createRisingSteam(target.getLocation(), 1, 5);
        event.getPlayer().sendMessage(ChatColor.RED + "The ground is hot enough to boil it: your water is gone as steam.");
        event.setCancelled(true);
        if (event.getPlayer().getGameMode() != GameMode.CREATIVE) event.getPlayer().getInventory().setItem(event.getHand(), new ItemStack(Material.BUCKET));
    }

    /** Mobs do not spawn on hot ground or in gas that sickens. */
    @EventHandler(ignoreCancelled = true)
    public void onSpawn(CreatureSpawnEvent event) {
        if (event.getSpawnReason() != CreatureSpawnEvent.SpawnReason.NATURAL) return;
        Location at = event.getLocation();
        World world = at.getWorld();
        FieldView view = view(world);
        if (view == null || !settings(world).enabled(Settings.EFFECTS_SPAWN_SUPPRESSION)) return;
        int x = at.getBlockX(), y = at.getBlockY(), z = at.getBlockZ();
        if (!EffectRules.onGround(aboveSurface(world, x, y, z))) return;
        if (!EffectRules.spawnAllowed(view.groundC(x, z), view.gasLevel(x, y, z))) event.setCancelled(true);
    }

    // ---- once a second ----

    private static void second() {
        seen.clear();
        long pass = ++radiantPass;
        roomBudget.set(ROOM_BUDGET_BLOCKS);
        for (World world : Bukkit.getWorlds()) {
            WorldRuntime opened = TyphonWorlds.opened(world);
            if (opened == null) continue;
            pruneRadiant(world, opened, pass);
            prunePdc(world, opened, pass);
            Map<UUID, LaharHarm.Dose> lahar = laharDoses.get(world.getUID());
            if (lahar != null) lahar.values().removeIf(d -> d.mark < pass - 2);
            for (Player player : world.getPlayers()) {
                // the entities near a player are the player's region's: looked at by its thread
                if (TyphonMultithreading.isPaperMultithread) player.getScheduler().run(TyphonPlugin.plugin, task -> around(player), null);
                else around(player);
            }
        }
    }

    private static void around(Player player) {
        if (TyphonMultithreading.isPaperMultithread) {
            TyphonBombHits.SHELTERED.put(player.getUniqueId(), TyphonBombHits.sheltered(player));
            TyphonBombHits.ABLE.put(player.getUniqueId(), TyphonBombHits.able(player));
        }
        World world = player.getWorld();
        FieldView view = view(world);
        SettingsLayer settings = settings(world);
        if (view == null) return;
        boolean burn = settings.enabled(Settings.EFFECTS_BURN), gas = settings.enabled(Settings.EFFECTS_GAS_DAMAGE);
        double cookDose = settings.get(Settings.EFFECTS_COOK_DOSE);
        WorldRuntime runtime = TyphonWorlds.opened(world);
        if (runtime != null) breathe(player, view, runtime.clockS(), gas, settings.enabled(Settings.EFFECTS_ASH_IRRITATION));
        Map<UUID, RadiantHarm.Dose> radiant = runtime != null && settings.enabled(Settings.EFFECTS_RADIANT_HARM)
                ? radiantDoses.computeIfAbsent(world.getUID(), k -> new ConcurrentHashMap<>()) : null;
        Map<UUID, PdcHarm.Dose> pdc = runtime != null && settings.enabled(Settings.EFFECTS_PDC_HARM)
                ? pdcDoses.computeIfAbsent(world.getUID(), k -> new ConcurrentHashMap<>()) : null;
        Map<UUID, LaharHarm.Dose> lahar = runtime != null ? laharDoses.computeIfAbsent(world.getUID(), k -> new ConcurrentHashMap<>()) : null;
        look(player, view, burn, gas, cookDose, runtime, radiant, pdc, lahar);
        for (Entity entity : player.getNearbyEntities(REACH, REACH / 2, REACH)) look(entity, view, burn, gas, cookDose, runtime, radiant, pdc, lahar);
    }

    private static void look(Entity entity, FieldView view, boolean burn, boolean gas, double cookDose, WorldRuntime runtime,
            Map<UUID, RadiantHarm.Dose> radiant, Map<UUID, PdcHarm.Dose> pdc, Map<UUID, LaharHarm.Dose> lahar) {
        if (!seen.add(entity.getUniqueId())) return;
        // the invisible shulkers players stand on over a raft are not animals: no doses, no gas, nothing to show
        if (entity.getScoreboardTags().contains(TyphonRaftTops.TAG)) return;
        if (radiant != null && entity instanceof LivingEntity living) radiant(living, runtime, radiant);
        if (pdc != null && entity instanceof LivingEntity living) pdc(living, runtime, view, pdc);
        if (lahar != null && entity instanceof LivingEntity living) lahar(living, runtime, view, lahar);
        Location at = entity.getLocation();
        int x = at.getBlockX(), y = at.getBlockY(), z = at.getBlockZ();
        float groundC = view.groundC(x, z);
        int gasLevel = view.gasLevel(x, y, z);
        if (groundC != groundC && gasLevel == 0) return; // nothing here
        int above = aboveSurface(entity.getWorld(), x, y, z);
        if (entity instanceof Item item) {
            if (EffectRules.onGround(above)) cook(item, groundC, cookDose);
            return;
        }
        if (!(entity instanceof LivingEntity living) || living.isDead()) return;
        if (living instanceof Player player && (player.getGameMode() == GameMode.CREATIVE || player.getGameMode() == GameMode.SPECTATOR)) return;
        if (burn && EffectRules.onGround(above)) {
            int ticks = EffectRules.fireTicks(groundC);
            if (ticks > 0 && !TyphonUtils.hasFireProtection(living)) living.setFireTicks(Math.max(living.getFireTicks(), ticks));
        }
        // players breathe through what they wear (breathe(Player)), once a second like this
        if (gas && EffectRules.inGas(above) && !(living instanceof Player)) breathe(living, GasHazard.effect(gasLevel));
    }

    // ---- radiant heat (products P29) ----

    private static final NamespacedKey RADIANT_HEAT = NamespacedKey.fromString("typhon:radiant_heat");
    /** Doses of radiant heat by world and entity, kept while the entity is exposed. */
    private static final Map<UUID, Map<UUID, RadiantHarm.Dose>> radiantDoses = new ConcurrentHashMap<>();
    /** The once-a-second passes so far: a dose not looked at in the last two is dropped. */
    private static volatile long radiantPass;

    /** The switch is off: the world's doses go. Otherwise doses not looked at in the last two passes go. */
    private static void pruneRadiant(World world, WorldRuntime runtime, long pass) {
        if (!runtime.settings.enabled(Settings.EFFECTS_RADIANT_HARM)) {
            radiantDoses.remove(world.getUID());
            return;
        }
        Map<UUID, RadiantHarm.Dose> doses = radiantDoses.get(world.getUID());
        if (doses != null) doses.values().removeIf(d -> d.mark < pass - 2);
    }

    /** The entity died: its doses go. */
    @EventHandler
    public void onDeath(EntityDeathEvent event) {
        for (Map<UUID, RadiantHarm.Dose> doses : radiantDoses.values()) doses.remove(event.getEntity().getUniqueId());
        for (Map<UUID, PdcHarm.Dose> doses : pdcDoses.values()) doses.remove(event.getEntity().getUniqueId());
        for (Map<UUID, LaharHarm.Dose> doses : laharDoses.values()) doses.remove(event.getEntity().getUniqueId());
    }

    /** A player changed world: the doses of the old one go. */
    @EventHandler
    public void onChangedWorld(PlayerChangedWorldEvent event) {
        Map<UUID, RadiantHarm.Dose> doses = radiantDoses.get(event.getFrom().getUID());
        if (doses != null) doses.remove(event.getPlayer().getUniqueId());
        Map<UUID, PdcHarm.Dose> pdc = pdcDoses.get(event.getFrom().getUID());
        if (pdc != null) pdc.remove(event.getPlayer().getUniqueId());
        Map<UUID, LaharHarm.Dose> lahar = laharDoses.get(event.getFrom().getUID());
        if (lahar != null) lahar.remove(event.getPlayer().getUniqueId());
    }

    /**
     * One look of radiant heat at a living thing: asks the field for the flux at its middle, reads the
     * last answer, and applies the dose's cue, damage and stage effects ({@link RadiantHarm}). Fire
     * Resistance, fire-immune mobs and creative or spectating players take none. On the entity's thread.
     */
    private static void radiant(LivingEntity living, WorldRuntime runtime, Map<UUID, RadiantHarm.Dose> doses) {
        UUID id = living.getUniqueId();
        if (living.isDead() || living.hasPotionEffect(PotionEffectType.FIRE_RESISTANCE)
                || me.alex4386.plugin.typhon.nms.FireImmunity.immune(living)
                || living instanceof Player p && (p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR)) {
            doses.remove(id);
            return;
        }
        long key = living.getEntityId();
        Location at = living.getLocation();
        runtime.radiant.request(key, at.getX(), at.getY() + living.getHeight() / 2, at.getZ());
        RadiantField.Flux flux = runtime.radiant.flux(key);
        if (flux == null) return; // not answered yet: no reading, no step
        org.bukkit.inventory.EntityEquipment eq = living.getEquipment();
        double through = eq == null ? 1 : RadiantHarm.transmitted(worn(eq.getHelmet()), worn(eq.getChestplate()),
                worn(eq.getLeggings()), worn(eq.getBoots()));
        RadiantHarm.Dose dose = doses.get(id);
        if (dose == null) {
            if (!(flux.skinWPerM2() * through / 1000 > RadiantHarm.NO_HARM_KW)) return;
            dose = new RadiantHarm.Dose();
            doses.put(id, dose);
        }
        dose.mark = radiantPass;
        RadiantHarm.Result r = RadiantHarm.expose(dose, runtime.clockS(), runtime.tickCount(), flux.skinWPerM2(), through);
        if (!r.exposed()) {
            doses.remove(id);
            return;
        }
        if (r.cue() && living instanceof Player player) {
            // a hiss and heat shimmer: the heat is past what a person can stand for long (presentation)
            player.playSound(at, Sound.BLOCK_FIRE_EXTINGUISH, SoundCategory.PLAYERS, 0.5f, 1.6f);
            player.spawnParticle(Particle.WHITE_SMOKE, at.clone().add(0, living.getHeight() / 2, 0), 8, 0.4, 0.6, 0.4, 0.01);
        }
        if (r.harm() > 0) {
            AttributeInstance max = living.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH);
            double health = max == null ? living.getHealth() : max.getValue();
            living.damage(health * r.harm(), DamageSource.builder(radiantHeat()).build());
        }
        if (r.stage() >= RadiantHarm.SECOND) living.addPotionEffect(new PotionEffect(PotionEffectType.WEAKNESS, 40, 0, true, true));
        if (r.stage() >= RadiantHarm.THIRD) living.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 40, 0, true, true));
    }

    private static boolean worn(ItemStack stack) {
        return stack != null && !stack.isEmpty();
    }

    /** The built-in datapack's {@code typhon:radiant_heat}; vanilla's on-fire where the datapack is missing. */
    private static DamageType radiantHeat() {
        DamageType type = io.papermc.paper.registry.RegistryAccess.registryAccess()
                .getRegistry(io.papermc.paper.registry.RegistryKey.DAMAGE_TYPE).get(RADIANT_HEAT);
        return type != null ? type : DamageType.ON_FIRE;
    }

    // ---- density currents (products P13c) ----

    /** Doses of density currents by world and entity, kept while the entity is in a passage or its room is not clear. */
    private static final Map<UUID, Map<UUID, PdcHarm.Dose>> pdcDoses = new ConcurrentHashMap<>();
    /** Blocks of air the enclosure check visits at most: a larger room counts as open (chosen). */
    static final int ROOM_BLOCKS = 512;

    /** The switch is off: the world's doses go. Otherwise doses not looked at in the last two passes go. */
    private static void prunePdc(World world, WorldRuntime runtime, long pass) {
        if (!runtime.settings.enabled(Settings.EFFECTS_PDC_HARM)) {
            pdcDoses.remove(world.getUID());
            return;
        }
        Map<UUID, PdcHarm.Dose> doses = pdcDoses.get(world.getUID());
        if (doses != null) doses.values().removeIf(d -> d.mark < pass - 2);
    }

    /**
     * One look of a density current at a living thing ({@link PdcHarm}): the passage published at its column, while it
     * passes (or while the thing's closed room is still warm or dusty); its feet and body at the scale of
     * {@code bombs.apparentHitArea}; whether it is in a closed room ({@link #enclosed}); its respirator. The harm is
     * taken as heat, or as suffocation where the ash took more; the push is added to its velocity at the world's scale.
     * Creative and spectating players are left out; fire resistance and fire-immune mobs take no heat. On the entity's
     * thread.
     */
    private static void pdc(LivingEntity living, WorldRuntime runtime, FieldView view, Map<UUID, PdcHarm.Dose> doses) {
        UUID id = living.getUniqueId();
        if (living.isDead() || living instanceof Player p && (p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR)) {
            doses.remove(id);
            return;
        }
        Location at = living.getLocation();
        int x = at.getBlockX(), z = at.getBlockZ();
        FieldView.Current c = view.passage(x, z);
        double clock = runtime.clockS();
        PdcHarm.Dose dose = doses.get(id);
        if (dose == null) {
            if (c == null || !(clock >= c.arrivalS() && clock <= c.endS())) return;
            dose = new PdcHarm.Dose();
            doses.put(id, dose);
        }
        dose.mark = radiantPass;
        Volcano near = TyphonWorlds.nearestVolcano(at.getBlock());
        double mpb = near == null ? 1 : near.core.scale().metresPerBlock();
        double blockM = runtime.settings.enabled(Settings.BOMBS_APPARENT_HIT_AREA) ? 1 : mpb;
        World world = living.getWorld();
        double feet = Math.max(0, at.getY() - (world.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES) + 1)) * blockM;
        double factor = living instanceof Player player ? respirator(player.getInventory().getHelmet()).particleFactor : 1;
        boolean proof = living.hasPotionEffect(PotionEffectType.FIRE_RESISTANCE) || me.alex4386.plugin.typhon.nms.FireImmunity.immune(living);
        PdcHarm.Result r = PdcHarm.expose(dose, clock, runtime.tickCount(), c,
                new PdcHarm.Body(feet, living.getHeight() * blockM, room(living, dose), factor, proof));
        if (!r.exposed()) {
            doses.remove(id);
            return;
        }
        if (r.harm() > 0) {
            AttributeInstance max = living.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH);
            double health = max == null ? living.getHealth() : max.getValue();
            living.damage(health * r.harm(), DamageSource.builder(r.asphyxia() ? DamageType.IN_WALL : radiantHeat()).build());
        }
        if (r.pushX() != 0 || r.pushZ() != 0) {
            double tick = me.alex4386.typhon.core.settings.Clock.seconds(runtime.settings, 1); // the push is on the world's clock
            living.setVelocity(living.getVelocity().add(new org.bukkit.util.Vector(PdcHarm.blocksPerTick(r.pushX(), mpb, tick), 0,
                    PdcHarm.blocksPerTick(r.pushZ(), mpb, tick))));
        }
    }

    // ---- lahars (products P26f) ----

    /** Doses of lahars by world and entity, kept while the mud reaches the entity. Always on: the flow's physics. */
    private static final Map<UUID, Map<UUID, LaharHarm.Dose>> laharDoses = new ConcurrentHashMap<>();

    /**
     * One look of a lahar at a living thing ({@link LaharHarm}): the passage published at its column, its feet and body at
     * the scale of {@code bombs.apparentHitArea}, and whether it stands on a slab or stair floor. The flow pushes it; under
     * the mud it drowns. Creative and spectating players are left out. On the entity's thread.
     */
    private static void lahar(LivingEntity living, WorldRuntime runtime, FieldView view, Map<UUID, LaharHarm.Dose> doses) {
        UUID id = living.getUniqueId();
        if (living.isDead() || living instanceof Player p && (p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR)) {
            doses.remove(id);
            return;
        }
        Location at = living.getLocation();
        int x = at.getBlockX(), z = at.getBlockZ();
        FieldView.Mudflow m = view.mudflow(x, z);
        double clock = runtime.clockS();
        LaharHarm.Dose dose = doses.get(id);
        if (dose == null) {
            if (m == null || !m.passing(clock)) return;
            dose = new LaharHarm.Dose();
            doses.put(id, dose);
        }
        dose.mark = radiantPass;
        Volcano near = TyphonWorlds.nearestVolcano(at.getBlock());
        double mpb = near == null ? 1 : near.core.scale().metresPerBlock();
        double blockM = runtime.settings.enabled(Settings.BOMBS_APPARENT_HIT_AREA) ? 1 : mpb;
        World world = living.getWorld();
        double feet = Math.max(0, at.getY() - (world.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES) + 1)) * blockM;
        LaharHarm.Result r = LaharHarm.expose(dose, clock, runtime.tickCount(), m,
                new LaharHarm.Body(feet, living.getHeight() * blockM, raisedFloor(at.getBlock().getBlockData())));
        if (!r.exposed()) {
            doses.remove(id);
            return;
        }
        if (r.harm() > 0) {
            AttributeInstance max = living.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH);
            double health = max == null ? living.getHealth() : max.getValue();
            living.damage(health * r.harm(), DamageSource.builder(DamageType.DROWN).build());
        }
        if (r.pushX() != 0 || r.pushZ() != 0) {
            double tick = me.alex4386.typhon.core.settings.Clock.seconds(runtime.settings, 1); // the push is on the world's clock
            living.setVelocity(living.getVelocity().add(new org.bukkit.util.Vector(PdcHarm.blocksPerTick(r.pushX(), mpb, tick), 0,
                    PdcHarm.blocksPerTick(r.pushZ(), mpb, tick))));
        }
    }

    /** Whether the block a body stands in is a raised floor: a bottom slab or the lower half of a stair (punishing-hazards note). */
    static boolean raisedFloor(org.bukkit.block.data.BlockData data) {
        if (data instanceof org.bukkit.block.data.type.Slab slab) return slab.getType() == org.bukkit.block.data.type.Slab.Type.BOTTOM;
        if (data instanceof org.bukkit.block.data.type.Stairs stairs) return stairs.getHalf() == org.bukkit.block.data.Bisected.Half.BOTTOM;
        return false;
    }

    /** Blocks the enclosure checks of one pass may fill together, over all regions (chosen, flag: a bound on the tick's work). */
    static final int ROOM_BUDGET_BLOCKS = 4 * ROOM_BLOCKS;
    /** Passes an entity's enclosure answer is kept before it is checked again (chosen, flag). */
    static final int ROOM_RECHECK_PASSES = 5;
    private static final java.util.concurrent.atomic.AtomicInteger roomBudget = new java.util.concurrent.atomic.AtomicInteger();

    /**
     * Whether a living thing is in a closed room ({@link #enclosed}), checked again once its last answer is
     * {@link #ROOM_RECHECK_PASSES} old and the pass's {@link #ROOM_BUDGET_BLOCKS} still has room for a full check;
     * else its last answer (open where none).
     */
    private static boolean room(LivingEntity living, PdcHarm.Dose dose) {
        long pass = radiantPass;
        boolean due = dose.enclosedPass == Long.MIN_VALUE || pass - dose.enclosedPass >= ROOM_RECHECK_PASSES;
        if (due && roomBudget.addAndGet(-ROOM_BLOCKS) >= 0) {
            int[] filled = new int[1];
            dose.enclosed = enclosed(living, filled);
            dose.enclosedPass = pass;
            roomBudget.addAndGet(ROOM_BLOCKS - filled[0]); // what the check did not fill goes back
        } else if (due) {
            roomBudget.addAndGet(ROOM_BLOCKS);
        }
        return dose.enclosed;
    }

    /**
     * Whether a living thing is in a closed room: the air it stands in, filled block by block through what has no
     * collision (and open doors, trapdoors and gates), reaches neither the open sky (a block over its column's highest
     * one, leaves left out: a canopy is no roof), nor a block of another region or an unloaded chunk, within
     * {@link #ROOM_BLOCKS} blocks. Nothing is read in an unloaded chunk or another region's. Glass and closed doors close
     * it; a broken window opens it. On the entity's thread. {@code filled[0]} gets the blocks filled.
     */
    static boolean enclosed(LivingEntity living, int[] filled) {
        Block start = living.getEyeLocation().getBlock();
        World world = start.getWorld();
        java.util.ArrayDeque<Block> queue = new java.util.ArrayDeque<>();
        it.unimi.dsi.fastutil.longs.LongOpenHashSet visited = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        queue.add(start);
        visited.add(blockKey(start));
        while (!queue.isEmpty()) {
            Block b = queue.poll();
            filled[0]++;
            if (!world.isChunkLoaded(b.getX() >> 4, b.getZ() >> 4) || !owned(b)) return false;
            if (b.getY() > world.getHighestBlockYAt(b.getX(), b.getZ(), HeightMap.MOTION_BLOCKING_NO_LEAVES)) return false;
            if (visited.size() > ROOM_BLOCKS) return false;
            for (int f = 0; f < 6; f++) {
                int nx = b.getX() + FX[f], ny = b.getY() + FY[f], nz = b.getZ() + FZ[f];
                if (ny < world.getMinHeight() || ny >= world.getMaxHeight()) continue;
                // a neighbour in an unloaded chunk or another region is not read (that would load it, or race): the air reaches it
                if (!world.isChunkLoaded(nx >> 4, nz >> 4)) return false;
                Block n = world.getBlockAt(nx, ny, nz);
                if (!owned(n)) return false;
                if (!visited.add(blockKey(n))) continue;
                if (n.isPassable() || n.getBlockData() instanceof org.bukkit.block.data.Openable o && o.isOpen()) queue.add(n);
            }
        }
        return true;
    }

    private static long blockKey(Block b) {
        return ((long) b.getX() & 0x3FFFFFF) << 38 | ((long) b.getZ() & 0x3FFFFFF) << 12 | (b.getY() & 0xFFF);
    }

    // ---- setting blocks alight by radiant heat (products P29) ----

    private static final int[] FX = {1, -1, 0, 0, 0, 0}, FY = {0, 0, 1, -1, 0, 0}, FZ = {0, 0, 0, 0, 1, -1};
    private static final NamespacedKey FINE_FUEL = NamespacedKey.fromString("typhon:fine_fuel");

    /**
     * Takes the ignitions the core posted for a world and sets each fire on the thread that owns its
     * block: on Folia one region task per chunk, else here. Under the world lock, after the tick.
     */
    static void drainIgnitions(World world, WorldRuntime runtime) {
        java.util.List<RadiantIgnition.Event> events = new java.util.ArrayList<>();
        runtime.drainIgnitions(events::add);
        if (events.isEmpty()) return;
        if (!TyphonMultithreading.isPaperMultithread) {
            for (RadiantIgnition.Event e : events) ignite(world, e);
            return;
        }
        Map<Long, java.util.List<RadiantIgnition.Event>> byChunk = new java.util.HashMap<>();
        for (RadiantIgnition.Event e : events)
            byChunk.computeIfAbsent(((long) (e.x() >> 4) << 32) | ((e.z() >> 4) & 0xFFFFFFFFL), k -> new java.util.ArrayList<>()).add(e);
        for (java.util.List<RadiantIgnition.Event> chunk : byChunk.values()) {
            RadiantIgnition.Event first = chunk.get(0);
            Bukkit.getRegionScheduler().run(TyphonPlugin.plugin, world, first.x() >> 4, first.z() >> 4, task -> {
                for (RadiantIgnition.Event e : chunk) ignite(world, e);
            });
        }
    }

    /**
     * One ignition: fire on the air at the event's face, if the block burns (lava would set it alight:
     * {@link Material#isFlammable}, vanilla's {@code ignitedByLava}, as on Fabric), its class fits the mode
     * ({@code #typhon:fine_fuel} only in the fine mode), a flame is within one block for a piloted mode,
     * fire spreads there, and no plugin cancels the {@link org.bukkit.event.block.BlockIgniteEvent}. The
     * fire is vanilla's for that spot ({@link #fireState}). On the thread that owns the block.
     */
    static void ignite(World world, RadiantIgnition.Event e) {
        if (!world.isChunkLoaded(e.x() >> 4, e.z() >> 4)) return;
        Block block = world.getBlockAt(e.x(), e.y(), e.z());
        Block air = block.getRelative(FX[e.face()], FY[e.face()], FZ[e.face()]);
        if (!owned(air) || !air.getType().isAir()) return;
        Material type = block.getType();
        boolean piloted = RadiantIgnition.piloted(e.mode());
        if (!RadiantIgnition.lights(e.mode(), type.isFlammable(), fineFuel(type), piloted && flameNear(air), fireSpreads(world, air))) return;
        org.bukkit.event.block.BlockIgniteEvent event = new org.bukkit.event.block.BlockIgniteEvent(air,
                org.bukkit.event.block.BlockIgniteEvent.IgniteCause.LAVA, (Entity) null);
        Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled()) return;
        air.setBlockData(fireState(air));
    }

    /**
     * The fire vanilla places at {@code air} ({@code BaseFireBlock.getState}): soul fire on a soul fire
     * base; else fire, standing on a block that burns or has a sturdy top, or else clinging to each side
     * (north, east, south, west, up) whose block burns. Blocks of other regions count as not burning.
     */
    static org.bukkit.block.data.BlockData fireState(Block air) {
        Block below = air.getRelative(org.bukkit.block.BlockFace.DOWN);
        if (owned(below) && org.bukkit.Tag.SOUL_FIRE_BASE_BLOCKS.isTagged(below.getType())) return Material.SOUL_FIRE.createBlockData();
        org.bukkit.block.data.type.Fire fire = (org.bukkit.block.data.type.Fire) Material.FIRE.createBlockData();
        if (!owned(below) || canBurn(below) || below.getBlockData().isFaceSturdy(org.bukkit.block.BlockFace.UP, org.bukkit.block.BlockSupport.FULL))
            return fire;
        for (org.bukkit.block.BlockFace f : fire.getAllowedFaces()) fire.setFace(f, canBurn(air.getRelative(f)));
        return fire;
    }

    /** Vanilla's {@code FireBlock.canBurn}: fire can spread into it ({@link Material#isBurnable}), and it is not waterlogged. */
    private static boolean canBurn(Block block) {
        if (!owned(block) || !block.getType().isBurnable()) return false;
        return !(block.getBlockData() instanceof org.bukkit.block.data.Waterlogged w && w.isWaterlogged());
    }

    private static boolean owned(Block block) {
        return !TyphonMultithreading.isPaperMultithread || Bukkit.isOwnedByCurrentRegion(block);
    }

    /** Leaves, grass, flowers and the like: the datapack's {@code #typhon:fine_fuel}, vanilla's leaves, saplings and flowers without it. */
    private static boolean fineFuel(Material type) {
        org.bukkit.Tag<Material> tag = Bukkit.getTag(org.bukkit.Tag.REGISTRY_BLOCKS, FINE_FUEL, Material.class);
        if (tag != null) return tag.isTagged(type);
        return org.bukkit.Tag.LEAVES.isTagged(type) || org.bukkit.Tag.SAPLINGS.isTagged(type) || org.bukkit.Tag.FLOWERS.isTagged(type);
    }

    /** A fire, soul fire or lit campfire within one block of the burning face's air (chosen). Blocks of other regions are not looked at. */
    private static boolean flameNear(Block air) {
        for (int dx = -1; dx <= 1; dx++)
            for (int dy = -1; dy <= 1; dy++)
                for (int dz = -1; dz <= 1; dz++) {
                    Block b = air.getRelative(dx, dy, dz);
                    if (!owned(b)) continue;
                    Material m = b.getType();
                    if (m == Material.FIRE || m == Material.SOUL_FIRE) return true;
                    if ((m == Material.CAMPFIRE || m == Material.SOUL_CAMPFIRE) && b.getBlockData() instanceof org.bukkit.block.data.Lightable lit
                            && lit.isLit()) return true;
                }
        return false;
    }

    /**
     * Vanilla's {@code ServerLevel.canSpreadFireAround} at {@code air}: the fire spread game rule −1 is
     * everywhere; otherwise a player not in spectator mode must be closer than the rule's radius to the
     * block's corner (0 is nowhere). On Folia the players of other regions are read as they are (flag).
     */
    private static boolean fireSpreads(World world, Block air) {
        Integer radius = world.getGameRuleValue(org.bukkit.GameRules.FIRE_SPREAD_RADIUS_AROUND_PLAYER);
        if (radius == null || radius == -1) return true;
        double r2 = (double) radius * radius;
        for (Player p : world.getPlayers()) {
            if (p.getGameMode() == GameMode.SPECTATOR || radius <= 0) continue;
            Location at = p.getLocation();
            double dx = at.getX() - air.getX(), dy = at.getY() - air.getY(), dz = at.getZ() - air.getZ();
            if (dx * dx + dy * dy + dz * dz < r2) return true;
        }
        return false;
    }

    // ---- breathing and respirators (products P9) ----

    private static final NamespacedKey RESPIRATOR = NamespacedKey.fromString(Breathing.ITEM_KIND), WEAR = NamespacedKey.fromString(Breathing.ITEM_WEAR);
    /** Each player's running dose of ash, kept while they are online. */
    private static final Map<UUID, Breathing.Dose> doses = new ConcurrentHashMap<>();

    /** The player left: their dose goes. */
    @EventHandler
    public void onQuit(org.bukkit.event.player.PlayerQuitEvent event) {
        doses.remove(event.getPlayer().getUniqueId());
        for (Map<UUID, RadiantHarm.Dose> radiant : radiantDoses.values()) radiant.remove(event.getPlayer().getUniqueId());
        for (Map<UUID, PdcHarm.Dose> pdc : pdcDoses.values()) pdc.remove(event.getPlayer().getUniqueId());
        for (Map<UUID, LaharHarm.Dose> lahar : laharDoses.values()) lahar.remove(event.getPlayer().getUniqueId());
    }

    /** What an item on the head is as a respirator: the datapack's recipes mark it in its persistent data. */
    static Breathing.Respirator respirator(ItemStack stack) {
        if (stack == null || stack.isEmpty() || !stack.hasItemMeta()) return Breathing.Respirator.NONE;
        return Breathing.respirator(stack.getItemMeta().getPersistentDataContainer().get(RESPIRATOR, PersistentDataType.STRING));
    }

    static double wear(ItemStack stack) {
        Double w = stack.getItemMeta().getPersistentDataContainer().get(WEAR, PersistentDataType.DOUBLE);
        return w == null ? 0 : w;
    }

    /**
     * One second of a player breathing ash and gas through what they wear on their head ({@link Breathing}): the
     * gas that gets through sickens and hurts as for mobs, ash above the WHO guideline weakens (no damage), and
     * the respirator wears. On the player's thread.
     */
    private static void breathe(Player player, FieldView view, double clockS, boolean gas, boolean irritation) {
        if (player.getGameMode() == GameMode.CREATIVE || player.getGameMode() == GameMode.SPECTATOR || player.isDead()) return;
        Location at = player.getLocation();
        int x = at.getBlockX(), y = at.getBlockY(), z = at.getBlockZ();
        boolean outside = EffectRules.inGas(aboveSurface(player.getWorld(), x, y, z));
        FieldView.Air air = outside ? view.air(x >> 4, z >> 4) : FieldView.Air.NONE;
        float[] ppm = new float[3];
        if (outside) view.gasPpm(x, z, ppm);
        ItemStack head = player.getInventory().getHelmet();
        Breathing.Respirator kind = respirator(head);
        boolean spent = kind == Breathing.Respirator.GAS_MASK && wear(head) >= 1;
        Breathing.Result r = Breathing.breathe(doses.computeIfAbsent(player.getUniqueId(), k -> new Breathing.Dose()), clockS, air, ppm, kind, spent);
        double add = kind == Breathing.Respirator.DUST_MASK ? r.dustWear() : kind == Breathing.Respirator.GAS_MASK ? r.filterWear() : 0;
        if (add > 0) wear(player, head, kind, add);
        if (gas && outside) breathe(player, GasHazard.effect(r.gasLevel()));
        // mild irritation (decision D30): weakness while the day's mean is over the guideline, never damage
        if (irritation && r.irritated()) player.addPotionEffect(new PotionEffect(PotionEffectType.WEAKNESS, 40, 0, true, true));
    }

    /** Adds wear and shows it as damage: a used-up dust mask breaks, a gas mask keeps its face piece one point short of breaking. */
    private static void wear(Player player, ItemStack head, Breathing.Respirator kind, double add) {
        double wear = wear(head) + add;
        if (kind == Breathing.Respirator.DUST_MASK && wear >= 1) {
            player.getInventory().setHelmet(null);
            player.broadcastSlotBreak(org.bukkit.inventory.EquipmentSlot.HEAD);
            return;
        }
        head.editMeta(meta -> {
            meta.getPersistentDataContainer().set(WEAR, PersistentDataType.DOUBLE, wear);
            if (meta instanceof org.bukkit.inventory.meta.Damageable d && d.hasMaxDamage()) {
                int max = d.getMaxDamage();
                d.setDamage((int) Math.min(max - 1, Math.floor(wear * max)));
            }
        });
        player.getInventory().setHelmet(head);
    }

    /** One second of breathing the gas: nausea, then poison; what poison does not touch (the undead) takes the damage itself. */
    private static void breathe(LivingEntity living, GasHazard.Effect effect) {
        if (effect.nausea()) living.addPotionEffect(new PotionEffect(PotionEffectType.NAUSEA, 80, 0));
        if (effect.poisonLevel() <= 0) return;
        if (TyphonUtils.isNotAffectedByPoisonEffect(living.getType())) living.damage(effect.damagePerSecond());
        else living.addPotionEffect(new PotionEffect(PotionEffectType.POISON, 40, effect.poisonLevel() - 1));
    }

    /** One second on hot ground: the item takes its dose and is cooked once it has the dose of a furnace. */
    private static void cook(Item item, float groundC, double cookDose) {
        ItemStack stack = item.getItemStack();
        Material cooked = COOKED.get(stack.getType());
        if (cooked == null) return;
        double dose = EffectRules.cookDose(groundC, 1);
        if (!(dose > 0)) return;
        PersistentDataContainer data = item.getPersistentDataContainer();
        double total = data.getOrDefault(COOK_DOSE, PersistentDataType.DOUBLE, 0.0) + dose;
        if (total < cookDose) {
            data.set(COOK_DOSE, PersistentDataType.DOUBLE, total);
            return;
        }
        data.remove(COOK_DOSE);
        stack.setType(cooked);
        item.setItemStack(stack);
    }

    // ---- what the core shows near players ----

    /** Shows one effect. Called on a thread that owns the place. */
    static void show(World world, WorldEffect kind, int x, int y, int z, float intensity) {
        Location at = new Location(world, x + 0.5, y + 0.1, z + 0.5);
        switch (kind) {
            case FUMAROLE -> {
                // a jet of steam: denser where more leaves the ground
                int count = (int) Math.clamp(4 + 2000 * intensity, 4, 24);
                world.spawnParticle(Particle.CLOUD, at, count, 0.15, 0.4, 0.15, 0.06);
                world.spawnParticle(Particle.CAMPFIRE_COSY_SMOKE, at, 1, 0.1, 0.1, 0.1, 0.02);
                world.playSound(at, Sound.ENTITY_BREEZE_WIND_BURST, SoundCategory.BLOCKS, 0.4f, 0.1f);
            }
            case STEAM -> TyphonUtils.createRisingSteam(at, 1, 2, true);
            case WARM_ROCK -> {
                world.spawnParticle(Particle.WHITE_ASH, at.clone().add(0, 1, 0), 6, 2, 1, 2, 0);
                TyphonSounds.EARTH_CRUMBLING.play(at, SoundCategory.AMBIENT, 0.15f, 0.6f);
            }
            case HISS -> {
                world.spawnParticle(Particle.SMOKE, at.clone().add(0, 1, 0), 4, 1.5, 0.5, 1.5, 0.01);
                world.playSound(at, Sound.BLOCK_FIRE_EXTINGUISH, SoundCategory.AMBIENT, 0.15f, 1.6f);
            }
            case RUMBLE -> {
                float near = Math.clamp(intensity, 0f, 1f);
                TyphonSounds.EARTH_CRUMBLING.play(at, SoundCategory.AMBIENT, 0.2f + 0.6f * near, 0.5f);
                world.spawnParticle(Particle.FALLING_DUST, at.clone().add(0, 2.5, 0), (int) (2 + 10 * near), 2, 0.2, 2, 0,
                        Material.STONE.createBlockData());
            }
            case COPPER -> oxidize(world, x, y, z, Math.max(1, (int) intensity));
            case VENT_SPARKS -> world.spawnParticle(Particle.ELECTRIC_SPARK, at.clone().add(0, 1, 0), sparks(intensity), 1.5, 1.5, 1.5, 0.4);
            case FLASH -> world.strikeLightningEffect(new Location(world, x + 0.5, skyY(world, y), z + 0.5));
            case STRIKE -> strike(world, x, z);
            case PDC_SMOKE -> {
                // dark smoke over the cell the dense layer runs through
                double half = Math.max(0.5, intensity / 2);
                world.spawnParticle(Particle.LARGE_SMOKE, new Location(world, x + half, y + 1.5, z + half), smokeCount(intensity), half, 0.6, half, 0.03);
            }
            case DISCOLOURED_WATER -> {
                // ash in the water over a submarine fountain: a pale patch on the surface, and its gas bubbling up
                Location surface = at.clone().add(0, 0.8, 0);
                double spread = Math.max(0.5, intensity / 2);
                world.spawnParticle(Particle.DUST, surface, discolouredCount(intensity), spread, 0.05, spread, 0, DISCOLOURED);
                world.spawnParticle(Particle.BUBBLE_POP, surface, Math.max(1, discolouredCount(intensity) / 4), spread / 2, 0.05, spread / 2, 0.02);
            }
        }
    }

    /** Discoloured water: the pale green-grey of ash in seawater (a presentation choice). */
    private static final Particle.DustOptions DISCOLOURED = new Particle.DustOptions(org.bukkit.Color.fromRGB(0xA8B890), 2.5f);

    /** Particles a patch of discoloured water is drawn with: a few per block of its radius (presentation). */
    static int discolouredCount(float radiusBlocks) {
        return (int) Math.clamp(3 * radiusBlocks, 4, 48);
    }

    /** Smoke particles over a cell of a dense layer: a few per block of its side (presentation). */
    static int smokeCount(float sideBlocks) {
        return (int) Math.clamp(2 * sideBlocks, 2, 32);
    }

    /** Particles a tick's vent discharges are drawn with: a few for a few, more for thousands (presentation). */
    static int sparks(float discharges) {
        return (int) Math.clamp(4 * Math.log10(1 + discharges), 1, 32);
    }

    /** A flash high in a plume is drawn no higher than a client renders a bolt from. */
    private static double skyY(World world, int y) {
        return Math.clamp(y, world.getMinHeight(), world.getMaxHeight() + 64);
    }

    /**
     * A strike under the plume: a real one where {@code effects.lightningStrikes} is on, landing by
     * vanilla's rules (a rod, a mob in the open, the highest block); only shown where it is off.
     */
    private static void strike(World world, int x, int z) {
        SettingsLayer settings = settings(world);
        Location at = me.alex4386.plugin.typhon.nms.LightningTargets.target(world, x, z);
        if (settings != null && settings.enabled(Settings.EFFECTS_LIGHTNING_STRIKES)) world.strikeLightning(at);
        else world.strikeLightningEffect(at);
    }

    /** One stage of weathering for the copper standing on the ground of a column of cells. */
    private static void oxidize(World world, int x0, int y, int z0, int side) {
        for (int x = x0; x < x0 + side; x++) {
            for (int z = z0; z < z0 + side; z++) {
                if (!world.isChunkLoaded(x >> 4, z >> 4)) continue;
                int top = world.getHighestBlockYAt(x, z);
                for (int by = Math.min(y, top) - 2; by <= Math.max(y, top) + 4; by++) {
                    Block block = world.getBlockAt(x, by, z);
                    Material there = block.getType();
                    if (!there.name().contains("COPPER")) continue;
                    String id = there.getKey().toString(), to = AlterationTable.target(Alteration.OXIDIZE, id);
                    if (to == null || to.equals(id) || !TyphonBlocks.canModifyBlock(block.getLocation())) continue;
                    // the same block a stage on: its shape and facing are kept
                    try {
                        block.setBlockData(Bukkit.createBlockData(block.getBlockData().getAsString().replace(id, to)), false);
                    } catch (IllegalArgumentException e) {
                        continue;
                    }
                    TyphonWorlds.changed(block);
                }
            }
        }
    }
}
