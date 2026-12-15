package me.alex4386.plugin.typhon.volcano.intrusions;

import io.papermc.paper.world.WeatheringCopperState;
import me.alex4386.plugin.typhon.TyphonBlocks;
import me.alex4386.plugin.typhon.TyphonPlugin;
import me.alex4386.plugin.typhon.TyphonUtils;
import me.alex4386.plugin.typhon.volcano.Volcano;
import me.alex4386.plugin.typhon.volcano.utils.VolcanoMath;
import me.alex4386.plugin.typhon.volcano.vent.VolcanoVent;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.block.data.Orientable;
import org.bukkit.util.Vector;

import java.util.HashSet;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

public class VolcanoMetamorphism {
    /** The block a burnt trunk becomes: the palette's charred wood. */
    private static final Material CHARRED_WOOD = Material.matchMaterial(
            me.alex4386.typhon.core.platform.Palette.placed(me.alex4386.typhon.core.platform.BlockKind.CHARRED_WOOD));

    Volcano volcano;
    Random random = new Random();

    public VolcanoMetamorphism(Volcano volcano) {
        this.volcano = volcano;
    }

    public void metamorphoseBlock(Block block, boolean isLavaContact) {
        VolcanoVent vent = volcano.manager.getNearestVent(block);
        if (vent == null) return;

        this.metamorphoseBlock(vent, block, isLavaContact);
    }

    public Material oxidizeCopperBlock(Block block) {
        Material material = block.getType();
        String blockTypeName = TyphonUtils.toLowerCaseDumbEdition(material.name());
        Material target = null;

        if (blockTypeName.contains("copper")) {
            String rawName = material.name();

            // this is copper
            WeatheringCopperState next = WeatheringCopperState.EXPOSED;
            if (blockTypeName.startsWith("exposed_")) {
                next = WeatheringCopperState.WEATHERED;
                rawName = rawName.replace("EXPOSED_", "");
            } else if (blockTypeName.startsWith("weathered_")) {
                next = WeatheringCopperState.OXIDIZED;
                rawName = rawName.replace("WEATHERED_", "");
            } else if (blockTypeName.startsWith("oxidized_")) {
                next = null;
                rawName = rawName.replace("OXIDIZED_", "");
            }

            if (next != null) {
                String targetName = next.name()+"_"+rawName;
                Material targetMaterial = Material.getMaterial(targetName);
                if (targetMaterial != null) {
                    target = targetMaterial;
                }
            }
        }

        if (target != null) {
            return target;
        }

        return null;
    }

    public static boolean isDirt(Material material) {
        String blockTypeName = TyphonUtils.toLowerCaseDumbEdition(material.name());

        boolean typeOfDirt = (blockTypeName.contains("dirt")
                || blockTypeName.contains("podzol")
                || blockTypeName.contains("grass_block"))
                || blockTypeName.contains("farmland");

        return typeOfDirt;
    }

    public static boolean isNaturalSoil(Material material) {
        return VolcanoMetamorphism.isDirt(material);
    }

    public void metamorphoseBlock(VolcanoVent vent, Block block, boolean isLavaContact) {
        Material material = block.getType();
        if (material.isAir()) return;

        String blockTypeName = TyphonUtils.toLowerCaseDumbEdition(material.name());
        Material target = null;

        if (blockTypeName.contains("log") || blockTypeName.contains("leaves")) {
            if (!isLavaContact) {
                this.killTree(block);
            } else {
                this.removeTree(block);
            }
            return;
        } else if (block.getType().isBurnable()) {
            this.setBlock(block, Material.AIR);
            return;
        }

        if (block.isLiquid()) return;
        if (blockTypeName.contains("infested")) {
            block.getWorld().playSound(block.getLocation(), Sound.ENTITY_SILVERFISH_DEATH, 1f, 0f);
        }

        // the rules are the core's table, shared with the Fabric mod and with block expression
        String to = me.alex4386.typhon.core.express.AlterationTable.target(
                isLavaContact ? me.alex4386.typhon.core.express.Alteration.CONTACT : me.alex4386.typhon.core.express.Alteration.BAKE,
                material.getKey().toString());
        target = to == null ? null : Material.matchMaterial(to);

        if (target != null) {
            vent.lavaFlow.queueBlockUpdate(block, target);
        }
    }

