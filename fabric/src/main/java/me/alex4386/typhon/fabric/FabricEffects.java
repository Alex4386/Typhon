package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.express.Alteration;
import me.alex4386.typhon.core.express.AlterationTable;
import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.gas.GasHazard;
import me.alex4386.typhon.core.products.Breathing;
import me.alex4386.typhon.core.products.lahar.LaharHarm;
import me.alex4386.typhon.core.products.pdc.PdcHarm;
import me.alex4386.typhon.core.radiant.RadiantField;
import me.alex4386.typhon.core.radiant.RadiantHarm;
import me.alex4386.typhon.core.radiant.RadiantIgnition;
import me.alex4386.typhon.core.geo.EffectRules;
import me.alex4386.typhon.core.geo.WorldEffect;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.world.WorldRuntime;
import me.alex4386.typhon.fabric.mixin.ServerLevelLightningInvoker;

import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.Registries;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * What the ground's temperature and the gas over it do to players, mobs and items, on the fields the
 * core publishes ({@link FieldView}), and how the effects the core makes near players
 * ({@link WorldEffect}) are shown. Where and when is decided in core ({@link EffectRules},
 * {@link GasHazard}); this class only applies it. Density currents burn, choke and push with the doses of
 * {@link PdcHarm} ({@code effects.pdcHarm}). The same rules as the plugin's TyphonEffects; the
 * events Fabric has no callback for (snow forming, a bucket emptied, a natural spawn) are mixins that
 * ask the methods here. Server thread only.
 */
public final class FabricEffects {
    /** How far around a player (blocks) entities are looked at once a second. */
    private static final double REACH = 32;
    private static final Map<Item, Item> COOKED = new IdentityHashMap<>();
    /** The heat dose each item entity on hot ground has taken (K·s); forgotten with the entity. */
    private static final Map<ItemEntity, double[]> DOSE = new WeakHashMap<>();
    /** Entities already looked at in this second: two players near one mob do not burn it twice. */
    private static final Set<Entity> SEEN = Collections.newSetFromMap(new IdentityHashMap<>());

    static {
        COOKED.put(Items.PORKCHOP, Items.COOKED_PORKCHOP);
        COOKED.put(Items.BEEF, Items.COOKED_BEEF);
        COOKED.put(Items.RABBIT, Items.COOKED_RABBIT);
        COOKED.put(Items.CHICKEN, Items.COOKED_CHICKEN);
        COOKED.put(Items.COD, Items.COOKED_COD);
        COOKED.put(Items.SALMON, Items.COOKED_SALMON);
        COOKED.put(Items.MUTTON, Items.COOKED_MUTTON);
        COOKED.put(Items.POTATO, Items.BAKED_POTATO);
        COOKED.put(Items.KELP, Items.DRIED_KELP);
    }

    private FabricEffects() {}

    private static WorldRuntime runtime(ServerLevel level) {
        TyphonMod.Dimension in = TyphonMod.opened(level);
        return in == null ? null : in.runtime();
    }

    /** Blocks y stands above the surface of its column (negative: in a cave or a pit). */
    private static int aboveSurface(ServerLevel level, int x, int y, int z) {
        return y - level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
    }

    // ---- asked by the mixins ----

    /** Whether snow or ice may form at a block: not on ground above freezing. */
    public static boolean freezes(ServerLevel level, BlockPos pos) {
        WorldRuntime runtime = runtime(level);
        return runtime == null || !EffectRules.melts(runtime.view().groundC(pos.getX(), pos.getZ()));
    }

    /** Whether water poured at a block boils away on the hot ground under it. */
    public static boolean boilsAway(ServerLevel level, BlockPos pos) {
        WorldRuntime runtime = runtime(level);
        if (runtime == null || !runtime.settings.enabled(Settings.EFFECTS_EVAPORATION)) return false;
        int x = pos.getX(), y = pos.getY(), z = pos.getZ();
        if (!EffectRules.onGround(aboveSurface(level, x, y, z))) return false;
        ScaleDomain domain = runtime.domainAt(x, z);
        double elevationM = domain == null ? 0 : domain.scale.elevationM(y);
        if (!EffectRules.boils(runtime.view().groundC(x, z), elevationM)) return false;
        level.sendParticles(ParticleTypes.CLOUD, x + 0.5, y + 0.5, z + 0.5, 12, 0.3, 0.4, 0.3, 0.05);
        level.playSound(null, pos, SoundEvents.FIRE_EXTINGUISH, SoundSource.BLOCKS, 0.6f, 1.4f);
        return true;
    }

