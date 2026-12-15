package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.display.BiomePaint;
import me.alex4386.typhon.core.display.DisplayViewer;
import me.alex4386.typhon.core.products.AshAir;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.world.WorldRuntime;

import io.netty.buffer.Unpooled;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundChunksBiomesPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The ash-fog biomes on Fabric (products plan P9): each player is sent the chunks around them with their biomes
 * swapped for the datapack's ash-fog variants, by {@link ClientboundChunksBiomesPacket} only; nothing is written
 * into the world. What to send is the core's ({@link BiomePaint}, within the visual credit the displays left).
 *
 * <p>A biome is painted with its own tinted variant {@code typhon:ash_fog_<level>/<path>}; one without
 * (other datapacks and mods) with the plain {@code typhon:ash_fog_<level>} where {@code ash.fogForeignBiomes} is
 * on or it is in {@code #typhon:ash_fog_allow}; one in {@code #typhon:ash_fog_deny} never. Cells wholly below the
 * lowest surface of the chunk keep their biomes: caves are not fogged. Server thread only.
 */
public final class FabricAshFog {
    private FabricAshFog() {}

    public static final TagKey<Biome> DENY = TagKey.create(Registries.BIOME, Identifier.fromNamespaceAndPath(TyphonMod.MOD_ID, "ash_fog_deny"));
    public static final TagKey<Biome> ALLOW = TagKey.create(Registries.BIOME, Identifier.fromNamespaceAndPath(TyphonMod.MOD_ID, "ash_fog_allow"));

    private static final Map<UUID, BiomePaint> painters = new HashMap<>();
    private static final Map<UUID, ServerLevel> levels = new HashMap<>();
    /** Per biome registry: what each biome becomes at each level, with and without painting foreign ones. */
    private static final Map<Registry<Biome>, Map<Holder<Biome>, Holder<Biome>[]>[]> variants = new IdentityHashMap<>();

    /** The variant biome id of a biome at a level, or the plain one ({@code path} null). */
    public static Identifier variant(int level, String path) {
        return Identifier.fromNamespaceAndPath(TyphonMod.MOD_ID, "ash_fog_" + level + (path == null ? "" : "/" + path));
    }

    /** After the displays drained: each player's fog, from the visual credit left. */
    static void paint(MinecraftServer server) {
        int distance = server.getPlayerList().getViewDistance();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            ServerLevel level = player.level();
            TyphonMod.Dimension in = TyphonMod.opened(level);
            UUID id = player.getUUID();
            BiomePaint paint = painters.computeIfAbsent(id, k -> new BiomePaint());
            if (levels.put(id, level) != level) paint.reset();
            if (in == null || in.runtime().closed()) continue;
            WorldRuntime runtime = in.runtime();
            DisplayViewer viewer = runtime.displays.find(id);
            if (viewer == null) continue;
            boolean on = runtime.settings.enabled(Settings.ASH_FOG), foreign = runtime.settings.enabled(Settings.ASH_FOG_FOREIGN_BIOMES);
            int radius = Math.min(distance, player.requestedViewDistance());
            paint.tick(runtime.view(), player.getBlockX() >> 4, player.getBlockZ() >> 4, radius, on, viewer,
                    (cx, cz, fog) -> send(player, level, cx, cz, fog, foreign));
        }
    }

    /** The player left the server. */
    static void quit(ServerPlayer player) {
        painters.remove(player.getUUID());
        levels.remove(player.getUUID());
    }

    static void clear() {
        painters.clear();
        levels.clear();
        variants.clear();
    }

    /** A chunk's real biomes went to the players that see it: their painting there is gone. */
    static void realBiomesSent(ServerLevel level, int cx, int cz) {
        for (Map.Entry<UUID, BiomePaint> e : painters.entrySet()) if (levels.get(e.getKey()) == level) e.getValue().forget(cx, cz);
    }

    /** Vanilla sent a chunk to a player (it came into their view): with its real biomes, so their painting there is gone. */
    public static void chunkSent(ServerPlayer player, int cx, int cz) {
        BiomePaint paint = painters.get(player.getUUID());
        if (paint != null) paint.forget(cx, cz);
    }

    /** What the player has painted, for tests. */
    public static BiomePaint painter(UUID player) {
        return painters.get(player);
    }

    private static int send(ServerPlayer player, ServerLevel level, int cx, int cz, int fog, boolean foreign) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
        if (chunk == null) return -1;
        ClientboundChunksBiomesPacket.ChunkBiomeData data = fog == 0 ? new ClientboundChunksBiomesPacket.ChunkBiomeData(chunk)
                : painted(level, chunk, fog, foreign);
        player.connection.send(new ClientboundChunksBiomesPacket(List.of(data)));
        return data.buffer().length + 12;
    }

    /** The chunk's biome data with every cell at or above its lowest surface swapped for its ash-fog variant. */
    static ClientboundChunksBiomesPacket.ChunkBiomeData painted(ServerLevel level, LevelChunk chunk, int fog, boolean foreign) {
        Map<Holder<Biome>, Holder<Biome>[]> map = variants(level.registryAccess().lookupOrThrow(Registries.BIOME), foreign);
        int floor = Integer.MAX_VALUE;
        for (int x = 0; x < 16; x += 5) for (int z = 0; z < 16; z += 5) floor = Math.min(floor, chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x, z));
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        LevelChunkSection[] sections = chunk.getSections();
        int minY = chunk.getMinY();
        for (int i = 0; i < sections.length; i++) {
            PalettedContainerRO<Holder<Biome>> biomes = sections[i].getBiomes();
            int bottom = minY + 16 * i;
            if (bottom + 16 <= floor - 4) {
                biomes.write(buf);
                continue;
            }
            PalettedContainer<Holder<Biome>> copy = biomes.copy();
            for (int y = 0; y < 4; y++) {
                if (bottom + 4 * y + 4 <= floor - 4) continue;
                for (int z = 0; z < 4; z++) {
                    for (int x = 0; x < 4; x++) {
                        Holder<Biome>[] to = map.get(copy.get(x, y, z));
                        if (to != null) copy.getAndSetUnchecked(x, y, z, to[fog - 1]);
                    }
                }
            }
            copy.write(buf);
        }
        return new ClientboundChunksBiomesPacket.ChunkBiomeData(chunk.getPos(), Arrays.copyOf(buf.array(), buf.writerIndex()));
    }

    @SuppressWarnings("unchecked")
    private static Map<Holder<Biome>, Holder<Biome>[]> variants(Registry<Biome> registry, boolean foreign) {
        Map<Holder<Biome>, Holder<Biome>[]>[] both = variants.computeIfAbsent(registry, r -> new Map[2]);
        int k = foreign ? 1 : 0;
        if (both[k] != null) return both[k];
        Map<Holder<Biome>, Holder<Biome>[]> map = new IdentityHashMap<>();
        registry.listElements().forEach(holder -> {
            Identifier id = holder.key().identifier();
            if (id.getNamespace().equals(TyphonMod.MOD_ID) || holder.is(DENY)) return;
            Holder<Biome>[] to = new Holder[AshAir.LEVELS];
            for (int level = 1; level <= AshAir.LEVELS; level++) {
                Holder<Biome> v = id.getNamespace().equals("minecraft") ? lookup(registry, variant(level, id.getPath())) : null;
                if (v == null && (foreign || holder.is(ALLOW))) v = lookup(registry, variant(level, null));
                if (v == null) return;
                to[level - 1] = v;
            }
            map.put(holder, to);
        });
        return both[k] = map;
    }

    private static Holder<Biome> lookup(Registry<Biome> registry, Identifier id) {
        return registry.get(ResourceKey.create(Registries.BIOME, id)).orElse(null);
    }
}
