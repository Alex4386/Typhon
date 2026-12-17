package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.radiant.RadiantField;
import me.alex4386.typhon.core.radiant.RadiantHarm;
import me.alex4386.typhon.core.radiant.RadiantIgnition;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.world.WorldRuntime;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.Vec3;

import java.util.Set;

/**
 * Radiant heat (products P29, step R5) on a real server: {@code LavaField} lava kept running by an
 * effusive vent (a vanilla lava pool is no source) burns a pig beside it with {@code typhon:radiant_heat}
 * and sets a plank at its edge alight, piloted by a lit campfire next to the plank (a campfire spreads no
 * fire). With both switches off neither happens.
 */
public class RadiantHeatGameTest {
    private static final ResourceKey<DamageType> RADIANT_HEAT = ResourceKey.create(Registries.DAMAGE_TYPE,
            Identifier.fromNamespaceAndPath(TyphonMod.MOD_ID, "radiant_heat"));
    /** The vent's effusion rate (m³/s), after the channel is filled to a drawn block at once: it keeps the lava running. */
    private static final double RATE_M3_PER_S = 10;

    /** One real second as the server runs it: 20 ticks of the world and its reads and writes, the once-a-second look, the fires. */
    private static void second(MinecraftServer server, ServerLevel level, WorldRuntime runtime) {
        for (int i = 0; i < 20; i++) {
            runtime.tick(1, Long.MAX_VALUE);
            runtime.serveAll();
            runtime.drainIgnitions(e -> FabricEffects.ignite(level, e));
        }
        FabricEffects.second(server);
    }

    private static boolean radiant(DamageSource source) {
        return source != null && source.is(RADIANT_HEAT);
    }