    public void setBlock(Block block, Material material) {
        this.setBlock(block, material, null);
    }

    public void setBlock(Block block, Material material, Consumer<Block> e) {
        if (this.volcano != null && this.volcano.mainVent != null && this.volcano.mainVent.lavaFlow != null && !TyphonPlugin.isShuttingdown) {
            this.volcano.mainVent.lavaFlow.queueBlockUpdate(block, material, e);
        } else {
            TyphonBlocks.setBlockType(block, material);
            e.accept(block);
        }
    }

    public void evaporateWater(Block block) {
        this.evaporateWater(block, 1);
    }

    public void evaporateWater(Block block, int radius) {
        if (block.getType() == Material.WATER) {
            if (!this.volcano.manager.isInAnyVent(block)) {
                if (block.getY() < block.getWorld().getSeaLevel()) {
                    this.setBlock(block, Material.AIR);
                    return;
                }
            } else {
                // this is inside the vent. but we need to check some.
                // unless the submerged lava constantly changes into normal lava
                // and breaks the pillow lava formation

                if (block.getY() < block.getWorld().getSeaLevel() - 5) {
                    this.setBlock(block, Material.AIR);
                    return;
                }
            }

            for (int x = -radius; x <= radius; x++) {
                for (int y = -radius; y <= radius; y++) {
                    for (int z = -radius; z <= radius; z++) {
                        // why the heck did you put it in here? v
                        // if (x == 0 && y == 0 && z == 0) continue;
                        Block nearby = block.getRelative(x, y, z);
                        if (nearby.getType() == Material.WATER) this.setBlock(nearby, Material.AIR);
                    }
                }
            }
        }
    }

    private int getRecursionAmount(Block baseBlock) {
        String name = TyphonUtils.toLowerCaseDumbEdition(baseBlock.getType().name());
        if (name.contains("cherry")) {
            return 45;
        } else {
            return 30;
        }
    }

    public void killTree(Block baseBlock) {
        removeTree(baseBlock, this.getRecursionAmount(baseBlock), true);
    }

    public void removeTree(Block baseBlock) {
        removeTree(baseBlock, this.getRecursionAmount(baseBlock), false);
    }

    /** Most blocks of one tree a felling looks at, and the tallest trunk it measures: a forest is not one tree. */
    private static final int FELL_TREE_BLOCKS = 256, FELL_TRUNK_MAX = 64;
    /** How far above and below the foot a laid log looks for the ground it lies on (blocks). */
    private static final int FELL_GROUND_UP = 2, FELL_GROUND_DOWN = 6;

    /**
     * A log standing upright that no player placed: part of a trunk. Read only where this thread may ({@code owned}): a block
     * of an unloaded chunk or, on Folia, of another region is no log here.
     */
    private static boolean uprightLog(Block block, java.util.function.Predicate<Block> owned, java.util.function.Predicate<Block> built) {
        if (!owned.test(block) || !Tag.LOGS.isTagged(block.getType())) return false;
        if (block.getBlockData() instanceof Orientable o && o.getAxis() != org.bukkit.Axis.Y) return false;
        return !built.test(block);
    }

    /** Air, leaves or a thin plant: what a laid log may take the place of and the ground search passes. */
    private static boolean passable(Block block) {
        Material m = block.getType();
        return m.isAir() || Tag.LEAVES.isTagged(m) || !m.isSolid() && !block.isLiquid();
    }

