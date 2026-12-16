package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.products.AshAir;
import me.alex4386.typhon.core.products.Breathing;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.world.WorldRuntime;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundChunksBiomesPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.List;
import java.util.Set;

/**
 * Products step P9 on a real server, in both modes: the datapack's ash-fog biomes load, a vanilla client is sent
 * its chunks painted where the air holds ash and its real biomes back when it clears, and a dust mask from the
 * right recipe (the mod's item, or a vanilla item with components in vanilla-compatibility mode) wears in ash.
 */
public class AshFogGameTest {
    @GameTest
    public void everyOverworldBiomeHasItsAshFogVariants(GameTestHelper helper) {
        Registry<Biome> biomes = helper.getLevel().registryAccess().lookupOrThrow(Registries.BIOME);
        int overworld = 0, variants = 0;
        for (Holder<Biome> b : biomes.getTagOrEmpty(BiomeTags.IS_OVERWORLD)) {
            Identifier id = b.unwrapKey().orElseThrow().identifier();
            if (!id.getNamespace().equals("minecraft")) continue; // the datapack paints other mods' biomes with the plain level
            overworld++;
            for (int level = 1; level <= AshAir.LEVELS; level++) {
                helper.assertTrue(biomes.get(FabricAshFog.variant(level, id.getPath())).isPresent(), "level " + level + " of " + id);
                variants++;
            }
        }
        for (int level = 1; level <= AshAir.LEVELS; level++) helper.assertTrue(biomes.get(FabricAshFog.variant(level, null)).isPresent(), "the plain level " + level);
        helper.assertTrue(overworld > 50 && variants == overworld * AshAir.LEVELS, "every vanilla overworld biome looked at: " + overworld);
        helper.succeed();
    }