    // In a dimension of its own (a copy of the flat overworld, in the gametest data's flat_all_dimensions
    // preset), as the fissure test: its vent's lava and the heat it leaves in the ground outlive it.
    @GameTest(maxTicks = 400, dimension = "typhon-test:radiant")
    public void lavaBurnsAMobAndLightsAPlankBesideIt(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        BlockPos origin = helper.absolutePos(new BlockPos(4, 0, 4));
        CommandSourceStack source = server.createCommandSourceStack().withLevel(level).withPosition(Vec3.atCenterOf(origin))
                .withSuppressedOutput();
        FabricVolcano left = TyphonMod.volcanoes.get("radianttest"); // by a failed run
        if (left != null) {
            left.lava().freezeAll(left.in.world());
            TyphonMod.remove(left);
        }
        // the flat test world has one block under its sea level: too thin to derive the underground scale from
        server.getCommands().performPrefixedCommand(source, "typhon settings world scale.underground 50");
        server.getCommands().performPrefixedCommand(source, "typhon create radianttest manual at " + origin.getX() + " " + origin.getY() + " "
                + origin.getZ() + " " + level.dimension().identifier());
        FabricVolcano volcano = TyphonMod.volcanoes.get("radianttest");
        helper.assertTrue(volcano != null, "the volcano is made");
        volcano.enabled(false); // only the lava is under test
        WorldRuntime runtime = volcano.in.runtime();
        int x = volcano.x, y = volcano.y, z = volcano.z;

        // A channel three columns wide in a stone platform one block high, closed a block south of the vent
        // and open to the north: the vent's lava runs along it and out, its top at the platform's, so that its
        // crust is stirred in and stays thin. (In a closed pit of the same size the still pool's crust grew so
        // fast that a plank on its rim fell under 13.4 kW/m² before it lit, as Babrauskas' times say.) A pig stands on the
        // rim to the east of the vent; a plank on the rim to the west, a lit campfire beside the plank
        // (within one block of the air over the plank's east face).
        for (int dx = -4; dx <= 4; dx++)
            for (int dz = -4; dz <= 4; dz++) {
                boolean pit = Math.abs(dx) <= 1 && dz <= 1;
                level.setBlock(new BlockPos(x + dx, y + 1, z + dz), (pit ? Blocks.AIR : Blocks.STONE).defaultBlockState(), Block.UPDATE_CLIENTS);
                for (int up = 2; up <= 4; up++) level.setBlock(new BlockPos(x + dx, y + up, z + dz), Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
            }
        BlockPos plank = new BlockPos(x - 2, y + 2, z), campfire = plank.south(), fire = plank.east();
        level.setBlock(plank, Blocks.OAK_PLANKS.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(campfire, Blocks.CAMPFIRE.defaultBlockState(), Block.UPDATE_ALL);
        Pig pig = EntityTypes.PIG.spawn(level, new BlockPos(x + 2, y + 2, z), EntitySpawnReason.COMMAND);
        helper.assertTrue(pig != null, "the pig is spawned");
        pig.setNoAi(true);
        pig.setPersistenceRequired();
        // a player to look around (looks run around players only), out of it: a spectator takes no heat
        ServerPlayer player = DisplayGameTest.player(level, new DisplayGameTest.Capture(), "radiant-watch");
        player.teleportTo(level, x + 0.5, y + 6, z + 8.5, Set.of(), 0, 0, true);
        player.setGameMode(net.minecraft.world.level.GameType.SPECTATOR);

        // fire spreads only near players by default; here it may anywhere, so that only the switches decide
        int spreadRadius = level.getGameRules().get(GameRules.FIRE_SPREAD_RADIUS_AROUND_PLAYER);
        level.getGameRules().set(GameRules.FIRE_SPREAD_RADIUS_AROUND_PLAYER, -1, server);
        // the other heat effects off: only radiant heat may hurt the pig
        runtime.settings.set(Settings.EFFECTS_BURN, 0);
        runtime.settings.set(Settings.EFFECTS_GAS_DAMAGE, 0);
        runtime.settings.set(Settings.EFFECTS_RADIANT_HARM, 0);
        runtime.settings.set(Settings.EFFECTS_RADIANT_IGNITION, 0);
        try {
            // a drawn block of fresh lava in the channel beside the vent at once, then the vent keeps it running
            Magma basalt = new Magma(50, 1150, 0, 0);
            double block = volcano.scale().columnAreaM2() * runtime.settings.get(Settings.SCALE_LAVA_DISPLAY_THICKNESS);
            for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) volcano.lava().add(x + dx, z + dz, block, basalt);
            volcano.lava().source(x, z, RATE_M3_PER_S, basalt);
            long end = System.nanoTime() + 60_000_000_000L;
            while (!(TyphonMod.holdsLava(level, new BlockPos(x - 1, y + 1, z)) && TyphonMod.holdsLava(level, new BlockPos(x + 1, y + 1, z)))
                    && System.nanoTime() < end) second(server, level, runtime);
            helper.assertTrue(TyphonMod.holdsLava(level, new BlockPos(x - 1, y + 1, z)) && TyphonMod.holdsLava(level, new BlockPos(x + 1, y + 1, z)),
                    "the vent's lava fills the channel: " + volcano.lava().stats() + "; west " + level.getBlockState(new BlockPos(x - 1, y + 1, z))
                            + " " + volcano.lava().thicknessM(x - 1, z) + " m, east " + level.getBlockState(new BlockPos(x + 1, y + 1, z)) + " "
                            + volcano.lava().thicknessM(x + 1, z) + " m, vent " + volcano.lava().thicknessM(x, z) + " m at " + x + " " + y + " " + z
                            + ", the floor read " + runtime.reads.floorY(x - 1, z, -9999) + " " + runtime.reads.floorY(x, z, -9999) + " "
                            + runtime.reads.floorY(x + 1, z, -9999) + ", pending writes " + runtime.writes.pending()
                            + ", the volcano's dimension open " + (TyphonMod.dimension(level).runtime() == runtime));

            // switched off: no answer, no harm, no fire
            for (int i = 0; i < 5; i++) second(server, level, runtime);
            helper.assertTrue(runtime.radiant.flux(pig.getId()) == null, "off: the field answers nothing");
            helper.assertTrue(pig.getHealth() == pig.getMaxHealth() && !radiant(pig.getLastDamageSource()),
                    "off: the pig is unhurt, " + pig.getHealth() + " of " + pig.getMaxHealth());
            helper.assertTrue(!level.getBlockState(fire).is(BlockTags.FIRE) && level.getBlockState(plank).is(Blocks.OAK_PLANKS),
                    "off: the plank does not burn, " + level.getBlockState(fire));

            // switched on (their defaults): first the flux at the pig and on the plank's face
            runtime.settings.set(Settings.EFFECTS_RADIANT_HARM, Settings.INHERIT);
            runtime.settings.set(Settings.EFFECTS_RADIANT_IGNITION, Settings.INHERIT);
            helper.assertTrue(runtime.settings.enabled(Settings.EFFECTS_RADIANT_HARM) && runtime.settings.enabled(Settings.EFFECTS_RADIANT_IGNITION),
                    "both switches are on by default");
            RadiantField.Flux atPig = null;
            RadiantField.CandidateFlux onPlank = null;
            float before = pig.getHealth();
            end = System.nanoTime() + 60_000_000_000L;
            while ((atPig == null || onPlank == null) && System.nanoTime() < end) {
                second(server, level, runtime);
                if (atPig == null) {
                    atPig = runtime.radiant.flux(pig.getId());
                    before = pig.getHealth();
                }
                if (onPlank == null) onPlank = runtime.radiant.candidateFlux(plank.getX(), plank.getY(), plank.getZ());
            }
            helper.assertTrue(atPig != null && atPig.skinWPerM2() / 1000 > RadiantHarm.CUE_KW,
                    "the pig's skin gets more than the tenability limit (2.5 kW/m²): " + (atPig == null ? "no answer" : atPig.skinWPerM2() + " W/m², faces "
                            + java.util.Arrays.toString(atPig.facesWPerM2())) + "; pig at " + pig.position() + ", vent " + x + " " + y + " " + z + ", "
                            + volcano.scale() + ", " + volcano.lava().stats() + ", patches " + runtime.radiant.sources().patches()
                            + ", plank " + onPlank);
            helper.assertTrue(onPlank != null && onPlank.face() == 0 && onPlank.fluxW() / 1000 >= RadiantIgnition.WOOD_PILOTED_KW,
                    "the plank's face to the lava (+x) gets what lights wood with a flame: " + onPlank);
            TyphonMod.LOGGER.info(String.format("Typhon game test: radiant flux %.1f kW/m² at the pig, %.1f kW/m² on the plank's face",
                    atPig.skinWPerM2() / 1000, onPlank.fluxW() / 1000));

            // then the pig takes radiant heat damage and the plank burns
            end = System.nanoTime() + 60_000_000_000L;
            boolean hurt = false, burning = false;
            while (!(hurt && burning) && System.nanoTime() < end) {
                second(server, level, runtime);
                hurt |= radiant(pig.getLastDamageSource()) && pig.getHealth() < before;
                burning |= level.getBlockState(fire).is(BlockTags.FIRE);
            }
            helper.assertTrue(hurt, "the pig takes typhon:radiant_heat damage: " + pig.getHealth() + " of " + before + ", last "
                    + pig.getLastDamageSource());
            helper.assertTrue(burning, "the plank is set alight on its face to the lava: " + level.getBlockState(fire) + ", "
                    + runtime.radiant.ignition.posted + " posted; " + runtime.radiant.scans + " scans, " + runtime.radiant.ignition.passes
                    + " passes, " + runtime.radiant.ignition.overflowed + " overflowed, last candidates " + runtime.radiant.lastCandidates
                    + ", the plank's face now " + runtime.radiant.candidateFlux(plank.getX(), plank.getY(), plank.getZ()) + ", the plank "
                    + level.getBlockState(plank) + ", the campfire " + level.getBlockState(campfire) + ", raining " + level.isRaining()
                    + ", clock " + runtime.clockS() + " s, " + volcano.lava().stats());
        } finally {
            runtime.settings.set(Settings.EFFECTS_RADIANT_HARM, Settings.INHERIT);
            runtime.settings.set(Settings.EFFECTS_RADIANT_IGNITION, Settings.INHERIT);
            runtime.settings.set(Settings.EFFECTS_BURN, Settings.INHERIT);
            runtime.settings.set(Settings.EFFECTS_GAS_DAMAGE, Settings.INHERIT);
            level.getGameRules().set(GameRules.FIRE_SPREAD_RADIUS_AROUND_PLAYER, spreadRadius, server);
            FabricEffects.quit(player);
            server.getPlayerList().remove(player);
            pig.discard();
            level.setBlock(fire, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
            volcano.lava().source(x, z, 0, new Magma(50, 1150, 0, 0));
            volcano.lava().freezeAll(volcano.in.world());
            for (int i = 0; i < 400 && (volcano.lava().stats().waitingCells() > 0 || runtime.writes.pending() > 0); i++) {
                runtime.tick(1);
                runtime.serveAll();
            }
            TyphonMod.remove(volcano);
        }
        helper.succeed();
    }
}
