package me.alex4386.plugin.typhon;

import me.alex4386.plugin.typhon.volcano.Volcano;
import me.alex4386.plugin.typhon.volcano.intrusions.VolcanoMetamorphism;
import me.alex4386.typhon.core.express.Alteration;
import me.alex4386.typhon.core.express.AlterationTable;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.BlockPos;
import me.alex4386.typhon.core.platform.Host;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Palette;

import org.bukkit.Bukkit;
import org.bukkit.ChunkSnapshot;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.TileState;

import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Map;
import java.util.logging.Level;

/** The Paper server as the simulation core sees it. */
public final class TyphonHost implements Host {
    public static final TyphonHost INSTANCE = new TyphonHost();

    /**
     * The block each kind is placed as, by kind and silica class ordinal: the core's palette
     * ({@link Palette#placedId}). Null for a read-only kind, and for a classed kind without a class.
     */
    private static final Material[][] PLACED = new Material[BlockKind.values().length][Palette.SilicaClass.values().length];
    /** The kind each block the palette names is read back as. */
    private static final Map<Material, BlockKind> READ = new EnumMap<>(Material.class);
    /** The {@link Palette#idNumber} of each material, by ordinal; -1 for a material the palette does not name. */
    private static final byte[] ID_NUMBERS = new byte[Material.values().length];

    static {
        java.util.Arrays.fill(ID_NUMBERS, (byte) -1);
        for (String id : Palette.ids()) ID_NUMBERS[material(id).ordinal()] = (byte) Palette.idNumber(id);
        for (BlockKind kind : BlockKind.values())
            for (Palette.SilicaClass silica : Palette.SilicaClass.values()) {
                String id = Palette.placedId(kind, silica);
                if (id != null) PLACED[kind.ordinal()][silica.ordinal()] = material(id);
            }
        for (Map.Entry<String, BlockKind> entry : Palette.naturalIds().entrySet()) READ.put(material(entry.getKey()), entry.getValue());
    }

    /** The material of a palette id; fails for an id this server does not know. */
    static Material material(String id) {
        Material material = Material.matchMaterial(id);
        if (material == null) throw new IllegalStateException("the palette's " + id + " is no block of this server");
        return material;
    }

    private TyphonHost() {}

    @Override
    public HostWorld world(String name) {
        World world = Bukkit.getWorld(name);
        return world == null ? null : world(world);
    }

    public static HostWorld world(World world) {
        return new BukkitWorld(world, null, saveDirectory(world));
    }

    /** The world for an engine that wants to hear of each block it wrote. */
    public static HostWorld world(World world, Writes writes) {
        return new BukkitWorld(world, writes, saveDirectory(world));
    }

    /** What an engine adds to its block writes: called on the thread that writes, after {@code block} was set. The block is the palette's. */
    public interface Writes {
        void written(Block block, BlockKind kind);
    }

    @Override
    public Runnable repeat(Runnable task, long periodTicks) {
        int id = TyphonScheduler.registerGlobalTask(task, periodTicks);
        return () -> TyphonScheduler.unregisterTask(id);
    }

    /** config.yml: the global overrides are its {@code settings:} section. */
    @Override
    public Path globalSettingsFile() {
        return TyphonPlugin.plugin.getDataFolder().toPath().resolve("config.yml");
    }

    /**
     * The folder the server keeps a world's chunks in: {@code dimensions/<namespace>/<path>} of the
     * world's key under the level folder, which is where Minecraft 26 stores every dimension, the
     * overworld included (the same folder the Fabric mod takes from the game). It follows from the
     * world's path and key alone and never from what has been saved so far: a world gets the same
     * folder on its first start, before a single chunk is on disk, as on every later one.
     */
    public static Path saveDirectory(World world) {
        // worked out once per world: the engines make a HostWorld per step
        return SAVE_DIRECTORIES.computeIfAbsent(world.getUID(), id -> findSaveDirectory(world));
    }