    /** Whether a mob may spawn naturally where it stands: not on hot ground, not in gas that sickens. */
    public static boolean spawnAllowed(ServerLevel level, Entity mob) {
        WorldRuntime runtime = runtime(level);
        if (runtime == null || !runtime.settings.enabled(Settings.EFFECTS_SPAWN_SUPPRESSION)) return true;
        int x = mob.getBlockX(), y = mob.getBlockY(), z = mob.getBlockZ();
        if (!EffectRules.onGround(aboveSurface(level, x, y, z))) return true;
        FieldView view = runtime.view();
        return EffectRules.spawnAllowed(view.groundC(x, z), view.gasLevel(x, y, z));
    }

    // ---- once a second ----

    /** Around each player of a dimension Typhon runs in: burn, gas, cooking, radiant heat and density currents. */
    static void second(MinecraftServer server) {
        SEEN.clear();
        long pass = ++radiantPass;
        roomBudget = ROOM_BUDGET_BLOCKS;
        for (ServerLevel level : server.getAllLevels()) {
            WorldRuntime runtime = runtime(level);
            if (runtime == null) continue;
            Map<Entity, RadiantHarm.Dose> radiant = pruneRadiant(level, runtime, pass);
            Map<Entity, PdcHarm.Dose> pdc = prunePdc(level, runtime, pass);
            Map<Entity, LaharHarm.Dose> lahar = LAHAR.computeIfAbsent(level, k -> new IdentityHashMap<>());
            lahar.values().removeIf(d -> d.mark < pass - 2);
            if (level.players().isEmpty()) continue;
            FieldView view = runtime.view();
            boolean burn = runtime.settings.enabled(Settings.EFFECTS_BURN), gas = runtime.settings.enabled(Settings.EFFECTS_GAS_DAMAGE);
            boolean irritation = runtime.settings.enabled(Settings.EFFECTS_ASH_IRRITATION);
            double cookDose = runtime.settings.get(Settings.EFFECTS_COOK_DOSE);
            for (ServerPlayer player : level.players()) {
                breathe(level, player, view, runtime.clockS(), gas, irritation);
                look(level, player, view, burn, gas, cookDose, runtime, radiant, pdc);
                for (Entity entity : level.getEntities(player, player.getBoundingBox().inflate(REACH, REACH / 2, REACH)))
                    look(level, entity, view, burn, gas, cookDose, runtime, radiant, pdc);
            }
        }
    }

    private static void look(ServerLevel level, Entity entity, FieldView view, boolean burn, boolean gas, double cookDose,
            WorldRuntime runtime, Map<Entity, RadiantHarm.Dose> radiant, Map<Entity, PdcHarm.Dose> pdc) {
        if (!SEEN.add(entity)) return;
        // the invisible shulkers players stand on over a raft are not animals: no doses, no gas, nothing to show
        if (entity.entityTags().contains(FabricRaftTops.TAG)) return;
        if (radiant != null && entity instanceof LivingEntity living) radiant(level, living, runtime, radiant);
        if (pdc != null && entity instanceof LivingEntity living) pdc(level, living, runtime, view, pdc);
        if (entity instanceof LivingEntity living) lahar(level, living, runtime, view, LAHAR.get(level));
        int x = entity.getBlockX(), y = entity.getBlockY(), z = entity.getBlockZ();
        float groundC = view.groundC(x, z);
        int gasLevel = view.gasLevel(x, y, z);
        if (groundC != groundC && gasLevel == 0) return; // nothing here
        int above = aboveSurface(level, x, y, z);
        if (entity instanceof ItemEntity item) {
            if (EffectRules.onGround(above)) cook(item, groundC, cookDose);
            return;
        }
        if (!(entity instanceof LivingEntity living) || !living.isAlive()) return;
        if (living instanceof ServerPlayer player && (player.isCreative() || player.isSpectator())) return;
        if (burn && EffectRules.onGround(above)) {
            int ticks = EffectRules.fireTicks(groundC);
            if (ticks > 0 && !living.fireImmune() && !living.hasEffect(MobEffects.FIRE_RESISTANCE))
                living.setRemainingFireTicks(Math.max(living.getRemainingFireTicks(), ticks));
        }
        // players breathe through what they wear (breathe(ServerPlayer)), once a second like this
        if (gas && EffectRules.inGas(above) && !(living instanceof ServerPlayer)) breathe(level, living, GasHazard.effect(gasLevel));
    }

    // ---- radiant heat (products P29) ----

    private static final ResourceKey<DamageType> RADIANT_HEAT = ResourceKey.create(Registries.DAMAGE_TYPE,
            Identifier.fromNamespaceAndPath(TyphonMod.MOD_ID, "radiant_heat"));
    /** Doses of radiant heat by level and entity, kept while the entity is exposed. */
    private static final Map<ServerLevel, Map<Entity, RadiantHarm.Dose>> RADIANT = new IdentityHashMap<>();
    /** The once-a-second passes so far: a dose not looked at in the last two is dropped. */
    private static long radiantPass;