    @GameTest
    public void aVanillaClientIsSentAshFogWhereTheAirHoldsAshAndItsRealBiomesWhenItClears(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        WorldRuntime runtime = TyphonMod.dimension(level).runtime();
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        DisplayGameTest.Capture link = new DisplayGameTest.Capture();
        ServerPlayer player = DisplayGameTest.player(level, link, "ash-fog");
        int cx = origin.getX() >> 4, cz = origin.getZ() >> 4;
        try {
            player.teleportTo(level, origin.getX() + 0.5, origin.getY() + 2, origin.getZ() + 0.5, Set.of(), 0, 0, true);
            helper.assertTrue(runtime.settings.enabled(Settings.ASH_FOG), "ash.fog is on by default");
            synchronized (runtime) {
                runtime.view().air(cx, cz, new FieldView.Air(2, 1e-3f, 1e-4f, 1e-3f, 300));
                runtime.view().publish();
            }
            step(server, runtime);
            ClientboundChunksBiomesPacket painted = biomes(link.sent, cx, cz);
            helper.assertTrue(painted != null, "the player's chunk was sent painted: " + link.sent.size() + " packets sent, the air "
                    + runtime.view().air(cx, cz).fogLevel() + ", the viewer " + (runtime.displays.find(player.getUUID()) != null)
                    + ", the runtime open " + !runtime.closed() + " and the dimension's " + (TyphonMod.dimension(level).runtime() == runtime)
                    + ", painted level " + (FabricAshFog.painter(player.getUUID()) == null ? "none" : FabricAshFog.painter(player.getUUID()).level(cx, cz)));
            helper.assertTrue(FabricAshFog.painter(player.getUUID()).level(cx, cz) == 2, "and is known to be at level 2");
            LevelChunk chunk = level.getChunk(cx, cz);
            int surface = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, origin.getX() & 15, origin.getZ() & 15) + 1;
            Holder<Biome> real = level.getBiome(new BlockPos(origin.getX(), surface, origin.getZ()));
            Holder<Biome> shown = read(painted, chunk, origin.getX(), surface, origin.getZ());
            String path = real.unwrapKey().orElseThrow().identifier().getPath();
            Registry<Biome> biomes = level.registryAccess().lookupOrThrow(Registries.BIOME);
            ResourceKey<Biome> want = ResourceKey.create(Registries.BIOME, FabricAshFog.variant(2, path));
            if (biomes.get(want).isEmpty()) want = ResourceKey.create(Registries.BIOME, FabricAshFog.variant(2, null)); // a biome without its own
            helper.assertTrue(shown.is(want), "above ground the client sees " + want.identifier() + ", not " + shown.unwrapKey());
            Holder<Biome> deep = read(painted, chunk, origin.getX(), level.getMinY() + 2, origin.getZ());
            helper.assertTrue(deep.is(level.getBiome(new BlockPos(origin.getX(), level.getMinY() + 2, origin.getZ())).unwrapKey().orElseThrow()),
                    "far below the surface the biome is the real one");

            link.sent.clear();
            synchronized (runtime) {
                runtime.view().air(cx, cz, null);
                runtime.view().publish();
            }
            step(server, runtime);
            ClientboundChunksBiomesPacket restored = biomes(link.sent, cx, cz);
            helper.assertTrue(restored != null, "the chunk was sent again when the ash cleared");
            helper.assertTrue(read(restored, chunk, origin.getX(), surface, origin.getZ()).is(real.unwrapKey().orElseThrow()), "with its real biome");
            helper.assertTrue(FabricAshFog.painter(player.getUUID()).level(cx, cz) == 0, "and is known to be real");
        } finally {
            synchronized (runtime) {
                runtime.view().air(cx, cz, null);
                runtime.view().publish();
            }
            FabricDisplays.quit(player);
            FabricAshFog.quit(player);
            FabricEffects.quit(player);
            server.getPlayerList().remove(player);
        }
        helper.succeed();
    }

    @GameTest
    public void aDustMaskFromItsRecipeWearsInAsh(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        WorldRuntime runtime = TyphonMod.dimension(level).runtime();
        boolean mod = TyphonItems.dustMask != null;
        String id = mod ? "typhon:dust_mask" : "typhon:vanilla/dust_mask";
        var holder = server.getRecipeManager().byKey(ResourceKey.create(Registries.RECIPE, Identifier.parse(id)));
        helper.assertTrue(holder.isPresent(), "the recipe " + id + " is loaded in this mode");
        String other = mod ? "typhon:vanilla/dust_mask" : "typhon:dust_mask";
        helper.assertTrue(server.getRecipeManager().byKey(ResourceKey.create(Registries.RECIPE, Identifier.parse(other))).isEmpty(),
                "and " + other + " is not");
        @SuppressWarnings("unchecked")
        Recipe<CraftingInput> recipe = (Recipe<CraftingInput>) holder.get().value();
        ItemStack mask = recipe.assemble(CraftingInput.of(3, 1, List.of(new ItemStack(Items.PAPER), new ItemStack(Items.PAPER), new ItemStack(Items.STRING))));
        helper.assertTrue(TyphonItems.respirator(mask) == Breathing.Respirator.DUST_MASK, "it is a dust mask: " + mask);

        // a real player: the game test's mock player always counts as creative, and creative players breathe nothing
        ServerPlayer player = DisplayGameTest.player(level, new DisplayGameTest.Capture(), "ash-mask");
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        int top = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, origin.getX(), origin.getZ());
        player.teleportTo(level, origin.getX() + 0.5, top, origin.getZ() + 0.5, Set.of(), 0, 0, true);
        player.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
        player.setItemSlot(EquipmentSlot.HEAD, mask);
        FabricEffects.second(server);
        for (int i = 0; i < 20; i++) runtime.tick(1, Long.MAX_VALUE);
        // set after the ticks: the world's own sampling clears air it finds no ash for
        synchronized (runtime) {
            runtime.view().air(origin.getX() >> 4, origin.getZ() >> 4, new FieldView.Air(4, 1e-3f, 1e-4f, 1e-3f, 10));
            runtime.view().publish();
        }
        FabricEffects.second(server);
        ItemStack worn = player.getItemBySlot(EquipmentSlot.HEAD);
        double wear = TyphonItems.wear(worn);
        // 1 g/m³ for 20 ticks of the world clock at 30 L/min, 95 % held, over 200 mg
        double dt = 20 * runtime.settings.get(Settings.SCALE_TIME);
        double expected = 1e-3 * Breathing.BREATHING_M3_PER_S * dt * Breathing.DUST_MASK_EFFICIENCY / Breathing.DUST_MASK_CAPACITY_KG;
        helper.assertTrue(Math.abs(wear - expected) < 1e-3 * expected + 1e-9, "the mask wore by its held mass: " + wear + " of " + expected + " (mode " + player.gameMode() + ")");
        helper.assertTrue(worn.getDamageValue() == (int) Math.floor(wear * worn.getMaxDamage()), "shown as damage: " + worn.getDamageValue());
        // a blow to the wearer does not wear it: its damage is the filter's only
        int before = worn.getDamageValue();
        player.connection.handleAcceptPlayerLoad(new net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket()); // a loaded client can be hurt
        float health = player.getHealth();
        player.hurtServer(level, level.damageSources().generic(), 4);
        helper.assertTrue(player.getHealth() < health, "the blow landed");
        helper.assertTrue(player.getItemBySlot(EquipmentSlot.HEAD).getDamageValue() == before, "a blow does not wear the mask");
        synchronized (runtime) {
            runtime.view().air(origin.getX() >> 4, origin.getZ() >> 4, null);
            runtime.view().publish();
        }
        FabricEffects.quit(player);
        server.getPlayerList().remove(player);
        helper.succeed();
    }

    private static void step(MinecraftServer server, WorldRuntime runtime) {
        FabricDisplays.report(server);
        runtime.tick(1, Long.MAX_VALUE);
        FabricDisplays.drain(server);
        FabricAshFog.paint(server);
    }

    private static ClientboundChunksBiomesPacket biomes(List<Packet<?>> sent, int cx, int cz) {
        ClientboundChunksBiomesPacket last = null;
        for (Packet<?> p : sent) {
            if (p instanceof ClientboundChunksBiomesPacket b && b.chunkBiomeData().stream().anyMatch(d -> d.pos().x() == cx && d.pos().z() == cz)) last = b;
        }
        return last;
    }

    /** The biome a client reads from the packet at a block. */
    private static Holder<Biome> read(ClientboundChunksBiomesPacket packet, LevelChunk chunk, int x, int y, int z) {
        var buf = packet.chunkBiomeData().getFirst().getReadBuffer();
        LevelChunkSection[] sections = chunk.getSections();
        int index = chunk.getSectionIndex(y);
        Holder<Biome> found = null;
        for (int i = 0; i < sections.length; i++) {
            PalettedContainer<Holder<Biome>> copy = sections[i].getBiomes().copy();
            copy.read(buf);
            if (i == index) found = copy.get((x & 15) >> 2, (y & 15) >> 2, (z & 15) >> 2);
        }
        return found;
    }
}