    private static final Map<java.util.UUID, Path> SAVE_DIRECTORIES = new java.util.concurrent.ConcurrentHashMap<>();

    /** A world unloaded: its folder is looked for again if it comes back. */
    static void forget(World world) {
        SAVE_DIRECTORIES.remove(world.getUID());
    }

    private static Path findSaveDirectory(World world) {
        Path root = world.getWorldPath();
        Path dimension = Path.of("dimensions", world.getKey().getNamespace()).resolve(world.getKey().getKey());
        // a server whose API already answers with the dimension's own folder
        return root.endsWith(dimension) ? root : root.resolve(dimension);
    }

    @Override
    public void log(System.Logger.Level level, String message) {
        Level julLevel = switch (level) {
            case ERROR -> Level.SEVERE;
            case WARNING -> Level.WARNING;
            case INFO -> Level.INFO;
            default -> Level.FINE;
        };
        TyphonPlugin.plugin.getLogger().log(julLevel, message);
    }

    /** The {@link Palette#idNumber} of a material, or -1 for one the palette does not name. */
    public static int paletteId(Material material) {
        return ID_NUMBERS[material.ordinal()];
    }

    /** The kind of every material asked so far: one array read per block. Filled lazily, as tags need a running server. */
    private static final BlockKind[] KINDS = new BlockKind[Material.values().length];

    static BlockKind kind(Material material) {
        BlockKind kind = KINDS[material.ordinal()];
        if (kind == null) KINDS[material.ordinal()] = kind = classify(material);
        return kind;
    }

    private static BlockKind classify(Material material) {
        if (material.isAir()) return BlockKind.AIR;
        BlockKind named = READ.get(material);
        if (named != null) return named;
        if (Tag.LEAVES.isTagged(material) || Tag.LOGS.isTagged(material) || material.isBurnable()) return BlockKind.VEGETATION;
        if (!material.isSolid()) return BlockKind.OTHER; // the thin snow layer and powder snow too
        // what the subsurface fields tell apart among solid ground (RockTable); everything else is the generic crust
        if (Tag.ICE.isTagged(material)) return BlockKind.ICE;
        if (material == Material.SNOW_BLOCK) return BlockKind.SNOW;
        if (Tag.DIRT.isTagged(material) || material == Material.FARMLAND || material == Material.DIRT_PATH) return BlockKind.SOIL;
        if (Tag.SAND.isTagged(material)) return BlockKind.SAND;
        if (material == Material.GRAVEL) return BlockKind.GRAVEL;
        if (material == Material.CLAY) return BlockKind.CLAY;
        String name = material.name();
        // before the rock they sit in: block expression leaves ore alone unless the world says otherwise
        if (name.endsWith("_ORE") || material == Material.ANCIENT_DEBRIS || name.startsWith("RAW_") && name.endsWith("_BLOCK")) return BlockKind.ORE;
        if (name.contains("DEEPSLATE")) return BlockKind.DENSE_ROCK;
        if (name.contains("SANDSTONE") || name.contains("TERRACOTTA")) return BlockKind.SEDIMENT;
        return BlockKind.ROCK;
    }

    /** The kind a bulk read gives a material: as {@link #kind}, with the plants that only grow in water read as the water they stand in. */
    private static byte bulkKind(Material material) {
        return switch (material) {
            case WATER, KELP, KELP_PLANT, SEAGRASS, TALL_SEAGRASS, BUBBLE_COLUMN -> (byte) BlockKind.WATER.ordinal();
            default -> (byte) kind(material).ordinal();
        };
    }

    /** The chunk snapshot the calling thread took last, kept for the tick: an engine reads several sections of one chunk in a row. */
    private static final class Snapshot {
        java.util.UUID world;
        int chunkX, chunkZ, tick = -1;
        ChunkSnapshot blocks;
    }

