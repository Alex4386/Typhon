package me.alex4386.typhon.fabric.client;

import com.mojang.math.Transformation;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.Palette;
import me.alex4386.typhon.core.products.BombFlight;
import me.alex4386.typhon.core.products.Launcher;
import me.alex4386.typhon.core.visual.BombsState;
import me.alex4386.typhon.fabric.client.mixin.BlockDisplayInvoker;
import me.alex4386.typhon.fabric.client.mixin.DisplayInvoker;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Brightness;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * The bombs the server's launch records ({@link BombsState}) describe, drawn by the mod (products plan
 * P4). Each is flown here with the core's {@link BombFlight#path}, the function the server flew it
 * with, and drawn as a client-only block display moved every tick (the renderer interpolates between
 * ticks): glowing magma while its surface is over the Draper point, then the mod's scoria, with a
 * smoke trail while it is hot.
 *
 * <p>shortcut: a block display stands in for the per-shape Blockbench models of the research
 * (community-frameworks, "Mod side"); the clast shapes are not simulated yet.
 */
final class ClientBombs {
    /** Most bombs drawn at once; past it, new ones wait for old ones to land. */
    static final int MAX = 2048;
    /** Ids of client-only entities: negative, so they never meet the server's. */
    private static int nextId = -1_000_000;

    private static final class Flying {
        final Display.BlockDisplay entity;
        final float[] path;
        final double x, y, z, metresPerBlock;
        final int glowTicks;
        final BlockState cold;
        int age;

        Flying(Display.BlockDisplay entity, float[] path, double x, double y, double z, double metresPerBlock, int glowTicks, BlockState cold,
               int age) {
            this.entity = entity;
            this.path = path;
            this.x = x;
            this.y = y;
            this.z = z;
            this.metresPerBlock = metresPerBlock;
            this.glowTicks = glowTicks;
            this.cold = cold;
            this.age = age;
        }

        int ticks() {
            return BombFlight.ticks(path);
        }

        void place() {
            int k = 3 * Math.min(age, ticks());
            entity.setPos(x + path[k] / metresPerBlock, y + path[k + 1] / metresPerBlock, z + path[k + 2] / metresPerBlock);
        }
    }

    private static final List<Flying> flying = new ArrayList<>();

    private ClientBombs() {}

    /** Launch records arrived: each is flown and put in the level. */
    static void received(ClientLevel level, BombsState state) {
        if (level == null) return;
        List<Launcher.Air> airs = new ArrayList<>(state.airs().size());
        for (BombsState.Air a : state.airs()) airs.add(a.launcher());
        Launcher.Flight f = new Launcher.Flight();
        for (BombsState.Launch l : state.launches()) {
            if (flying.size() >= MAX) return;
            float[] path = BombFlight.path(l.diameterM(), l.densityKgPerM3(), l.drag(), l.speedMPerS(), l.polarRad(), l.azimuthRad(),
                    airs.get(l.air()), l.reducedDragM(), l.ground(), l.secondsPerTick(), f);
            if (path == null || l.ageTicks() >= BombFlight.ticks(path)) continue;
            double glow = l.glowSeconds();
            int glowTicks = glow >= Integer.MAX_VALUE * (double) l.secondsPerTick() ? Integer.MAX_VALUE : (int) Math.ceil(glow / l.secondsPerTick());
            Palette.Entry rock = Palette.entry(BlockKind.SCORIA, Palette.SilicaClass.values()[Math.min(l.silicaClass(), Palette.SilicaClass.values().length - 1)]);
            BlockState cold = block(rock.modId() != null ? rock.modId() : rock.vanillaId(), rock.vanillaId());
            Display.BlockDisplay entity = new Display.BlockDisplay(EntityTypes.BLOCK_DISPLAY, level);
            entity.setId(nextId--);
            float s = l.sizeBlocks();
            ((DisplayInvoker) entity).typhon$setTransformation(new Transformation(new Vector3f(-s / 2, -s / 2, -s / 2), new Quaternionf(),
                    new Vector3f(s, s, s), new Quaternionf()));
            ((DisplayInvoker) entity).typhon$setViewRange(Math.max(1, s / (float) Math.toRadians(70.0 / 1080)) / 64f);
            Flying b = new Flying(entity, path, l.x() + 0.5, l.y(), l.z() + 0.5, state.airs().get(l.air()).metresPerBlock(), glowTicks, cold,
                    l.ageTicks());
            look(b);
            b.place();
            entity.setOldPosAndRot();
            level.addEntity(entity);
            flying.add(b);
        }
    }

    /** One client tick: every bomb a tick on, cooled where it cooled, gone where it landed. */
    static void tick(ClientLevel level) {
        for (Iterator<Flying> it = flying.iterator(); it.hasNext(); ) {
            Flying b = it.next();
            b.age++;
            if (b.age > b.ticks() || b.entity.level() != level) {
                b.entity.discard();
                it.remove();
                continue;
            }
            if (b.age == b.glowTicks) look(b);
            b.place();
            if (b.age < b.glowTicks && (b.age & 1) == 0) {
                // the hot clast trails smoke
                level.addParticle(ParticleTypes.SMOKE, b.entity.getX(), b.entity.getY(), b.entity.getZ(), 0, 0.02, 0);
            }
        }
    }

    private static void look(Flying b) {
        boolean hot = b.age < b.glowTicks;
        ((BlockDisplayInvoker) b.entity).typhon$setBlockState(hot ? Blocks.MAGMA_BLOCK.defaultBlockState() : b.cold);
        ((DisplayInvoker) b.entity).typhon$setBrightnessOverride(hot ? Brightness.FULL_BRIGHT : null);
    }

    private static BlockState block(String id, String fallback) {
        Block block = BuiltInRegistries.BLOCK.getOptional(Identifier.parse(id.contains("[") ? id.substring(0, id.indexOf('[')) : id))
                .orElseGet(() -> BuiltInRegistries.BLOCK.getOptional(Identifier.parse(fallback)).orElse(Blocks.BLACKSTONE));
        return block.defaultBlockState();
    }

    /** Another level or server: what flies here goes. */
    static void clear() {
        for (Flying b : flying) b.entity.discard();
        flying.clear();
    }

    static int count() {
        return flying.size();
    }
}
