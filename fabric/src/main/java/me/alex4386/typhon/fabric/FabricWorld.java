package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.express.Alteration;
import me.alex4386.typhon.core.express.AlterationTable;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Palette;

import com.google.gson.JsonElement;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.storage.LevelResource;

import java.nio.file.Path;
import java.util.IdentityHashMap;
import java.util.Map;

/** A dimension of a Fabric server (integrated or dedicated) as the simulation core sees it. */
public record FabricWorld(ServerLevel level) implements HostWorld {
    /**
     * The block each kind is placed as, by kind and silica class ordinal: the core's palette
     * ({@link Palette#placedId}). Null for a read-only kind, and for a classed kind without a class.
     */
    private static final Block[][] PLACED = new Block[BlockKind.values().length][Palette.SilicaClass.values().length];
    /** The kind each block the palette names is read back as: one identity lookup per block read. */
    private static final Map<Block, BlockKind> READ = new IdentityHashMap<>();
    /** The {@link Palette#idNumber} of each block the palette names. */
    private static final Map<Block, Integer> ID_NUMBERS = new IdentityHashMap<>();
    /** The mod's own block each kind is placed as, by ordinal, where it has one; all null in vanilla-compatibility mode. */
    private static final Block[] NATIVE = new Block[BlockKind.values().length];

    static {
        for (BlockKind kind : BlockKind.values())
            for (Palette.SilicaClass silica : Palette.SilicaClass.values()) {
                String id = Palette.placedId(kind, silica);
                if (id != null) PLACED[kind.ordinal()][silica.ordinal()] = block(id);
            }
        for (Map.Entry<String, BlockKind> entry : Palette.naturalIds().entrySet()) READ.put(block(entry.getKey()), entry.getValue());
        for (String id : Palette.ids()) ID_NUMBERS.put(block(id), Palette.idNumber(id));
        // the mod's blocks exist unless the installation is in the mode; each reads back as its kind
        for (Map.Entry<String, Block> entry : TyphonBlocks.blocks().entrySet())
            READ.put(entry.getValue(), Palette.modBlocks().get(entry.getKey()).getFirst().kind());
        for (BlockKind kind : BlockKind.values()) {
            String id = Palette.modPlaced(kind);
            if (id != null) NATIVE[kind.ordinal()] = TyphonBlocks.blocks().get(id);
        }
    }

    /**
     * The block a kind of a silica class (ordinal) is written as now: its mod block outside the mode,
     * else its vanilla stand-in for the class. Null where neither the kind nor the class decides it.
     */
    static Block placed(BlockKind kind, int silica) {
        Block own = TyphonBlocks.placeStandIns() ? null : NATIVE[kind.ordinal()];
        return own != null ? own : PLACED[kind.ordinal()][silica];
    }

    @Override
    public boolean placesStandIns() {
        return TyphonBlocks.placeStandIns();
    }

    static int paletteId(BlockState state) {
        Integer n = ID_NUMBERS.get(state.getBlock());
        return n == null ? -1 : n;
    }