    private static final ThreadLocal<Snapshot> SNAPSHOT = ThreadLocal.withInitial(Snapshot::new);

    /** Chunks whose biomes changed this tick, by world and column: each is sent again once, on the next tick. */
    private static final java.util.Set<String> BIOMES_CHANGED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * Bukkit's setBiome changes the chunk but sends nothing: the chunk is sent again to who sees it,
     * once for every change in the tick, as the Fabric mod resends biomes.
     */
    private static void resendBiomes(World world, int chunkX, int chunkZ) {
        String key = world.getUID() + ":" + chunkX + ":" + chunkZ;
        if (!BIOMES_CHANGED.add(key)) return;
        TyphonScheduler.runDelayed(world.getChunkAt(chunkX, chunkZ), () -> {
            BIOMES_CHANGED.remove(key);
            if (world.isChunkLoaded(chunkX, chunkZ)) {
                world.refreshChunk(chunkX, chunkZ);
                TyphonDisplays.realBiomesSent(world, chunkX, chunkZ); // the ash fog painted there is gone on the clients
            }
        }, 1);
    }

    private record BukkitWorld(World world, Writes writes, Path saveDirectory) implements HostWorld {
        @Override
        public int minY() {
            return world.getMinHeight();
        }

        @Override
        public int maxY() {
            return world.getMaxHeight();
        }

        @Override
        public int seaLevel() {
            return world.getSeaLevel();
        }

        @Override
        public BlockKind kind(int x, int y, int z) {
            if (!world.isChunkLoaded(x >> 4, z >> 4)) return BlockKind.AIR; // asking would load it
            Block block = world.getBlockAt(x, y, z);
            return TyphonUtils.containsLiquidWater(block) ? BlockKind.WATER : TyphonHost.kind(block.getType());
        }

        /** Loaded and owned by this thread (Folia). Loads nothing. */
        private boolean chunkOpen(int chunkX, int chunkZ) {
            return world.isChunkLoaded(chunkX, chunkZ)
                    && (!TyphonMultithreading.isPaperMultithread || Bukkit.isOwnedByCurrentRegion(world, chunkX, chunkZ));
        }

        @Override
        public boolean loaded(int sectionX, int sectionY, int sectionZ) {
            int y = sectionY << 4;
            return y + 15 >= world.getMinHeight() && y < world.getMaxHeight() && chunkOpen(sectionX, sectionZ);
        }

        /** Loaded, owned by this thread, and not protected at this block. */
        @Override
        public boolean open(int x, int y, int z) {
            return y >= world.getMinHeight() && y < world.getMaxHeight() && chunkOpen(x >> 4, z >> 4)
                    && TyphonBlocks.canModifyBlock(new Location(world, x, y, z));
        }

        /**
         * Through a snapshot of the chunk's block palettes (no light, no biomes): 4096 palette reads
         * instead of 4096 block objects. Water inside another block (waterlogged) reads as that block.
         */
        @Override
        public boolean readSection(int sectionX, int sectionY, int sectionZ, byte[] kinds) {
            if (!loaded(sectionX, sectionY, sectionZ)) return false;
            ChunkSnapshot blocks = snapshot(sectionX, sectionZ);
            int y0 = sectionY << 4, i = 0;
            for (int y = 0; y < 16; y++)
                for (int z = 0; z < 16; z++)
                    for (int x = 0; x < 16; x++) kinds[i++] = bulkKind(blocks.getBlockType(x, y0 + y, z));
            return true;
        }

        /** The snapshot of a loaded chunk this thread took this tick, or a new one. */
        private ChunkSnapshot snapshot(int chunkX, int chunkZ) {
            Snapshot cache = SNAPSHOT.get();
            int tick = Bukkit.getCurrentTick();
            if (cache.blocks == null || cache.tick != tick || cache.chunkX != chunkX || cache.chunkZ != chunkZ
                    || !world.getUID().equals(cache.world)) {
                cache.blocks = world.getChunkAt(chunkX, chunkZ).getChunkSnapshot(false, false, false);
                cache.world = world.getUID();
                cache.chunkX = chunkX;
                cache.chunkZ = chunkZ;
                cache.tick = tick;
            }
            return cache.blocks;
        }