    /**
     * A density current passed a tree (products plan P13b, {@code Alteration.TOPPLE}): the tree whose trunk the block is of
     * is measured (species by its wood, trunk height and width in blocks) and the core's {@code TreeFall} asked with the
     * passage published there. A felled tree's leaves go and its trunk lies along the flow on its downstream side, each log
     * on the ground of its column; branches break up (flag: their wood is not kept). A log that would run into something
     * solid, or out of the chunks this thread may change, is not laid. Whole-tree work, as {@link #killTree}: bounded by
     * {@link #FELL_TREE_BLOCKS}.
     *
     * @param owned whether this thread may change a block (its chunk loaded and, on Folia, owned)
     * @param built whether a player placed a block: a log of a building is no tree
     * @return whether the tree fell
     */
    public static boolean fellTree(Block block, me.alex4386.typhon.core.world.WorldRuntime runtime, java.util.function.Predicate<Block> owned,
                                   java.util.function.Predicate<Block> built) {
        if (runtime == null || !uprightLog(block, owned, built)) return false;
        Material wood = block.getType();
        Block foot = block;
        for (int i = 0; i < FELL_TRUNK_MAX && uprightLog(foot.getRelative(BlockFace.DOWN), owned, built); i++) foot = foot.getRelative(BlockFace.DOWN);
        int trunk = 0;
        for (Block b = foot; trunk < FELL_TRUNK_MAX && uprightLog(b, owned, built); b = b.getRelative(BlockFace.UP)) trunk++;
        // a 2x2 trunk: the square of upright logs at the foot that holds it
        int width = 1, cx = foot.getX(), cz = foot.getZ();
        for (int dx = -1; dx <= 0 && width == 1; dx++) {
            for (int dz = -1; dz <= 0 && width == 1; dz++) {
                boolean all = true;
                for (int i = 0; i < 2 && all; i++)
                    for (int j = 0; j < 2 && all; j++) all = uprightLog(foot.getWorld().getBlockAt(foot.getX() + dx + i, foot.getY(), foot.getZ() + dz + j), owned, built);
                if (all) {
                    width = 2;
                    cx = foot.getX() + dx;
                    cz = foot.getZ() + dz;
                }
            }
        }
        me.alex4386.typhon.core.field.FieldView.Current passage = runtime.view().passage(foot.getX(), foot.getZ());
        if (passage == null) return false;
        me.alex4386.typhon.core.field.ScaleDomain domain = runtime.domainAt(foot.getX(), foot.getZ());
        double mpb = domain != null ? domain.scale.metresPerBlock() : runtime.settings.get(me.alex4386.typhon.core.settings.Settings.SCALE_HORIZONTAL);
        me.alex4386.typhon.core.products.pdc.TreeFall.Mode mode = me.alex4386.typhon.core.products.pdc.TreeFall.Mode.of(
                runtime.settings.get(me.alex4386.typhon.core.settings.Settings.EFFECTS_TREE_SIZE));
        me.alex4386.typhon.core.products.pdc.TreeFall.Fall fall = me.alex4386.typhon.core.products.pdc.TreeFall.fall(passage,
                me.alex4386.typhon.core.products.pdc.TreeFall.size(mode, wood.getKey().toString(), trunk, width, mpb));
        if (fall == null) return false;

        // the tree: its logs and leaves joined to the trunk
        java.util.ArrayDeque<Block> open = new java.util.ArrayDeque<>();
        Set<Block> seen = new HashSet<>();
        java.util.List<Block> parts = new java.util.ArrayList<>();
        for (int i = 0; i < width; i++) for (int j = 0; j < width; j++) {
            Block b = foot.getWorld().getBlockAt(cx + i, foot.getY(), cz + j);
            if (seen.add(b)) open.add(b);
        }
        while (!open.isEmpty() && seen.size() <= FELL_TREE_BLOCKS) {
            Block at = open.poll();
            Material m = at.getType();
            boolean log = Tag.LOGS.isTagged(m), leaves = Tag.LEAVES.isTagged(m);
            if (!log && !leaves || !owned.test(at) || built.test(at) || at.getY() < foot.getY()) continue;
            parts.add(at);
            for (int dy = -1; dy <= 1; dy++)
                for (int dz = -1; dz <= 1; dz++)
                    for (int dx = -1; dx <= 1; dx++) {
                        Block next = at.getRelative(dx, dy, dz);
                        if (owned.test(next) && seen.add(next)) open.add(next);
                    }
        }
        for (Block b : parts) TyphonBlocks.setBlockType(b, Material.AIR, false);

        // the trunk lies along the flow from its own columns, as wide and as thick as it stood
        org.bukkit.block.data.BlockData laid = org.bukkit.Bukkit.createBlockData(wood);
        if (laid instanceof Orientable o) o.setAxis(fall.axis() == me.alex4386.typhon.core.platform.HostWorld.AXIS_X ? org.bukkit.Axis.X : org.bukkit.Axis.Z);
        int sx = fall.stepX(), sz = fall.stepZ();
        for (int j = 0; j < width; j++) {
            int x0 = sx != 0 ? (sx > 0 ? cx : cx + width - 1) : cx + j, z0 = sz != 0 ? (sz > 0 ? cz : cz + width - 1) : cz + j;
            for (int i = 0; i < trunk; i++) {
                Block top = foot.getWorld().getBlockAt(x0 + i * sx, foot.getY() + FELL_GROUND_UP, z0 + i * sz);
                if (!owned.test(top) || !passable(top)) break; // something stands in the way
                Block ground = null;
                for (Block b = top.getRelative(BlockFace.DOWN); b.getY() >= foot.getY() - FELL_GROUND_DOWN; b = b.getRelative(BlockFace.DOWN)) {
                    if (!passable(b)) {
                        ground = b;
                        break;
                    }
                }
                if (ground == null) continue; // a drop: the log is lost down it (flag)
                for (int k = 0; k < width; k++) {
                    Block at = ground.getRelative(0, 1 + k, 0);
                    if (passable(at) && !built.test(at)) TyphonBlocks.setBlockData(at, laid.clone(), false);
                }
            }
        }
        return true;
    }