    /**
     * The level's doses, or null where {@code effects.radiantHarm} is off (its doses then go). Doses not
     * looked at in the last two passes go.
     */
    private static Map<Entity, RadiantHarm.Dose> pruneRadiant(ServerLevel level, WorldRuntime runtime, long pass) {
        if (!runtime.settings.enabled(Settings.EFFECTS_RADIANT_HARM)) {
            RADIANT.remove(level);
            return null;
        }
        Map<Entity, RadiantHarm.Dose> doses = RADIANT.computeIfAbsent(level, k -> new IdentityHashMap<>());
        doses.values().removeIf(d -> d.mark < pass - 2);
        return doses;
    }

    /** An entity died or left its level: its doses there go. */
    static void forget(Entity entity, ServerLevel from) {
        Map<Entity, RadiantHarm.Dose> doses = RADIANT.get(from);
        if (doses != null) doses.remove(entity);
        Map<Entity, PdcHarm.Dose> pdc = PDC.get(from);
        if (pdc != null) pdc.remove(entity);
        Map<Entity, LaharHarm.Dose> lahar = LAHAR.get(from);
        if (lahar != null) lahar.remove(entity);
    }

    /**
     * One look of radiant heat at a living thing: asks the field for the flux at its middle, reads the
     * last answer, and applies the dose's cue, damage and stage effects ({@link RadiantHarm}). Fire
     * Resistance, fire-immune mobs and creative or spectating players take none.
     */
    private static void radiant(ServerLevel level, LivingEntity living, WorldRuntime runtime, Map<Entity, RadiantHarm.Dose> doses) {
        if (!living.isAlive() || living.fireImmune() || living.hasEffect(MobEffects.FIRE_RESISTANCE)
                || living instanceof ServerPlayer p && (p.isCreative() || p.isSpectator())) {
            doses.remove(living);
            return;
        }
        long key = living.getId();
        runtime.radiant.request(key, living.getX(), living.getY() + living.getBbHeight() / 2, living.getZ());
        RadiantField.Flux flux = runtime.radiant.flux(key);
        if (flux == null) return; // not answered yet: no reading, no step
        double through = RadiantHarm.transmitted(!living.getItemBySlot(EquipmentSlot.HEAD).isEmpty(),
                !living.getItemBySlot(EquipmentSlot.CHEST).isEmpty(), !living.getItemBySlot(EquipmentSlot.LEGS).isEmpty(),
                !living.getItemBySlot(EquipmentSlot.FEET).isEmpty());
        RadiantHarm.Dose dose = doses.get(living);
        if (dose == null) {
            if (!(flux.skinWPerM2() * through / 1000 > RadiantHarm.NO_HARM_KW)) return;
            dose = new RadiantHarm.Dose();
            doses.put(living, dose);
        }
        dose.mark = radiantPass;
        RadiantHarm.Result r = RadiantHarm.expose(dose, runtime.clockS(), runtime.tickCount(), flux.skinWPerM2(), through);
        if (!r.exposed()) {
            doses.remove(living);
            return;
        }
        if (r.cue() && living instanceof ServerPlayer player) {
            // a hiss and heat shimmer: the heat is past what a person can stand for long (presentation)
            level.playSound(null, player.getX(), player.getY(), player.getZ(), SoundEvents.FIRE_EXTINGUISH, SoundSource.PLAYERS, 0.5f, 1.6f);
            level.sendParticles(ParticleTypes.WHITE_SMOKE, player.getX(), player.getY() + player.getBbHeight() / 2, player.getZ(),
                    8, 0.4, 0.6, 0.4, 0.01);
        }
        if (r.harm() > 0) living.hurtServer(level, radiantHeat(level), (float) (living.getMaxHealth() * r.harm()));
        if (r.stage() >= RadiantHarm.SECOND) living.addEffect(new MobEffectInstance(MobEffects.WEAKNESS, 40, 0, true, true));
        if (r.stage() >= RadiantHarm.THIRD) living.addEffect(new MobEffectInstance(MobEffects.SLOWNESS, 40, 0, true, true));
    }

    /** The mod's {@code typhon:radiant_heat}; vanilla's on-fire where its data is missing. */
    private static DamageSource radiantHeat(ServerLevel level) {
        var types = level.registryAccess().lookupOrThrow(Registries.DAMAGE_TYPE);
        return new DamageSource(types.get(RADIANT_HEAT).orElseGet(() -> types.getOrThrow(DamageTypes.ON_FIRE)));
    }