        @Override
        public int paletteId(int x, int y, int z) {
            if (!world.isChunkLoaded(x >> 4, z >> 4)) return -1; // asking would load it
            return TyphonHost.paletteId(world.getBlockAt(x, y, z).getType());
        }

        /** From the chunk's record of placed blocks ({@link TyphonPlacedBlocks}). */
        @Override
        public boolean built(int x, int y, int z) {
            return y >= world.getMinHeight() && y < world.getMaxHeight() && chunkOpen(x >> 4, z >> 4)
                    && TyphonPlacedBlocks.get(world, x, y, z);
        }

        @Override
        public boolean readBuilt(int sectionX, int sectionY, int sectionZ, long[] mask) {
            return loaded(sectionX, sectionY, sectionZ) && TyphonPlacedBlocks.read(world, sectionX, sectionY, sectionZ, mask);
        }

        /** The ids of a section from the same snapshot as {@link #readSection}. */
        @Override
        public boolean readPaletteIds(int sectionX, int sectionY, int sectionZ, byte[] ids) {
            if (!loaded(sectionX, sectionY, sectionZ)) return false;
            ChunkSnapshot blocks = snapshot(sectionX, sectionZ);
            int y0 = sectionY << 4, i = 0;
            for (int y = 0; y < 16; y++)
                for (int z = 0; z < 16; z++)
                    for (int x = 0; x < 16; x++) ids[i++] = ID_NUMBERS[blocks.getBlockType(x, y0 + y, z).ordinal()];
            return true;
        }

        /** The biome at sea level, where the chunk is loaded and this thread's: nothing is loaded or generated to answer. */
        @Override
        public boolean climate(int x, int z, float[] out) {
            if (!chunkOpen(x >> 4, z >> 4)) return false;
            int y = world.getSeaLevel();
            out[0] = HostWorld.celsius((float) world.getTemperature(x, y, z));
            out[1] = (float) Math.clamp(world.getHumidity(x, y, z), 0, 1);
            return true;
        }

        /**
         * The world's storm and thunder, read on the thread that ticks the worlds (Folia: the global
         * region, which owns the weather). Bukkit has no rain level: the rain is full while it storms.
         */
        @Override
        public me.alex4386.typhon.core.platform.Weather weather() {
            return new me.alex4386.typhon.core.platform.Weather(world.hasStorm(), world.isThundering(), Double.NaN);
        }

        @Override
        public me.alex4386.typhon.core.plumbing.TectonicClassifier.Sample terrain(int x, int z) {
            return TyphonTerrain.sample(world, x, z);
        }

        @Override
        public int generatorHeight(int x, int z) {
            return TyphonTerrain.height(world, x, z);
        }

        @Override
        public void probe(int n, int[] xs, int[] zs, int[] hintY, int reach, int[] floorY, int[] water, byte[] state) {
            int min = world.getMinHeight(), max = world.getMaxHeight();
            for (int i = 0; i < n; i++) {
                int x = xs[i], z = zs[i];
                if (!chunkOpen(x >> 4, z >> 4)) {
                    state[i] = STATE_CLOSED;
                    continue;
                }
                // the whole column is loaded, so what is over the floor is always known: from the heightmap
                // (the highest block that is not air), or from the hint where an engine looks under a roof
                int top = world.getHighestBlockYAt(x, z, HeightMap.WORLD_SURFACE), bottom = min;
                int hint = hintY == null ? UNKNOWN : hintY[i];
                if (hint != UNKNOWN) {
                    top = Math.min(top, Math.min(max - 1, hint + reach));
                    bottom = Math.max(min, hint - reach);
                }
                int y = top;
                while (y >= bottom && !HostWorld.ground(kind(x, y, z))) y--;
                if (y < bottom) {
                    state[i] = STATE_UNKNOWN;
                    continue;
                }
                // protection is asked where the lava would stand
                if (!TyphonBlocks.canModifyBlock(new Location(world, x, Math.min(y + 1, max - 1), z))) {
                    state[i] = STATE_CLOSED;
                    continue;
                }
                int depth = 0;
                while (y + depth + 1 < max && TyphonUtils.containsLiquidWater(world.getBlockAt(x, y + depth + 1, z))) depth++;
                floorY[i] = y;
                water[i] = depth;
                state[i] = STATE_OPEN;
            }
        }

