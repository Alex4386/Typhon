package me.alex4386.plugin.typhon.nms;

import io.netty.buffer.Unpooled;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundChunksBiomesPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.levelgen.Heightmap;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;

import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * The ash-fog biomes on Paper (products plan P9): a chunk sent to one player with its biomes swapped for the
 * built-in datapack's ash-fog variants, by {@link ClientboundChunksBiomesPacket} only; nothing is written into
 * the world. The same rules as the Fabric mod's {@code FabricAshFog}: a biome's own tinted variant
 * {@code typhon:ash_fog_<level>/<path>}, else the plain {@code typhon:ash_fog_<level>} where foreign biomes are
 * painted or the biome is in {@code #typhon:ash_fog_allow}, never one in {@code #typhon:ash_fog_deny}; cells wholly
 * below the lowest surface of the chunk keep their biomes. Call on the thread that owns the chunk.
 */
public final class AshFogBiomes {
    private AshFogBiomes() {}

    /** Fog levels of the datapack. */
    public static final int LEVELS = me.alex4386.typhon.core.products.AshAir.LEVELS;
    static final TagKey<Biome> DENY = TagKey.create(Registries.BIOME, Identifier.fromNamespaceAndPath("typhon", "ash_fog_deny"));
    static final TagKey<Biome> ALLOW = TagKey.create(Registries.BIOME, Identifier.fromNamespaceAndPath("typhon", "ash_fog_allow"));

    /** Per biome registry: what each biome becomes at each level, without and with painting foreign ones. */
    private static final Map<Registry<Biome>, Map<Holder<Biome>, Holder<Biome>[]>[]> variants = new IdentityHashMap<>();

    /**
     * Sends chunk {@code cx, cz} of the player's world painted at {@code fog}, or its real biomes for 0. Answers the
     * bytes sent, or -1 where the chunk is not loaded.
     */
    public static int send(Player player, int cx, int cz, int fog, boolean foreign) {
        ServerPlayer handle = ((CraftPlayer) player).getHandle();
        ServerLevel level = handle.level();
        LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
        if (chunk == null) return -1;
        ClientboundChunksBiomesPacket.ChunkBiomeData data = fog == 0 ? new ClientboundChunksBiomesPacket.ChunkBiomeData(chunk)
                : painted(level, chunk, fog, foreign);
        handle.connection.send(new ClientboundChunksBiomesPacket(List.of(data)));
        return data.buffer().length + 12;
    }

    /** Whether the datapack's biomes are in the server's registry (the pack was enabled at start). */
    public static boolean available(org.bukkit.World world) {
        ServerLevel level = ((org.bukkit.craftbukkit.CraftWorld) world).getHandle();
        return level.registryAccess().lookupOrThrow(Registries.BIOME)
                .get(ResourceKey.create(Registries.BIOME, Identifier.fromNamespaceAndPath("typhon", "ash_fog_1"))).isPresent();
    }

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
    private static synchronized Map<Holder<Biome>, Holder<Biome>[]> variants(Registry<Biome> registry, boolean foreign) {
        Map<Holder<Biome>, Holder<Biome>[]>[] both = variants.computeIfAbsent(registry, r -> new Map[2]);
        int k = foreign ? 1 : 0;
        if (both[k] != null) return both[k];
        Map<Holder<Biome>, Holder<Biome>[]> map = new IdentityHashMap<>();
        registry.listElements().forEach(holder -> {
            Identifier id = holder.key().identifier();
            if (id.getNamespace().equals("typhon") || holder.is(DENY)) return;
            Holder<Biome>[] to = new Holder[LEVELS];
            for (int level = 1; level <= LEVELS; level++) {
                Holder<Biome> v = id.getNamespace().equals("minecraft") ? lookup(registry, "ash_fog_" + level + "/" + id.getPath()) : null;
                if (v == null && (foreign || holder.is(ALLOW))) v = lookup(registry, "ash_fog_" + level);
                if (v == null) return;
                to[level - 1] = v;
            }
            map.put(holder, to);
        });
        return both[k] = map;
    }

    private static Holder<Biome> lookup(Registry<Biome> registry, String path) {
        return registry.get(ResourceKey.create(Registries.BIOME, Identifier.fromNamespaceAndPath("typhon", path))).orElse(null);
    }
}
