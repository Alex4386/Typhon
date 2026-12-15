package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.express.Alteration;
import me.alex4386.typhon.core.express.AlterationTable;
import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.gas.GasHazard;
import me.alex4386.typhon.core.products.Breathing;
import me.alex4386.typhon.core.geo.EffectRules;
import me.alex4386.typhon.core.geo.WorldEffect;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.world.WorldRuntime;
import me.alex4386.typhon.fabric.mixin.ServerLevelLightningInvoker;

import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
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
 * {@link GasHazard}); this class only applies it. The same rules as the plugin's TyphonEffects; the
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

    /** Around each player of a dimension Typhon runs in: burn, gas and cooking. */
    static void second(MinecraftServer server) {
        SEEN.clear();
        for (ServerLevel level : server.getAllLevels()) {
            WorldRuntime runtime = runtime(level);
            if (runtime == null || level.players().isEmpty()) continue;
            FieldView view = runtime.view();
            boolean burn = runtime.settings.enabled(Settings.EFFECTS_BURN), gas = runtime.settings.enabled(Settings.EFFECTS_GAS_DAMAGE);
            boolean irritation = runtime.settings.enabled(Settings.EFFECTS_ASH_IRRITATION);
            double cookDose = runtime.settings.get(Settings.EFFECTS_COOK_DOSE);
            for (ServerPlayer player : level.players()) {
                breathe(level, player, view, runtime.clockS(), gas, irritation);
                look(level, player, view, burn, gas, cookDose);
                for (Entity entity : level.getEntities(player, player.getBoundingBox().inflate(REACH, REACH / 2, REACH)))
                    look(level, entity, view, burn, gas, cookDose);
            }
        }
    }

    private static void look(ServerLevel level, Entity entity, FieldView view, boolean burn, boolean gas, double cookDose) {
        if (!SEEN.add(entity)) return;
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

    /** Each player's running dose of ash, kept while they are online. */
    private static final Map<java.util.UUID, Breathing.Dose> DOSES = new java.util.HashMap<>();

    /** The player left: their dose goes. */
    static void quit(ServerPlayer player) {
        DOSES.remove(player.getUUID());
    }

    /** The server stopped: a dose's clock is its world's, and the next world (single player) has its own. */
    static void clear() {
        DOSES.clear();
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
        }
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