        /** Natural ground nobody would miss, ore included: no container, nothing unbreakable, nothing a player placed. */
        @Override
        public boolean convertible(int x, int y, int z) {
            Block block = world.getBlockAt(x, y, z);
            Material there = block.getType();
            BlockKind kind = TyphonHost.kind(there);
            return HostWorld.ground(kind) && kind != BlockKind.ICE && kind != BlockKind.SNOW
                    && there.getHardness() >= 0 && !(block.getState(false) instanceof TileState)
                    && !TyphonPlacedBlocks.get(world, x, y, z);
        }

        /**
         * The ground under the column rose or sank (products P20d): {@link TyphonColumnMoves}. Refused where this thread
         * does not own the chunk. The chunk snapshot this thread holds is dropped: the column changed under it.
         */
        @Override
        public int shiftColumn(int x, int z, int fromY, int dy) {
            int top = TyphonColumnMoves.shift(world, x, z, fromY, dy);
            if (top != UNKNOWN) SNAPSHOT.get().blocks = null;
            return top;
        }

        /** Air, water, or a thin cover that is no solid block (grass, flowers, a snow layer): no container, nothing unbreakable or placed. */
        @Override
        public boolean buriable(int x, int y, int z) {
            Block block = world.getBlockAt(x, y, z);
            Material there = block.getType();
            BlockKind kind = TyphonHost.kind(there);
            if (kind == BlockKind.AIR || kind == BlockKind.WATER) return true;
            return (kind == BlockKind.VEGETATION || kind == BlockKind.OTHER) && !there.isSolid() && !block.isLiquid()
                    && there.getHardness() >= 0 && !(block.getState(false) instanceof TileState)
                    && !TyphonPlacedBlocks.get(world, x, y, z);
        }