    public void removeTree(Block baseBlock, int maxRecursion, boolean leavesOnly) {
        HashSet<Block> visitedBlocks = new HashSet<>();
        HashSet<Block> treeBlocks = new HashSet<>();
        HashSet<Block> logBlocks = new HashSet<>();
        removeTree(baseBlock, maxRecursion, leavesOnly, visitedBlocks, treeBlocks, logBlocks);

        double percentage = leavesOnly ? 0.5 : 1;
        if (Math.random() < percentage) {
            timberTree(logBlocks);
        }
    }

    public void timberTree(Set<Block> logBlocks) {
        if (logBlocks.isEmpty()) return;

        Block rootBlock = logBlocks.iterator().next();
        for (Block block : logBlocks) {
            if (block.getY() < rootBlock.getY()) {
                rootBlock = block;
            }
        }

        VolcanoVent vent = volcano.manager.getNearestVent(rootBlock);

        Block ventBlock = vent.location.getBlock();
        Location ventLocation = ventBlock.getRelative(0, -ventBlock.getY(), 0).getLocation();
        Location rootBlockLoc = rootBlock.getRelative(0, -rootBlock.getY(), 0).getLocation();

        Vector newY = rootBlockLoc.subtract(ventLocation).toVector().setY(0).normalize();

        // For each block in the set, calculate its new location in the transposed coordinate system
        for (Block block : logBlocks) {
            if (block.isEmpty()) continue;

            // Get the relative position of the block to the rootBlock
            Vector relativePosition = block.getLocation().toVector().subtract(rootBlock.getLocation().toVector());
            Vector rotatedVector = VolcanoMath.rotateVectorToYAxis(newY, relativePosition);

            // Create the new location based on the transformed coordinates
            Location newLocation = rootBlock.getLocation().clone().add(rotatedVector.getX(), rotatedVector.getY(), rotatedVector.getZ());

            Block targetBlock = TyphonUtils.getHighestRocklikes(newLocation.getBlock());
            targetBlock = targetBlock.getRelative(BlockFace.UP);

            // rotate the blockface to the new direction
            BlockFace newFace = TyphonUtils.getAdequateBlockFace(newY);
            Consumer<Block> callback = TyphonUtils.getBlockFaceUpdater(newFace);

            this.setBlock(targetBlock, block.getType(), callback);
            this.setBlock(block, Material.AIR);
        }
    }