    @Override
    public int paletteId(int x, int y, int z) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
        return chunk == null ? -1 : paletteId(chunk.getBlockState(READ_POS.set(x, y, z)));
    }

    /** As {@link #readSection}, from the section's own palette. */
    @Override
    public boolean readPaletteIds(int sectionX, int sectionY, int sectionZ, byte[] ids) {
        int y = sectionY << 4;
        if (y + 15 < minY() || y >= maxY()) return false;
        LevelChunk chunk = level.getChunkSource().getChunkNow(sectionX, sectionZ);
        if (chunk == null) return false;
        LevelChunkSection section = chunk.getSection(chunk.getSectionIndexFromSectionY(sectionY));
        int i = 0;
        BlockState last = null;
        byte lastId = -1;
        for (int by = 0; by < 16; by++) {
            for (int bz = 0; bz < 16; bz++) {
                for (int bx = 0; bx < 16; bx++) {
                    BlockState state = section.getBlockState(bx, by, bz);
                    if (state != last) {
                        last = state;
                        lastId = (byte) paletteId(state);
                    }
                    ids[i++] = lastId;
                }
            }
        }
        return true;
    }

    /** The block of a palette id; fails for an id the game does not know. */
    static Block block(String id) {
        return BuiltInRegistries.BLOCK.getOptional(net.minecraft.resources.Identifier.parse(id))
                .orElseThrow(() -> new IllegalStateException("the palette's " + id + " is no block of this game"));
    }

    /** The solid floor of a column: the highest block that is neither air nor fluid. */
    public static me.alex4386.typhon.core.platform.BlockPos floor(ServerLevel level, int x, int z) {
        return new me.alex4386.typhon.core.platform.BlockPos(x, level.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z) - 1, z);
    }

    @Override
    public int minY() {
        return level.getMinY();
    }

    @Override
    public int maxY() {
        return level.getMinY() + level.getHeight();
    }

    @Override
    public int seaLevel() {
        return level.getSeaLevel();
    }

    /** The folder vanilla keeps this dimension's {@code region} folder in. */
    @Override
    public Path saveDirectory() {
        return DimensionType.getStorageFolder(level.dimension(), level.getServer().getWorldPath(LevelResource.ROOT));
    }

    /** The position of the block being read. Server thread only, as everything of a HostWorld. */
    private static final BlockPos.MutableBlockPos READ_POS = new BlockPos.MutableBlockPos();

    @Override
    public BlockKind kind(int x, int y, int z) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
        return chunk == null ? BlockKind.AIR : kind(chunk.getBlockState(READ_POS.set(x, y, z)));
    }

    /** The kind of every block state met so far. Server thread only, as everything of a HostWorld. */
    private static final IdentityHashMap<BlockState, BlockKind> KINDS = new IdentityHashMap<>();

    static BlockKind kind(BlockState state) {
        BlockKind kind = KINDS.get(state);
        if (kind == null) KINDS.put(state, kind = classify(state));
        return kind;
    }

    private static BlockKind classify(BlockState state) {
        if (state.isAir()) return BlockKind.AIR;
        if (state.getFluidState().is(FluidTags.WATER)) return BlockKind.WATER; // waterlogged blocks too
        BlockKind placed = READ.get(state.getBlock());
        if (placed != null) return placed;
        if (state.ignitedByLava()) return BlockKind.VEGETATION;
        if (!state.isSolid()) return BlockKind.OTHER; // the thin snow layer and powder snow too
        // what the subsurface fields tell apart among solid ground (RockTable); everything else is the generic crust
        if (state.is(BlockTags.ICE)) return BlockKind.ICE;
        if (state.is(Blocks.SNOW_BLOCK)) return BlockKind.SNOW;
        if (state.is(BlockTags.DIRT) || state.is(Blocks.FARMLAND) || state.is(Blocks.DIRT_PATH)) return BlockKind.SOIL;
        if (state.is(BlockTags.SAND)) return BlockKind.SAND;
        if (state.is(Blocks.GRAVEL)) return BlockKind.GRAVEL;
        if (state.is(Blocks.CLAY)) return BlockKind.CLAY;
        String name = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
        // before the rock they sit in: block expression leaves ore alone unless the world says otherwise
        if (name.endsWith("_ore") || name.equals("ancient_debris") || name.startsWith("raw_") && name.endsWith("_block")) return BlockKind.ORE;
        if (name.contains("deepslate")) return BlockKind.DENSE_ROCK;
        if (name.contains("sandstone") || name.contains("terracotta")) return BlockKind.SEDIMENT;
        return BlockKind.ROCK;
    }

    /** The section's own palette is read directly: no chunk lookup and no position object per block. */
    @Override
    public boolean readSection(int sectionX, int sectionY, int sectionZ, byte[] kinds) {
        int y = sectionY << 4;
        if (y + 15 < minY() || y >= maxY()) return false;
        LevelChunk chunk = level.getChunkSource().getChunkNow(sectionX, sectionZ);
        if (chunk == null) return false;
        LevelChunkSection section = chunk.getSection(chunk.getSectionIndexFromSectionY(sectionY));
        if (section.hasOnlyAir()) {
            java.util.Arrays.fill(kinds, (byte) BlockKind.AIR.ordinal());
            return true;
        }
        int i = 0;
        // blocks come in runs of one state: the map is asked once per run
        BlockState last = null;
        byte lastKind = 0;
        for (int by = 0; by < 16; by++) {
            for (int bz = 0; bz < 16; bz++) {
                for (int bx = 0; bx < 16; bx++) {
                    BlockState state = section.getBlockState(bx, by, bz);
                    if (state != last) {
                        last = state;
                        lastKind = (byte) kind(state).ordinal();
                    }
                    kinds[i++] = lastKind;
                }
            }
        }
        return true;
    }

    /** From the chunk's record of placed blocks ({@link FabricPlacedBlocks}). */
    @Override
    public boolean built(int x, int y, int z) {
        if (y < minY() || y >= maxY()) return false;
        LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
        return chunk != null && FabricPlacedBlocks.get(chunk, x, y, z);
    }

    @Override
    public boolean readBuilt(int sectionX, int sectionY, int sectionZ, long[] mask) {
        int y = sectionY << 4;
        if (y + 15 < minY() || y >= maxY()) return false;
        LevelChunk chunk = level.getChunkSource().getChunkNow(sectionX, sectionZ);
        return chunk != null && FabricPlacedBlocks.read(chunk, sectionY, mask);
    }

    /** The level's rain and thunder and how far the rain has faded in: fields of the level, read on the server thread. */
    @Override
    public me.alex4386.typhon.core.platform.Weather weather() {
        return new me.alex4386.typhon.core.platform.Weather(level.isRaining(), level.isThundering(), level.getRainLevel(1f));
    }

    /** Downfall of every biome asked so far. */
    private static final IdentityHashMap<Biome, Float> DOWNFALL = new IdentityHashMap<>();

    /** The biome at sea level, from the chunk if it is loaded: nothing is loaded or generated to answer. */
    @Override
    public boolean climate(int x, int z, float[] out) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
        if (chunk == null) return false;
        Biome biome = chunk.getNoiseBiome(x >> 2, level.getSeaLevel() >> 2, z >> 2).value();
        out[0] = HostWorld.celsius(biome.getBaseTemperature());
        Float downfall = DOWNFALL.get(biome);
        if (downfall == null) DOWNFALL.put(biome, downfall = downfall(biome));
        out[1] = downfall;
        return true;
    }

    /**
     * The generator's climate noise at a column, from the noise router the world really uses (vanilla's,
     * or a terrain mod's), sampled from the seed: nothing is loaded or generated. A world without a
     * noise generator gives what its biome source's biome tags say.
     */
    @Override
    public me.alex4386.typhon.core.plumbing.TectonicClassifier.Sample terrain(int x, int z) {
        net.minecraft.server.level.ServerChunkCache source = level.getChunkSource();
        net.minecraft.world.level.levelgen.RandomState random = source.randomState();
        int y = level.getSeaLevel();
        if (source.getGenerator() instanceof net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator noise) {
            net.minecraft.world.level.levelgen.NoiseRouter router = noise.generatorSettings().value().noiseRouter();
            return new me.alex4386.typhon.core.plumbing.TectonicClassifier.Sample(random.sampleBlockValueUncached(router.continents(), x, y, z),
                    random.sampleBlockValueUncached(router.erosion(), x, y, z), random.sampleBlockValueUncached(router.ridges(), x, y, z));
        }
        net.minecraft.core.Holder<Biome> biome = source.getGenerator().getBiomeSource().createUncachedResolver(random).getNoiseBiome(x >> 2, y >> 2, z >> 2);
        java.util.Set<String> tags = new java.util.HashSet<>();
        biome.tags().forEach(t -> tags.add(t.location().toString()));
        return me.alex4386.typhon.core.plumbing.TectonicClassifier.Sample.ofBiomeTags(tags);
    }

    /**
     * The generator's ocean floor at a column, from the seed: the chunk generator the world really uses
     * (vanilla's noise, a flat world, or a terrain mod's) works out the column's base height without
     * loading or generating anything. Unknown where it gives the bottom of the world (a void world).
     */
    @Override
    public int generatorHeight(int x, int z) {
        net.minecraft.server.level.ServerChunkCache source = level.getChunkSource();
        int height = source.getGenerator().getBaseHeight(x, z, Heightmap.Types.OCEAN_FLOOR_WG, level, source.randomState());
        return height <= level.getMinY() ? UNKNOWN : height - 1;
    }

    /**
     * Vanilla keeps a biome's downfall private; it is read from the biome's own network encoding.
     * Where that cannot be had, a biome with precipitation counts as 0.5 and one without as 0.
     */
    private float downfall(Biome biome) {
        try {
            JsonElement json = Biome.NETWORK_CODEC.encodeStart(RegistryOps.create(JsonOps.INSTANCE, level.registryAccess()), biome)
                    .result().orElse(null);
            if (json != null && json.isJsonObject() && json.getAsJsonObject().has("downfall"))
                return Math.clamp(json.getAsJsonObject().get("downfall").getAsFloat(), 0f, 1f);
        } catch (RuntimeException e) {
            // falls through to the estimate
        }
        return biome.hasPrecipitation() ? 0.5f : 0f;
    }

    /**
     * A section is loaded while its chunk is loaded in full; nothing is loaded to find out. Not hasChunk: that
     * is true from the ticket on, and reading such a chunk waits on the server thread until it has loaded.
     */
    @Override
    public boolean loaded(int sectionX, int sectionY, int sectionZ) {
        int y = sectionY << 4;
        return y + 15 >= minY() && y < maxY() && level.getChunkSource().getChunkNow(sectionX, sectionZ) != null;
    }

    /** shortcut: no protection mod is asked; every loaded block is open. */
    @Override
    public boolean open(int x, int y, int z) {
        return loaded(x >> 4, y >> 4, z >> 4);
    }

    /** Whether the column's chunk is loaded. */
    public boolean columnLoaded(int x, int z) {
        return level.getChunkSource().getChunkNow(x >> 4, z >> 4) != null;
    }

    @Override
    public void probe(int n, int[] xs, int[] zs, int[] hintY, int reach, int[] floorY, int[] water, byte[] state) {
        int min = minY(), max = maxY();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int i = 0; i < n; i++) {
            int x = xs[i], z = zs[i];
            LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
            if (chunk == null) {
                state[i] = STATE_CLOSED;
                continue;
            }
            // the whole column is loaded, so what is over the floor is always known: from the heightmap
            // (the highest block that is not air), or from the hint where an engine looks under a roof
            int top = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x & 15, z & 15), bottom = min;
            int hint = hintY == null ? UNKNOWN : hintY[i];
            if (hint != UNKNOWN) {
                top = Math.min(top, Math.min(max - 1, hint + reach));
                bottom = Math.max(min, hint - reach);
            }
            int y = top;
            while (y >= bottom && !HostWorld.ground(kind(chunk.getBlockState(pos.set(x, y, z))))) y--;
            if (y < bottom) {
                state[i] = STATE_UNKNOWN;
                continue;
            }
            int depth = 0;
            while (y + depth + 1 < max && chunk.getBlockState(pos.set(x, y + depth + 1, z)).getFluidState().is(FluidTags.WATER)) depth++;
            floorY[i] = y;
            water[i] = depth;
            state[i] = STATE_OPEN;
        }
    }

    /** Natural ground nobody would miss, ore included: no block entity, nothing unbreakable, nothing a player placed. */
    @Override
    public boolean convertible(int x, int y, int z) {
        BlockPos pos = new BlockPos(x, y, z);
        BlockState there = level.getBlockState(pos);
        BlockKind kind = kind(there);
        return HostWorld.ground(kind) && kind != BlockKind.ICE && kind != BlockKind.SNOW
                && !there.hasBlockEntity() && there.getDestroySpeed(level, pos) >= 0 && !built(x, y, z);
    }

    /** The ground under the column rose or sank (products P20d): {@link FabricColumnMoves}. */
    @Override
    public int shiftColumn(int x, int z, int fromY, int dy) {
        return FabricColumnMoves.shift(level, x, z, fromY, dy);
    }

    /** Air, water, or a thin cover that is no solid block (grass, flowers, a snow layer): no block entity, nothing unbreakable or placed. */
    @Override
    public boolean buriable(int x, int y, int z) {
        BlockPos pos = new BlockPos(x, y, z);
        BlockState there = level.getBlockState(pos);
        BlockKind kind = kind(there);
        if (kind == BlockKind.AIR || kind == BlockKind.WATER) return true;
        return (kind == BlockKind.VEGETATION || kind == BlockKind.OTHER) && !there.isSolid() && there.getFluidState().isEmpty()
                && !there.hasBlockEntity() && there.getDestroySpeed(level, pos) >= 0 && !built(x, y, z);
    }

    /** The block of every id the alteration table answered with so far (null: the game has no such block). */
    private static final Map<String, Block> TARGETS = new java.util.HashMap<>();
    /** Most blocks of one tree that are looked at: a forest is not one tree. */
    private static final int TREE_BLOCKS = 256;

    /**
     * The core's alteration table by block id. Plants are this host's routine: a tree is taken as a
     * whole (its leaves when it is killed, leaves and wood when it is removed), anything else that
     * burns goes; what succession grows back is {@link FabricPlants}. These changes are reported like
     * any other block change.
     */
    @Override
    public void alter(int n, int[] xs, int[] ys, int[] zs, byte[] ops) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int i = 0; i < n; i++) {
            pos.set(xs[i], ys[i], zs[i]);
            BlockState there = level.getBlockState(pos);
            Alteration op = Alteration.of(ops[i]);
            if (op == Alteration.EVAPORATE) {
                // standing water boils away: a source or flowing water block, not a waterlogged one
                if (there.is(Blocks.WATER)) {
                    level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
                    level.sendParticles(net.minecraft.core.particles.ParticleTypes.CLOUD, pos.getX() + 0.5, pos.getY() + 0.7, pos.getZ() + 0.5,
                            4, 0.25, 0.2, 0.25, 0.02);
                }
                continue;
            }
            if (op == Alteration.COLLAPSE) {
                // a roof that its load broke: only a block a player placed
                if (built(pos.getX(), pos.getY(), pos.getZ()) && there.getDestroySpeed(level, pos) >= 0) level.destroyBlock(pos.immutable(), true);
                continue;
            }
            if (op == Alteration.WRECK) {
                // glass, a door or masonry a density current broke (products P13): only a block a player placed
                if (built(pos.getX(), pos.getY(), pos.getZ()) && there.getDestroySpeed(level, pos) >= 0) level.destroyBlock(pos.immutable(), false);
                continue;
            }
            if (op == Alteration.CROP_LOSS) {
                // a crop buried past what it survives: the plant goes, the farmland stays
                if (there.is(BlockTags.CROPS)) level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
                continue;
            }
            if (op == Alteration.TOPPLE) {
                // a density current passed: the tree whose trunk this is falls along the flow where it cannot stand
                if (there.is(BlockTags.LOGS)) fell(pos.immutable());
                continue;
            }
            if (op == Alteration.CHAR) {
                // buried in a hot deposit: wood chars through
                if (there.is(BlockTags.LOGS) || there.is(BlockTags.PLANKS)) {
                    BlockState charred = placed(BlockKind.CHARRED_WOOD, 0).defaultBlockState();
                    if (charred.hasProperty(BlockStateProperties.AXIS) && there.hasProperty(BlockStateProperties.AXIS))
                        charred = charred.setValue(BlockStateProperties.AXIS, there.getValue(BlockStateProperties.AXIS));
                    level.setBlock(pos, charred, Block.UPDATE_CLIENTS);
                }
                continue;
            }
            if (op == Alteration.MOSS || op == Alteration.SOIL || op == Alteration.HERB || op == Alteration.SHRUB || op == Alteration.TREE) {
                // plants growing back on killed ground (products P25d)
                FabricPlants.grow(this, pos.immutable(), there, op);
                continue;
            }
            if (there.isAir() || !there.getFluidState().isEmpty() && there.getBlock() instanceof net.minecraft.world.level.block.LiquidBlock) continue;
            if (kind(there) == BlockKind.VEGETATION) {
                if (there.is(BlockTags.LOGS) || there.is(BlockTags.LEAVES)) {
                    AlterationTable.Plants plants = AlterationTable.plants(op);
                    // a trunk lying on the ground was felled (products P13b): no tree to kill or burn as a whole (flag)
                    if (there.is(BlockTags.LOGS) && there.hasProperty(BlockStateProperties.AXIS)
                            && there.getValue(BlockStateProperties.AXIS) != Direction.Axis.Y) continue;
                    if (plants != AlterationTable.Plants.KEEP) tree(pos.immutable(), plants == AlterationTable.Plants.REMOVE);
                    continue;
                }
                // small plants go with heat or acid; what else burns (planks, wool) only where wood lights
                boolean herb = there.is(BlockTags.FLOWERS) || there.is(BlockTags.SAPLINGS) || there.is(BlockTags.CROPS)
                        || there.is(BlockTags.REPLACEABLE_BY_TREES) || there.getBlock() instanceof net.minecraft.world.level.block.VegetationBlock;
                if (herb ? AlterationTable.herbs(op) : AlterationTable.burnables(op))
                    level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
                continue;
            }
            if (there.hasBlockEntity()) continue;
            String id = BuiltInRegistries.BLOCK.getKey(there.getBlock()).toString(), to = AlterationTable.target(op, id);
            if (to == null) continue;
            Block target = TARGETS.computeIfAbsent(to, name -> BuiltInRegistries.BLOCK.getOptional(net.minecraft.resources.Identifier.parse(name)).orElse(null));
            if (target != null && target != there.getBlock()) level.setBlock(pos, target.defaultBlockState(), Block.UPDATE_CLIENTS);
        }
    }

    /** The tallest trunk a felling measures. How far above and below the foot a laid log looks for the ground (blocks). */
    private static final int TRUNK_MAX = 64, GROUND_UP = 2, GROUND_DOWN = 6;

    private boolean loadedAt(BlockPos pos) {
        return level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) != null;
    }

    /** A log standing upright that no player placed: part of a trunk. */
    private boolean uprightLog(BlockPos pos) {
        if (!loadedAt(pos)) return false;
        BlockState state = level.getBlockState(pos);
        if (!state.is(BlockTags.LOGS)) return false;
        if (state.hasProperty(BlockStateProperties.AXIS) && state.getValue(BlockStateProperties.AXIS) != Direction.Axis.Y) return false;
        return !built(pos.getX(), pos.getY(), pos.getZ());
    }

    /** Air, leaves or a thin plant: what a laid log may take the place of and the ground search passes. */
    private boolean passable(BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return state.isAir() || state.is(BlockTags.LEAVES) || !state.isSolid() && state.getFluidState().isEmpty();
    }

    /**
     * A density current passed a tree (products plan P13b, {@link Alteration#TOPPLE}): the tree whose trunk {@code start}
     * is of is measured (species by its wood, trunk height and width in blocks) and the core's {@code TreeFall} asked with
     * the passage published there. A felled tree's leaves go and its trunk lies along the flow on its downstream side, each
     * log on the ground of its column; branches break up (flag: their wood is not kept). A log that would run into something
     * solid or out of the loaded chunks is not laid. Whole-tree work, as {@link #tree}: bounded by {@link #TREE_BLOCKS}.
     */
    private void fell(BlockPos start) {
        if (!uprightLog(start)) return;
        TyphonMod.Dimension in = TyphonMod.opened(level);
        if (in == null) return;
        me.alex4386.typhon.core.world.WorldRuntime runtime = in.runtime();
        BlockState wood = level.getBlockState(start);
        BlockPos foot = start;
        for (int i = 0; i < TRUNK_MAX && uprightLog(foot.below()); i++) foot = foot.below();
        int trunk = 0;
        for (BlockPos b = foot; trunk < TRUNK_MAX && uprightLog(b); b = b.above()) trunk++;
        // a 2x2 trunk: the square of upright logs at the foot that holds it
        int width = 1, cx = foot.getX(), cz = foot.getZ();
        for (int dx = -1; dx <= 0 && width == 1; dx++) {
            for (int dz = -1; dz <= 0 && width == 1; dz++) {
                boolean all = true;
                for (int i = 0; i < 2 && all; i++)
                    for (int j = 0; j < 2 && all; j++) all = uprightLog(new BlockPos(foot.getX() + dx + i, foot.getY(), foot.getZ() + dz + j));
                if (all) {
                    width = 2;
                    cx = foot.getX() + dx;
                    cz = foot.getZ() + dz;
                }
            }
        }
        me.alex4386.typhon.core.field.FieldView.Current passage = runtime.view().passage(foot.getX(), foot.getZ());
        if (passage == null) return;
        me.alex4386.typhon.core.field.ScaleDomain domain = runtime.domainAt(foot.getX(), foot.getZ());
        double mpb = domain != null ? domain.scale.metresPerBlock() : runtime.settings.get(me.alex4386.typhon.core.settings.Settings.SCALE_HORIZONTAL);
        me.alex4386.typhon.core.products.pdc.TreeFall.Mode mode = me.alex4386.typhon.core.products.pdc.TreeFall.Mode.of(
                runtime.settings.get(me.alex4386.typhon.core.settings.Settings.EFFECTS_TREE_SIZE));
        String id = BuiltInRegistries.BLOCK.getKey(wood.getBlock()).toString();
        me.alex4386.typhon.core.products.pdc.TreeFall.Fall fall = me.alex4386.typhon.core.products.pdc.TreeFall.fall(passage,
                me.alex4386.typhon.core.products.pdc.TreeFall.size(mode, id, trunk, width, mpb));
        if (fall == null) return;

        // the tree: its logs and leaves joined to the trunk
        java.util.ArrayDeque<BlockPos> open = new java.util.ArrayDeque<>();
        java.util.HashSet<BlockPos> seen = new java.util.HashSet<>();
        java.util.List<BlockPos> parts = new java.util.ArrayList<>();
        for (int i = 0; i < width; i++) for (int j = 0; j < width; j++) {
            BlockPos b = new BlockPos(cx + i, foot.getY(), cz + j);
            if (seen.add(b)) open.add(b);
        }
        while (!open.isEmpty() && seen.size() <= TREE_BLOCKS) {
            BlockPos at = open.poll();
            BlockState state = level.getBlockState(at);
            if (!state.is(BlockTags.LOGS) && !state.is(BlockTags.LEAVES) || built(at.getX(), at.getY(), at.getZ()) || at.getY() < foot.getY()) continue;
            parts.add(at);
            for (int dy = -1; dy <= 1; dy++)
                for (int dz = -1; dz <= 1; dz++)
                    for (int dx = -1; dx <= 1; dx++) {
                        BlockPos next = at.offset(dx, dy, dz);
                        if (loadedAt(next) && seen.add(next)) open.add(next);
                    }
        }
        for (BlockPos b : parts) level.setBlock(b, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);

        // the trunk lies along the flow from its own columns, as wide and as thick as it stood
        BlockState laid = wood.hasProperty(BlockStateProperties.AXIS)
                ? wood.setValue(BlockStateProperties.AXIS, fall.axis() == AXIS_X ? Direction.Axis.X : Direction.Axis.Z) : wood;
        int sx = fall.stepX(), sz = fall.stepZ();
        for (int j = 0; j < width; j++) {
            int x0 = sx != 0 ? (sx > 0 ? cx : cx + width - 1) : cx + j, z0 = sz != 0 ? (sz > 0 ? cz : cz + width - 1) : cz + j;
            for (int i = 0; i < trunk; i++) {
                BlockPos top = new BlockPos(x0 + i * sx, foot.getY() + GROUND_UP, z0 + i * sz);
                if (!loadedAt(top) || !passable(top)) break; // something stands in the way
                BlockPos ground = null;
                for (BlockPos b = top.below(); b.getY() >= foot.getY() - GROUND_DOWN; b = b.below()) {
                    if (!passable(b)) {
                        ground = b;
                        break;
                    }
                }
                if (ground == null) continue; // a drop: the log is lost down it (flag)
                for (int k = 0; k < width; k++) {
                    BlockPos at = ground.above(1 + k);
                    if (passable(at) && !built(at.getX(), at.getY(), at.getZ())) level.setBlock(at, laid, Block.UPDATE_CLIENTS);
                }
            }
        }
    }

    /** The tree a block is of: its leaves go, and its wood too where it is removed. */
    private void tree(BlockPos start, boolean wood) {
        java.util.ArrayDeque<BlockPos> open = new java.util.ArrayDeque<>();
        java.util.HashSet<BlockPos> seen = new java.util.HashSet<>();
        open.add(start);
        seen.add(start);
        while (!open.isEmpty() && seen.size() <= TREE_BLOCKS) {
            BlockPos at = open.poll();
            BlockState state = level.getBlockState(at);
            boolean log = state.is(BlockTags.LOGS), leaves = state.is(BlockTags.LEAVES);
            if (!log && !leaves) continue;
            if (leaves || wood) level.setBlock(at, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
            for (int dy = -1; dy <= 1; dy++)
                for (int dz = -1; dz <= 1; dz++)
                    for (int dx = -1; dx <= 1; dx++) {
                        BlockPos next = at.offset(dx, dy, dz);
                        if (level.getChunkSource().getChunkNow(next.getX() >> 4, next.getZ() >> 4) != null && seen.add(next)) open.add(next);
                    }
        }
    }

    @Override
    public void place(int n, int[] xs, int[] ys, int[] zs, BlockKind[] kinds, byte[] modes, byte[] axes, byte[] silica) {
        place(n, xs, ys, zs, kinds, modes, axes, silica, null);
    }

    @Override
    public void place(int n, int[] xs, int[] ys, int[] zs, BlockKind[] kinds, byte[] modes, byte[] axes, byte[] silica, boolean[] refused) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        // the core keeps its cached reads up to date for what it writes itself
        TyphonMod.coreWrites = true;
        try {
            for (int i = 0; i < n; i++) {
                pos.set(xs[i], ys[i], zs[i]);
                if (modes[i] == MODE_CONVERT) {
                    BlockState there = level.getBlockState(pos);
                    // natural ground only: nothing a player would miss, nothing that cannot be broken
                    if (!HostWorld.ground(kind(there)) || there.hasBlockEntity() || there.getDestroySpeed(level, pos) < 0) {
                        if (refused != null) refused[i] = true;
                        continue;
                    }
                }
                byte axis = axes == null ? AXIS_Y : axes[i];
                int cls = silica == null ? 0 : silica[i];
                if (modes[i] == MODE_UPDATE) settle(pos, kinds[i], axis, cls);
                else set(pos, kinds[i], axis, cls);
                // what core wrote is no player's block, also where it was the same block already
                LevelChunk chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
                if (chunk != null) FabricPlacedBlocks.set(chunk, pos.getX(), pos.getY(), pos.getZ(), false);
            }
        } finally {
            TyphonMod.coreWrites = false;
        }
    }

    /**
     * Places a block as a player would: the game works out its state from its neighbours (a potent sulfur
     * block under water over magma is a geyser) and its neighbours are told.
     */
    private void settle(BlockPos pos, BlockKind kind, byte axis, int silica) {
        Block block = placed(kind, silica);
        if (block == null) throw new IllegalArgumentException(kind + " is not placed without its silica class");
        level.setBlock(pos, Block.updateFromNeighbourShapes(oriented(block.defaultBlockState(), axis), level, pos), Block.UPDATE_ALL);
    }

    /** The biome of the 4 x 4 x 4 cell around a block; clients see it when the chunk is sent again. */
    @Override
    public void setBiome(int x, int y, int z, String biomeId) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
        if (chunk == null) return;
        var key = net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.BIOME,
                net.minecraft.resources.Identifier.parse(biomeId));
        var biome = level.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.BIOME).get(key).orElse(null);
        if (biome == null) return;
        int index = chunk.getSectionIndex(y);
        if (index < 0 || index >= chunk.getSectionsCount()) return;
        LevelChunkSection section = chunk.getSection(index);
        int qx = x >> 2, qy = y >> 2, qz = z >> 2;
        if (section.getNoiseBiome(qx & 3, qy & 3, qz & 3) == biome) return;
        // the section's biomes are copied once with the one cell changed, as /fillbiome does
        section.fillBiomesFromNoise((bx, by, bz) -> bx == qx && by == qy && bz == qz ? biome : section.getNoiseBiome(bx & 3, by & 3, bz & 3),
                (x >> 4) << 2, chunk.getSectionYFromSectionIndex(index) << 2, (z >> 4) << 2);
        chunk.markUnsaved();
        BIOME_CHUNKS.add(chunk);
    }

    /** Chunks whose biomes changed since they were last sent: sent again once per tick. */
    static final java.util.Set<LevelChunk> BIOME_CHUNKS = java.util.Collections.newSetFromMap(new IdentityHashMap<>());

    /** Sends the chunks whose biomes changed to the players that see them. */
    public void resendBiomes() {
        if (BIOME_CHUNKS.isEmpty()) return;
        java.util.List<net.minecraft.world.level.chunk.ChunkAccess> mine = new java.util.ArrayList<>();
        for (var it = BIOME_CHUNKS.iterator(); it.hasNext(); ) {
            LevelChunk chunk = it.next();
            if (chunk.getLevel() != level) continue;
            mine.add(chunk);
            it.remove();
            FabricAshFog.realBiomesSent(level, chunk.getPos().x(), chunk.getPos().z());
        }
        if (!mine.isEmpty()) level.getChunkSource().chunkMap.resendBiomesForChunks(mine);
    }

    /** Sets one block; for the mod's own code and tests. */
    public void place(int x, int y, int z, BlockKind kind) {
        set(new BlockPos(x, y, z), kind, AXIS_Y, 0);
    }

    /** A block with an axis (basalt, a log) pointing along {@code axis}; any other block as it is. */
    static BlockState oriented(BlockState state, byte axis) {
        if (axis == AXIS_Y || !state.hasProperty(BlockStateProperties.AXIS)) return state;
        return state.setValue(BlockStateProperties.AXIS, axis == AXIS_X ? Direction.Axis.X : Direction.Axis.Z);
    }

    private void set(BlockPos pos, BlockKind kind, byte axis, int silica) {
        Block block = placed(kind, silica);
        if (block == null) throw new IllegalArgumentException(kind + " is not placed without its silica class");
        // No neighbour or shape updates and no onPlace: a lava block placed here gets no fluid tick, and
        // nothing around it is told to react. Clients are told, light and heightmaps follow as always.
        level.setBlock(pos, oriented(block.defaultBlockState(), axis),
                Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SKIP_ON_PLACE);
    }
}