        /**
         * The core's alteration table by block id; trees and other plants by the plugin's own routines
         * (a tree dies or goes as a whole), and {@link TyphonPlants} for what succession grows back. The
         * caller owns the chunk; a protected block is left alone.
         */
        @Override
        public void alter(int n, int[] xs, int[] ys, int[] zs, byte[] ops) {
            if (TyphonPlugin.isShuttingdown) return;
            for (int i = 0; i < n; i++) {
                Block block = world.getBlockAt(xs[i], ys[i], zs[i]);
                Material there = block.getType();
                Alteration op = Alteration.of(ops[i]);
                if (op == Alteration.EVAPORATE) {
                    // standing water boils away: a source or flowing water block, not a waterlogged one
                    if (there == Material.WATER && TyphonBlocks.canModifyBlock(block.getLocation())
                            && TyphonBlocks.setBlockTypeFromCore(block, Material.AIR, false)) {
                        TyphonUtils.createRisingSteam(block.getLocation(), 1, 2, true);
                        TyphonWorlds.changed(block);
                    }
                    continue;
                }
                if (op == Alteration.COLLAPSE) {
                    // a roof that its load broke: only a block a player placed
                    if (TyphonPlacedBlocks.get(world, xs[i], ys[i], zs[i]) && TyphonBlocks.canModifyBlock(block.getLocation())) {
                        Block other = TyphonPlacedBlocks.partner(block);
                        Material otherWas = other == null ? null : other.getType();
                        TyphonPlacedBlocks.set(block, false);
                        world.playSound(block.getLocation().add(0.5, 0.5, 0.5), org.bukkit.Sound.BLOCK_WOOD_BREAK, org.bukkit.SoundCategory.BLOCKS, 1, 0.7f);
                        block.breakNaturally();
                        TyphonWorlds.changed(block);
                        TyphonPlacedBlocks.tookWith(other, otherWas);
                    }
                    continue;
                }
                if (op == Alteration.WRECK) {
                    // glass, a door or masonry a density current broke (products P13): only a block a player placed. No drops, as
                    // on Fabric: the core books its glass or rubble into the deposit as debris
                    if (TyphonPlacedBlocks.get(world, xs[i], ys[i], zs[i]) && TyphonBlocks.canModifyBlock(block.getLocation())) {
                        org.bukkit.block.data.BlockData broken = block.getBlockData();
                        org.bukkit.Location centre = block.getLocation().add(0.5, 0.5, 0.5);
                        // a door's other half: the game takes it with this one, and no event says so
                        Block other = TyphonPlacedBlocks.partner(block);
                        Material otherWas = other == null ? null : other.getType();
                        TyphonPlacedBlocks.set(block, false);
                        if (TyphonBlocks.setBlockTypeFromCore(block, Material.AIR, true)) {
                            world.playSound(centre, broken.getSoundGroup().getBreakSound(), org.bukkit.SoundCategory.BLOCKS, 1, 1);
                            world.spawnParticle(org.bukkit.Particle.BLOCK, centre, 16, 0.25, 0.25, 0.25, broken);
                            TyphonWorlds.changed(block);
                            TyphonPlacedBlocks.tookWith(other, otherWas);
                        }
                    }
                    continue;
                }
                if (op == Alteration.CROP_LOSS) {
                    // a crop buried past what it survives: the plant goes, the farmland stays
                    if (Tag.CROPS.isTagged(there) && TyphonBlocks.canModifyBlock(block.getLocation())
                            && TyphonBlocks.setBlockTypeFromCore(block, Material.AIR, false)) TyphonWorlds.changed(block);
                    continue;
                }
                if (op == Alteration.TOPPLE) {
                    // a density current passed: the tree whose trunk this is falls along the flow where it cannot stand
                    if (Tag.LOGS.isTagged(there) && TyphonBlocks.canModifyBlock(block.getLocation()))
                        VolcanoMetamorphism.fellTree(block, TyphonWorlds.opened(world), b -> chunkOpen(b.getX() >> 4, b.getZ() >> 4),
                                b -> TyphonPlacedBlocks.get(world, b.getX(), b.getY(), b.getZ()));
                    continue;
                }
                if (op == Alteration.CHAR) {
                    // buried in a hot deposit: wood chars through
                    if ((Tag.LOGS.isTagged(there) || Tag.PLANKS.isTagged(there)) && TyphonBlocks.canModifyBlock(block.getLocation())
                            && TyphonBlocks.setBlockTypeFromCore(block, PLACED[BlockKind.CHARRED_WOOD.ordinal()][0], false)) TyphonWorlds.changed(block);
                    continue;
                }
                if (op == Alteration.MOSS || op == Alteration.SOIL || op == Alteration.HERB || op == Alteration.SHRUB || op == Alteration.TREE) {
                    // plants growing back on killed ground (products P25d)
                    if (TyphonPlants.grow(world, block, op)) {
                        TyphonWorlds.changed(block);
                        TyphonWorlds.changed(block.getRelative(0, 1, 0));
                    }
                    continue;
                }
                if (there.isAir() || block.isLiquid()) continue;
                if (TyphonHost.kind(there) == BlockKind.VEGETATION) {
                    if (!TyphonBlocks.canModifyBlock(block.getLocation())) continue;
                    if (Tag.LOGS.isTagged(there) || Tag.LEAVES.isTagged(there)) {
                        AlterationTable.Plants plants = AlterationTable.plants(op);
                        if (plants == AlterationTable.Plants.KEEP) continue;
                        // a trunk lying on the ground was felled (products P13b): no tree to kill or burn as a whole (flag)
                        if (Tag.LOGS.isTagged(there) && block.getBlockData() instanceof org.bukkit.block.data.Orientable o
                                && o.getAxis() != org.bukkit.Axis.Y) continue;
                        Volcano near = TyphonWorlds.nearestVolcano(block);
                        if (near == null) continue;
                        if (plants == AlterationTable.Plants.KILL) near.metamorphism.killTree(block);
                        else near.metamorphism.removeTree(block);
                        continue;
                    }
                    // small plants go with heat or acid; what else burns (planks, wool) only where wood lights
                    boolean herb = TyphonUtils.isMaterialPlant(there) || Tag.FLOWERS.isTagged(there) || Tag.SAPLINGS.isTagged(there)
                            || Tag.CROPS.isTagged(there);
                    if ((herb ? AlterationTable.herbs(op) : AlterationTable.burnables(op))
                            && TyphonBlocks.setBlockTypeFromCore(block, Material.AIR, false)) {
                        TyphonWorlds.changed(block);
                    }
                    continue;
                }
                String to = AlterationTable.target(op, there.getKey().toString());
                Material target = to == null ? null : Material.matchMaterial(to);
                if (target == null || target == there || block.getState(false) instanceof TileState) continue;
                if (!TyphonBlocks.canModifyBlock(block.getLocation())) continue;
                if (TyphonBlocks.setBlockTypeFromCore(block, target, false)) TyphonWorlds.changed(block);
            }
        }