    private void removeTree(Block baseBlock, int maxRecursion, boolean leavesOnly, Set<Block> visitedBlocks, Set<Block> treeBlocks, Set<Block> logBlocks) {
        if (visitedBlocks.contains(baseBlock)) return;
        visitedBlocks.add(baseBlock);

        if (maxRecursion < 0 || !TyphonUtils.isMaterialTree(baseBlock.getType())) return;
        treeBlocks.add(baseBlock);

        BlockFace[] facesToSearch = {BlockFace.UP, BlockFace.DOWN, BlockFace.WEST, BlockFace.DOWN, BlockFace.EAST, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.DOWN};

        for (BlockFace face : facesToSearch) {
            Block block = baseBlock.getRelative(face);
            if (TyphonUtils.isMaterialTree(block.getType())) {
                removeTree(block, maxRecursion - 1, leavesOnly, visitedBlocks, treeBlocks, logBlocks);
            }
        }

        // improvise cherry log detection algorithm
        if (baseBlock.getType() == Material.CHERRY_LOG || baseBlock.getType() == Material.ACACIA_LOG) {
            // extra search
            Block upBlock = baseBlock.getRelative(BlockFace.UP);
            for (BlockFace face : facesToSearch) {
                Block block = upBlock.getRelative(face);
                if (TyphonUtils.isMaterialTree(block.getType())) {
                    removeTree(block, maxRecursion - 1, leavesOnly, visitedBlocks, treeBlocks, logBlocks);
                }
            }
        }

        String name = TyphonUtils.toLowerCaseDumbEdition(baseBlock.getType().name());

        if (name.contains("log")) {
            if (!leavesOnly) {
                // if it is a log, turn it into a dead log, and timber it on the ground
                // set facing direction to facing outward of the vent

                Location loc = baseBlock.getLocation();
                // charcoal: the palette's charred wood, coal on a vanilla world (owner decision 10)
                this.setBlock(baseBlock, CHARRED_WOOD);
            }

            logBlocks.add(baseBlock);
        } else {
            this.setBlock(baseBlock, Material.AIR);
        }

        treeBlocks.add(baseBlock);
    }

    public void removePlant(Block baseBlock) {
        removePlant(baseBlock, 25);
    }

    public void removePlant(Block baseBlock, int maxRecursion) {
        removePlant(baseBlock, maxRecursion, new HashSet<>());
    }

    private void removePlant(Block baseBlock, int maxRecursion, Set<Block> visitedBlocks) {
        if (maxRecursion < 0 || !TyphonUtils.isMaterialPlant(baseBlock.getType())) return;
        if (visitedBlocks.contains(baseBlock)) return;

        visitedBlocks.add(baseBlock);
        BlockFace[] facesToSearch = {BlockFace.UP};

        for (BlockFace face : facesToSearch) {
            Block block = baseBlock.getRelative(face);
            if (TyphonUtils.isMaterialPlant(block.getType())) {
                removePlant(block, maxRecursion - 1, visitedBlocks);
            }
        }

        this.setBlock(baseBlock, Material.AIR);
    }

    public boolean isFlower(Material material) {
        return material == Material.DANDELION ||
                material == Material.GOLDEN_DANDELION ||
                material == Material.POPPY ||
                material == Material.BLUE_ORCHID ||
                material == Material.ALLIUM ||
                material == Material.AZURE_BLUET ||
                material == Material.RED_TULIP ||
                material == Material.ORANGE_TULIP ||
                material == Material.WHITE_TULIP ||
                material == Material.PINK_TULIP ||
                material == Material.OXEYE_DAISY ||
                material == Material.CORNFLOWER ||
                material == Material.LILY_OF_THE_VALLEY ||
                material == Material.TORCHFLOWER ||
                material == Material.WITHER_ROSE ||
                material == Material.SUNFLOWER ||
                material == Material.LILAC ||
                material == Material.ROSE_BUSH ||
                material == Material.PEONY ||
                material == Material.PITCHER_PLANT ||
                material == Material.PITCHER_POD;
    }

    public boolean isPlantlike(Material material) {
        return isFlower(material) ||
                material == Material.SMALL_DRIPLEAF ||
                material == Material.BIG_DRIPLEAF ||
                material == Material.BIG_DRIPLEAF_STEM ||
                material == Material.GLOW_LICHEN ||
                material == Material.HANGING_ROOTS ||
                material == Material.ROOTED_DIRT ||
                material == Material.MANGROVE_ROOTS ||
                material == Material.MUDDY_MANGROVE_ROOTS ||
                material == Material.SPORE_BLOSSOM;
    }