    // ---- density currents (products P13c) ----

    /** Doses of density currents by level and entity, kept while the entity is in a passage or its room is not clear. */
    private static final Map<ServerLevel, Map<Entity, PdcHarm.Dose>> PDC = new IdentityHashMap<>();
    /** Blocks of air the enclosure check visits at most: a larger room counts as open (chosen, as the plugin's). */
    static final int ROOM_BLOCKS = 512;

    /** The level's doses, or null where {@code effects.pdcHarm} is off (its doses then go). Doses not looked at in the last two passes go. */
    private static Map<Entity, PdcHarm.Dose> prunePdc(ServerLevel level, WorldRuntime runtime, long pass) {
        if (!runtime.settings.enabled(Settings.EFFECTS_PDC_HARM)) {
            PDC.remove(level);
            return null;
        }
        Map<Entity, PdcHarm.Dose> doses = PDC.computeIfAbsent(level, k -> new IdentityHashMap<>());
        doses.values().removeIf(d -> d.mark < pass - 2);
        return doses;
    }

    /**
     * One look of a density current at a living thing ({@link PdcHarm}), as the plugin's: the passage published at its
     * column, while it passes (or while its closed room is still warm or dusty); its feet and body at the scale of
     * {@code bombs.apparentHitArea}; whether it is in a closed room ({@link #enclosed}); its respirator. The harm is taken
     * as heat, or as suffocation where the ash took more; the push is added to its motion at the world's scale.
     */
    private static void pdc(ServerLevel level, LivingEntity living, WorldRuntime runtime, FieldView view, Map<Entity, PdcHarm.Dose> doses) {
        if (!living.isAlive() || living instanceof ServerPlayer p && (p.isCreative() || p.isSpectator())) {
            doses.remove(living);
            return;
        }
        int x = living.getBlockX(), z = living.getBlockZ();
        FieldView.Current c = view.passage(x, z);
        double clock = runtime.clockS();
        PdcHarm.Dose dose = doses.get(living);
        if (dose == null) {
            if (c == null || !(clock >= c.arrivalS() && clock <= c.endS())) return;
            dose = new PdcHarm.Dose();
            doses.put(living, dose);
        }
        dose.mark = radiantPass;
        ScaleDomain domain = runtime.domainAt(x, z);
        double mpb = domain == null ? 1 : domain.scale.metresPerBlock();
        double blockM = runtime.settings.enabled(Settings.BOMBS_APPARENT_HIT_AREA) ? 1 : mpb;
        double feet = Math.max(0, living.getY() - level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z)) * blockM;
        double factor = living instanceof ServerPlayer player ? TyphonItems.respirator(player.getItemBySlot(EquipmentSlot.HEAD)).particleFactor : 1;
        boolean proof = living.fireImmune() || living.hasEffect(MobEffects.FIRE_RESISTANCE);
        PdcHarm.Result r = PdcHarm.expose(dose, clock, runtime.tickCount(), c,
                new PdcHarm.Body(feet, living.getBbHeight() * blockM, room(level, living, dose), factor, proof));
        if (!r.exposed()) {
            doses.remove(living);
            return;
        }
        if (r.harm() > 0)
            living.hurtServer(level, r.asphyxia() ? level.damageSources().inWall() : radiantHeat(level), (float) (living.getMaxHealth() * r.harm()));
        if (r.pushX() != 0 || r.pushZ() != 0) {
            double tick = me.alex4386.typhon.core.settings.Clock.seconds(runtime.settings, 1); // the push is on the world's clock
            living.push(PdcHarm.blocksPerTick(r.pushX(), mpb, tick), 0, PdcHarm.blocksPerTick(r.pushZ(), mpb, tick));
            living.syncVelocity = true; // a player's client is told of the new motion
        }
    }

    // ---- lahars (products P26f) ----

    /** Doses of lahars by level and entity, kept while the mud reaches the entity. Always on: the flow's physics. */
    private static final Map<ServerLevel, Map<Entity, LaharHarm.Dose>> LAHAR = new IdentityHashMap<>();

    /**
     * One look of a lahar at a living thing ({@link LaharHarm}), as the plugin's: the passage published at its column, its
     * feet and body at the scale of {@code bombs.apparentHitArea}, and whether it stands on a slab or stair floor. The flow
     * pushes it; under the mud it drowns.
     */
    private static void lahar(ServerLevel level, LivingEntity living, WorldRuntime runtime, FieldView view, Map<Entity, LaharHarm.Dose> doses) {
        if (doses == null) return;
        if (!living.isAlive() || living instanceof ServerPlayer p && (p.isCreative() || p.isSpectator())) {
            doses.remove(living);
            return;
        }
        int x = living.getBlockX(), z = living.getBlockZ();
        FieldView.Mudflow m = view.mudflow(x, z);
        double clock = runtime.clockS();
        LaharHarm.Dose dose = doses.get(living);
        if (dose == null) {
            if (m == null || !m.passing(clock)) return;
            dose = new LaharHarm.Dose();
            doses.put(living, dose);
        }
        dose.mark = radiantPass;
        ScaleDomain domain = runtime.domainAt(x, z);
        double mpb = domain == null ? 1 : domain.scale.metresPerBlock();
        double blockM = runtime.settings.enabled(Settings.BOMBS_APPARENT_HIT_AREA) ? 1 : mpb;
        double feet = Math.max(0, living.getY() - level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z)) * blockM;
        LaharHarm.Result r = LaharHarm.expose(dose, clock, runtime.tickCount(), m,
                new LaharHarm.Body(feet, living.getBbHeight() * blockM, raisedFloor(level.getBlockState(living.blockPosition()))));
        if (!r.exposed()) {
            doses.remove(living);
            return;
        }
        if (r.harm() > 0) living.hurtServer(level, level.damageSources().drown(), (float) (living.getMaxHealth() * r.harm()));
        if (r.pushX() != 0 || r.pushZ() != 0) {
            double tick = me.alex4386.typhon.core.settings.Clock.seconds(runtime.settings, 1); // the push is on the world's clock
            living.push(PdcHarm.blocksPerTick(r.pushX(), mpb, tick), 0, PdcHarm.blocksPerTick(r.pushZ(), mpb, tick));
            living.syncVelocity = true;
        }
    }

    /** Whether a block a body stands in is a raised floor: a bottom slab or the lower half of a stair (punishing-hazards note). */
    static boolean raisedFloor(BlockState s) {
        if (s.getBlock() instanceof net.minecraft.world.level.block.SlabBlock)
            return s.getValue(net.minecraft.world.level.block.SlabBlock.TYPE) == net.minecraft.world.level.block.state.properties.SlabType.BOTTOM;
        if (s.getBlock() instanceof net.minecraft.world.level.block.StairBlock)
            return s.getValue(net.minecraft.world.level.block.StairBlock.HALF) == net.minecraft.world.level.block.state.properties.Half.BOTTOM;
        return false;
    }

    /** Blocks the enclosure checks of one pass may fill together (chosen, flag: a bound on the server thread's work). */
    static final int ROOM_BUDGET_BLOCKS = 4 * ROOM_BLOCKS;
    /** Passes an entity's enclosure answer is kept before it is checked again (chosen, flag). */
    static final int ROOM_RECHECK_PASSES = 5;
    private static int roomBudget;

    /**
     * Whether a living thing is in a closed room ({@link #enclosed}), checked again once its last answer is
     * {@link #ROOM_RECHECK_PASSES} old and the pass's {@link #ROOM_BUDGET_BLOCKS} still has room for a full check;
     * else its last answer (open where none).
     */
    private static boolean room(ServerLevel level, LivingEntity living, PdcHarm.Dose dose) {
        boolean due = dose.enclosedPass == Long.MIN_VALUE || radiantPass - dose.enclosedPass >= ROOM_RECHECK_PASSES;
        if (due && roomBudget >= ROOM_BLOCKS) {
            int[] filled = new int[1];
            dose.enclosed = enclosed(level, living, filled);
            dose.enclosedPass = radiantPass;
            roomBudget -= filled[0];
        }
        return dose.enclosed;
    }

    /**
     * Whether a living thing is in a closed room, as the plugin's: the air it stands in, filled block by block through
     * what has no collision (and open doors, trapdoors and gates), reaches neither the open sky (a block at or over its
     * column's motion-blocking height, leaves left out: a canopy is no roof) nor an unloaded chunk within
     * {@link #ROOM_BLOCKS} blocks. Nothing is read in an unloaded chunk. {@code filled[0]} gets the blocks filled.
     */
    static boolean enclosed(ServerLevel level, LivingEntity living, int[] filled) {
        BlockPos start = BlockPos.containing(living.getEyePosition());
        java.util.ArrayDeque<BlockPos> queue = new java.util.ArrayDeque<>();
        it.unimi.dsi.fastutil.longs.LongOpenHashSet visited = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        queue.add(start);
        visited.add(start.asLong());
        while (!queue.isEmpty()) {
            BlockPos b = queue.poll();
            filled[0]++;
            if (level.getChunkSource().getChunkNow(b.getX() >> 4, b.getZ() >> 4) == null) return false;
            if (b.getY() >= level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, b.getX(), b.getZ())) return false;
            if (visited.size() > ROOM_BLOCKS) return false;
            for (net.minecraft.core.Direction d : net.minecraft.core.Direction.values()) {
                BlockPos n = b.relative(d);
                if (level.isOutsideBuildHeight(n) || !visited.add(n.asLong())) continue;
                // a neighbour in an unloaded chunk is not read (that would load it): the air reaches it
                if (level.getChunkSource().getChunkNow(n.getX() >> 4, n.getZ() >> 4) == null) return false;
                BlockState s = level.getBlockState(n);
                boolean open = s.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.OPEN)
                        && s.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.OPEN);
                if (s.getCollisionShape(level, n).isEmpty() || open) queue.add(n);
            }
        }
        return true;
    }

    // ---- setting blocks alight by radiant heat (products P29) ----

    private static final int[] FX = {1, -1, 0, 0, 0, 0}, FY = {0, 0, 1, -1, 0, 0}, FZ = {0, 0, 0, 0, 1, -1};
    /** Leaves, grass, flowers and the like ({@code #typhon:fine_fuel}): only a flame next to them lights them. */
    static final net.minecraft.tags.TagKey<Block> FINE_FUEL = net.minecraft.tags.TagKey.create(Registries.BLOCK,
            Identifier.fromNamespaceAndPath(TyphonMod.MOD_ID, "fine_fuel"));

    /**
     * One ignition the core posted ({@link RadiantIgnition}, {@code effects.radiantIgnition}): fire on the
     * air at the event's face, if the block burns, its class fits the mode, a flame is within one block
     * for a piloted mode, and fire spreads here (the game rule). Server thread.
     */
    public static void ignite(ServerLevel level, RadiantIgnition.Event e) {
        if (level.getChunkSource().getChunkNow(e.x() >> 4, e.z() >> 4) == null) return;
        BlockPos pos = new BlockPos(e.x(), e.y(), e.z());
        BlockPos air = pos.offset(FX[e.face()], FY[e.face()], FZ[e.face()]);
        if (level.getChunkSource().getChunkNow(air.getX() >> 4, air.getZ() >> 4) == null || !level.getBlockState(air).isAir()) return;
        BlockState state = level.getBlockState(pos);
        boolean piloted = RadiantIgnition.piloted(e.mode());
        if (!RadiantIgnition.lights(e.mode(), state.ignitedByLava(), state.is(FINE_FUEL), piloted && flameNear(level, air),
                level.canSpreadFireAround(air))) return;
        level.setBlockAndUpdate(air, net.minecraft.world.level.block.BaseFireBlock.getState(level, air));
    }

    /** A fire, soul fire or lit campfire within one block of {@code at} (chosen). */
    static boolean flameNear(ServerLevel level, BlockPos at) {
        for (BlockPos p : BlockPos.betweenClosed(at.offset(-1, -1, -1), at.offset(1, 1, 1))) {
            if (level.getChunkSource().getChunkNow(p.getX() >> 4, p.getZ() >> 4) == null) continue;
            BlockState s = level.getBlockState(p);
            if (s.is(net.minecraft.tags.BlockTags.FIRE) || net.minecraft.world.level.block.CampfireBlock.isLitCampfire(s)) return true;
        }
        return false;
    }

    // ---- breathing and respirators (products P9) ----

    /** Each player's running dose of ash, kept while they are online. */
    private static final Map<java.util.UUID, Breathing.Dose> DOSES = new java.util.HashMap<>();

    /** The player left: their doses go. */
    static void quit(ServerPlayer player) {
        DOSES.remove(player.getUUID());
        for (Map<Entity, RadiantHarm.Dose> doses : RADIANT.values()) doses.remove(player);
        for (Map<Entity, PdcHarm.Dose> doses : PDC.values()) doses.remove(player);
        for (Map<Entity, LaharHarm.Dose> doses : LAHAR.values()) doses.remove(player);
    }

    /** The server stopped: a dose's clock is its world's, and the next world (single player) has its own. */
    static void clear() {
        DOSES.clear();
        RADIANT.clear();
        PDC.clear();
        LAHAR.clear();
    }

    /**
     * One second of a player breathing ash and gas through what they wear on their head ({@link Breathing}): the
     * gas that gets through sickens and hurts as for mobs, ash above the WHO guideline weakens (no damage), and the
     * respirator wears. Creative and spectating players breathe nothing.
     */
    private static void breathe(ServerLevel level, ServerPlayer player, FieldView view, double clockS, boolean gas, boolean irritation) {
        if (player.isCreative() || player.isSpectator() || !player.isAlive()) return;
        int x = player.getBlockX(), y = player.getBlockY(), z = player.getBlockZ();
        boolean outside = EffectRules.inGas(aboveSurface(level, x, y, z));
        FieldView.Air air = outside ? view.air(x >> 4, z >> 4) : FieldView.Air.NONE;
        float[] ppm = new float[3];
        if (outside) view.gasPpm(x, z, ppm);
        ItemStack head = player.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.HEAD);
        Breathing.Respirator kind = TyphonItems.respirator(head);
        boolean spent = kind == Breathing.Respirator.GAS_MASK && TyphonItems.wear(head) >= 1;
        Breathing.Result r = Breathing.breathe(DOSES.computeIfAbsent(player.getUUID(), k -> new Breathing.Dose()), clockS, air, ppm, kind, spent);
        if (kind == Breathing.Respirator.DUST_MASK) TyphonItems.wear(level, player, head, kind, r.dustWear());
        else if (kind == Breathing.Respirator.GAS_MASK) TyphonItems.wear(level, player, head, kind, r.filterWear());
        if (gas && outside) breathe(level, player, GasHazard.effect(r.gasLevel()));
        // mild irritation (decision D30): weakness while the day's mean is over the guideline, never damage
        if (irritation && r.irritated()) player.addEffect(new MobEffectInstance(MobEffects.WEAKNESS, 40, 0, true, true));
    }

    /** One second of breathing the gas: nausea, then poison; what poison does not touch (the undead) takes the damage itself. */
    private static void breathe(ServerLevel level, LivingEntity living, GasHazard.Effect effect) {
        if (effect.nausea()) living.addEffect(new MobEffectInstance(MobEffects.NAUSEA, 80, 0));
        if (effect.poisonLevel() <= 0) return;
        MobEffectInstance poison = new MobEffectInstance(MobEffects.POISON, 40, effect.poisonLevel() - 1);
        if (living.canBeAffected(poison)) living.addEffect(poison);
        else living.hurtServer(level, level.damageSources().magic(), (float) effect.damagePerSecond());
    }

    /** One second on hot ground: the item takes its dose and is cooked once it has the dose of a furnace. */
    private static void cook(ItemEntity item, float groundC, double cookDose) {
        ItemStack stack = item.getItem();
        Item cooked = COOKED.get(stack.getItem());
        if (cooked == null) return;
        double dose = EffectRules.cookDose(groundC, 1);
        if (!(dose > 0)) return;
        double[] total = DOSE.computeIfAbsent(item, i -> new double[1]);
        total[0] += dose;
        if (total[0] < cookDose) return;
        DOSE.remove(item);
        item.setItem(new ItemStack(cooked, stack.getCount()));
    }

    // ---- what the core shows near players ----

    /** Shows one effect. */
    static void show(ServerLevel level, WorldEffect kind, int x, int y, int z, float intensity) {
        double cx = x + 0.5, cy = y + 0.1, cz = z + 0.5;
        switch (kind) {
            case FUMAROLE -> {
                // a jet of steam: denser where more leaves the ground
                int count = (int) Math.clamp(4 + 2000 * intensity, 4, 24);
                level.sendParticles(ParticleTypes.CLOUD, cx, cy, cz, count, 0.15, 0.4, 0.15, 0.06);
                level.sendParticles(ParticleTypes.CAMPFIRE_COSY_SMOKE, cx, cy, cz, 1, 0.1, 0.1, 0.1, 0.02);
                level.playSound(null, cx, cy, cz, SoundEvents.BREEZE_WIND_CHARGE_BURST, SoundSource.BLOCKS, 0.4f, 0.1f);
            }
            case STEAM -> level.sendParticles(ParticleTypes.CLOUD, cx, cy + 0.5, cz, 3, 0.3, 0.3, 0.3, 0.03);
            case WARM_ROCK -> {
                level.sendParticles(ParticleTypes.WHITE_ASH, cx, cy + 1, cz, 6, 2, 1, 2, 0);
                level.playSound(null, cx, cy, cz, SoundEvents.AMBIENT_BASALT_DELTAS_MOOD, SoundSource.AMBIENT, 0.15f, 0.6f);
            }
            case HISS -> {
                level.sendParticles(ParticleTypes.SMOKE, cx, cy + 1, cz, 4, 1.5, 0.5, 1.5, 0.01);
                level.playSound(null, cx, cy, cz, SoundEvents.FIRE_EXTINGUISH, SoundSource.AMBIENT, 0.15f, 1.6f);
            }
            case RUMBLE -> {
                float near = Math.clamp(intensity, 0f, 1f);
                level.playSound(null, cx, cy, cz, SoundEvents.AMBIENT_BASALT_DELTAS_MOOD, SoundSource.AMBIENT, 0.2f + 0.6f * near, 0.5f);
                level.sendParticles(new BlockParticleOption(ParticleTypes.FALLING_DUST, Blocks.STONE.defaultBlockState()),
                        cx, cy + 2.5, cz, (int) (2 + 10 * near), 2, 0.2, 2, 0);
            }
            case COPPER -> oxidize(level, x, y, z, Math.max(1, (int) intensity));
            case VENT_SPARKS -> level.sendParticles(ParticleTypes.ELECTRIC_SPARK, cx, cy + 1, cz, sparks(intensity), 1.5, 1.5, 1.5, 0.4);
            case FLASH -> bolt(level, cx, Math.clamp(y, level.getMinY(), level.getMaxY() + 64), cz, true);
            case STRIKE -> strike(level, x, z);
            case PDC_SMOKE -> {
                // dark smoke over the cell the dense layer runs through
                double half = Math.max(0.5, intensity / 2);
                level.sendParticles(ParticleTypes.LARGE_SMOKE, x + half, y + 1.5, z + half, smokeCount(intensity), half, 0.6, half, 0.03);
            }
            case DISCOLOURED_WATER -> {
                // ash in the water over a submarine fountain: a pale patch on the surface, and its gas bubbling up
                double spread = Math.max(0.5, intensity / 2), sy = y + 0.9;
                level.sendParticles(DISCOLOURED, cx, sy, cz, discolouredCount(intensity), spread, 0.05, spread, 0);
                level.sendParticles(ParticleTypes.BUBBLE_POP, cx, sy, cz, Math.max(1, discolouredCount(intensity) / 4), spread / 2, 0.05, spread / 2, 0.02);
            }
        }
    }

    /** Discoloured water: the pale green-grey of ash in seawater (a presentation choice). */
    private static final net.minecraft.core.particles.DustParticleOptions DISCOLOURED = new net.minecraft.core.particles.DustParticleOptions(0xA8B890, 2.5f);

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

    /** A vanilla lightning bolt: every client draws it and plays its thunder; a visual one changes nothing. */
    private static void bolt(ServerLevel level, double x, double y, double z, boolean visualOnly) {
        if (level.getChunkSource().getChunkNow((int) Math.floor(x) >> 4, (int) Math.floor(z) >> 4) == null) return;
        LightningBolt bolt = EntityTypes.LIGHTNING_BOLT.create(level, EntitySpawnReason.EVENT);
        if (bolt == null) return;
        bolt.snapTo(x, y, z);
        bolt.setVisualOnly(visualOnly);
        level.addFreshEntity(bolt);
    }

    /**
     * A strike under the plume: a real one where {@code effects.lightningStrikes} is on, landing by
     * vanilla's rules (a rod, a mob in the open, the highest block); only shown where it is off.
     */
    private static void strike(ServerLevel level, int x, int z) {
        if (level.getChunkSource().getChunkNow(x >> 4, z >> 4) == null) return;
        WorldRuntime runtime = runtime(level);
        BlockPos at = ((ServerLevelLightningInvoker) level).typhon$findLightningTargetAround(new BlockPos(x, level.getMinY(), z));
        boolean real = runtime != null && runtime.settings.enabled(Settings.EFFECTS_LIGHTNING_STRIKES);
        bolt(level, at.getX() + 0.5, at.getY(), at.getZ() + 0.5, !real);
    }

    /** One stage of weathering for the copper standing on the ground of a column of cells. */
    private static void oxidize(ServerLevel level, int x0, int y, int z0, int side) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = x0; x < x0 + side; x++) {
            for (int z = z0; z < z0 + side; z++) {
                if (level.getChunkSource().getChunkNow(x >> 4, z >> 4) == null) continue;
                int top = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1;
                for (int by = Math.min(y, top) - 2; by <= Math.max(y, top) + 4; by++) {
                    BlockState there = level.getBlockState(pos.set(x, by, z));
                    if (there.hasBlockEntity()) continue;
                    Identifier key = BuiltInRegistries.BLOCK.getKey(there.getBlock());
                    if (!key.getPath().contains("copper")) continue;
                    String id = key.toString(), to = AlterationTable.target(Alteration.OXIDIZE, id);
                    if (to == null || to.equals(id)) continue;
                    Block target = BuiltInRegistries.BLOCK.getOptional(Identifier.parse(to)).orElse(null);
                    if (target == null) continue;
                    // the same block a stage on: its shape and facing are kept
                    level.setBlock(pos, target.withPropertiesOf(there), Block.UPDATE_ALL);
                }
            }
        }
    }
}