        /** Optional host method: the biome of the 4 x 4 x 4 cell around a block. */
        @Override
        public void setBiome(int x, int y, int z, String biomeId) {
            org.bukkit.NamespacedKey key = org.bukkit.NamespacedKey.fromString(biomeId);
            org.bukkit.block.Biome biome = key == null ? null : org.bukkit.Registry.BIOME.get(key);
            if (biome == null || !chunkOpen(x >> 4, z >> 4)) return;
            world.setBiome(x, y, z, biome);
            resendBiomes(world, x >> 4, z >> 4);
        }

        @Override
        public void place(int n, int[] xs, int[] ys, int[] zs, BlockKind[] kinds, byte[] modes, byte[] axes, byte[] silica) {
            place(n, xs, ys, zs, kinds, modes, axes, silica, null);
        }

        @Override
        public void place(int n, int[] xs, int[] ys, int[] zs, BlockKind[] kinds, byte[] modes, byte[] axes, byte[] silica, boolean[] refused) {
            for (int i = 0; i < n; i++) {
                BlockKind kind = kinds[i];
                Material material = PLACED[kind.ordinal()][silica == null ? 0 : silica[i]];
                if (material == null) throw new IllegalArgumentException(kind + " is not placed without its silica class");
                Block block = world.getBlockAt(xs[i], ys[i], zs[i]);
                Material chosen = material;
                if (modes[i] == MODE_CONVERT) {
                    // natural ground only: nothing a player would miss (containers, signs), nothing unbreakable
                    Material there = block.getType();
                    if (!HostWorld.ground(TyphonHost.kind(there)) || there.getHardness() < 0 || block.getState(false) instanceof TileState) {
                        if (refused != null) refused[i] = true;
                        continue;
                    }
                    // already the block: nothing to set, but it is what core placed where it may place
                    if (there == chosen) {
                        if (refused != null && !TyphonBlocks.canModifyBlock(block.getLocation())) refused[i] = true;
                        continue;
                    }
                }
                // Set on the calling thread, which open() has made sure owns the chunk, and not through the block
                // queue: the engines read the world back and must find what they wrote. Without block physics, so
                // a lava block placed here is not picked up by the vanilla fluid tick. WorldGuard is checked and
                // CoreProtect told inside setBlockType.
                // a feature's block is placed as a player's would be: its neighbours are told
                boolean update = modes[i] == MODE_UPDATE;
                org.bukkit.block.data.BlockData data = oriented(chosen, axes == null ? AXIS_Y : axes[i]);
                if (!(data == null ? TyphonBlocks.setBlockTypeFromCore(block, chosen, update)
                        : TyphonBlocks.setBlockDataFromCore(block, chosen, data, update))) {
                    if (refused != null) refused[i] = true;
                    continue;
                }
                if (update && chosen == Material.POTENT_SULFUR) settlePotentSulfur(block);
                TyphonPlacedBlocks.set(block, false); // what core wrote is no player's block
                if (writes != null) writes.written(block, kind);
            }
        }