    public boolean isPlaceableAnimalEgg(Material material) {
        return material == Material.DRAGON_EGG ||
                material == Material.TURTLE_EGG ||
                material == Material.SNIFFER_EGG ||
                material == Material.DRIED_GHAST ||
                material == Material.BLUE_EGG ||
                material == Material.BROWN_EGG ||
                material == Material.FROGSPAWN;
    }

    public void evaporateBlock(Block block) {
        Material material = block.getType();
        String blockTypeName = TyphonUtils.toLowerCaseDumbEdition(material.name());

        Material target = null;

        if (material.isBurnable()) {
            for (BlockFace face : BlockFace.values()) {
                Block relativeBlock = block.getRelative(face);
                if (relativeBlock.getType().isAir()) {
                    target = Material.FIRE;
                }
            }
        }

        if (material == Material.WATER) {
            evaporateWater(block);
        } else if ((blockTypeName.contains("snow"))) {
            target = Material.AIR;
        } else if (blockTypeName.contains("coral")) {
            target = Material.SAND;
        } else if (material == Material.SHORT_GRASS) {
            target = Material.SHORT_DRY_GRASS;
        } else if (material == Material.TALL_GRASS) {
            target = Material.TALL_DRY_GRASS;
        } else if (material == Material.SHORT_DRY_GRASS || material == Material.TALL_DRY_GRASS) {
            if (Math.random() < 0.2) {
                target = Material.AIR;
            }
        } else if (material == Material.PINK_PETALS || material == Material.BUSH || blockTypeName.endsWith("_bush") || blockTypeName.endsWith("_shrub") || material == Material.LEAF_LITTER) {
            target = Material.AIR;
        } else if (material == Material.GRASS_BLOCK || material == Material.ROOTED_DIRT || material == Material.MUDDY_MANGROVE_ROOTS) {
            target = Material.DIRT;
        } else if (material == Material.CACTUS_FLOWER) {
            target = Material.AIR;
            Block underBlock = block.getRelative(BlockFace.DOWN);
            if (underBlock.getType() == Material.CACTUS) {
                evaporateBlock(underBlock);
            }
        } else if (material == Material.CACTUS) {
            target = Material.AIR;
            Block underBlock = block.getRelative(BlockFace.DOWN);
            if (underBlock.getType() == Material.CACTUS) {
                evaporateBlock(underBlock);
            }
        } else if (material == Material.LARGE_FERN || material == Material.BAMBOO) {
            // check under block is not the same type
            Block underBlock = block.getRelative(BlockFace.DOWN);
            if (underBlock.getType() == material) {
                target = Material.AIR;
            } else {
                target = Material.DEAD_BUSH;
            }
        } else if (blockTypeName.contains("sapling") || material == Material.MANGROVE_PROPAGULE) {
            target = Material.DEAD_BUSH;
        } else if (isFlower(material)) {
            target = Material.DEAD_BUSH;
        } else if (isPlantlike(material)) {
            target = Material.AIR;
        } else if (isPlaceableAnimalEgg(material)) {
            target = Material.AIR;
        } else if (material == Material.SEAGRASS || material == Material.TALL_SEAGRASS) {
            target = Material.AIR;
        } else if (material == Material.WATER_CAULDRON) {
            target = Material.CAULDRON;
        } else if (material == Material.MOSS_BLOCK) {
            target = Material.DIRT;
        } else if (blockTypeName.contains("infested")) {
            // the silverfish dies; the stone it hid in stays (the core's table)
            String to = me.alex4386.typhon.core.express.AlterationTable.target(me.alex4386.typhon.core.express.Alteration.BAKE, material.getKey().toString());
            target = to == null ? null : Material.matchMaterial(to);
        } else if (material == Material.SEA_PICKLE) {
            target = Material.AIR;
        }

        if (target != null) {
            this.setBlock(block, target);
        }
    }
}