        /** Block data of each material with an axis, by X and Z; Y is the material's default. */
        private static final Map<Material, org.bukkit.block.data.BlockData[]> ORIENTED = new java.util.concurrent.ConcurrentHashMap<>();

        /** The material's block data pointing along {@code axis}, or null where that is its default or it has no axis. */
        static org.bukkit.block.data.BlockData oriented(Material material, byte axis) {
            if (axis == AXIS_Y) return null;
            org.bukkit.block.data.BlockData[] both = ORIENTED.computeIfAbsent(material, m -> {
                if (!(m.createBlockData() instanceof org.bukkit.block.data.Orientable probe)) return new org.bukkit.block.data.BlockData[2];
                org.bukkit.block.data.BlockData[] out = new org.bukkit.block.data.BlockData[2];
                org.bukkit.Axis[] axes = {org.bukkit.Axis.X, org.bukkit.Axis.Z};
                for (int i = 0; i < 2; i++) {
                    if (!probe.getAxes().contains(axes[i])) continue;
                    org.bukkit.block.data.Orientable data = (org.bukkit.block.data.Orientable) m.createBlockData();
                    data.setAxis(axes[i]);
                    out[i] = data;
                }
                return out;
            });
            return both[axis == AXIS_X ? 0 : 1];
        }

        /**
         * The state the game gives a potent sulfur block that is placed by hand (PotentSulfurBlock's
         * placement rule): dry without a water source above; with one, a periodic geyser over magma
         * blocks, a continuous one over a lava source, wet otherwise. Bukkit places the default state;
         * afterwards the game keeps the state up to date itself as the neighbours change.
         */
        private static void settlePotentSulfur(Block block) {
            if (!(block.getBlockData() instanceof org.bukkit.block.data.type.PotentSulfur data)) return;
            Block above = block.getRelative(0, 1, 0), below = block.getRelative(0, -1, 0);
            org.bukkit.block.data.type.PotentSulfur.State state;
            if (!waterSource(above)) state = org.bukkit.block.data.type.PotentSulfur.State.DRY;
            else if (below.getType() == Material.LAVA && source(below)) state = org.bukkit.block.data.type.PotentSulfur.State.CONTINUOUS;
            else if (below.getType() == Material.MAGMA_BLOCK) state = org.bukkit.block.data.type.PotentSulfur.State.DORMANT;
            else state = org.bukkit.block.data.type.PotentSulfur.State.WET;
            if (data.getPotentSulfurState() == state) return;
            data.setPotentSulfurState(state);
            block.setBlockData(data, true);
        }

        private static boolean waterSource(Block block) {
            if (block.getType() == Material.WATER) return source(block);
            return block.getBlockData() instanceof org.bukkit.block.data.Waterlogged w && w.isWaterlogged();
        }

        private static boolean source(Block block) {
            return !(block.getBlockData() instanceof org.bukkit.block.data.Levelled levelled) || levelled.getLevel() == 0;
        }
    }
}
