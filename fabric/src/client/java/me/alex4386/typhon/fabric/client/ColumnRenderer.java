package me.alex4386.typhon.fabric.client;

import me.alex4386.typhon.core.visual.VentVisual;
import me.alex4386.typhon.fabric.TyphonMod;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;

import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.MappableRingBuffer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.dimension.DimensionType;

import org.joml.Matrix4f;
import org.joml.Vector4f;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Draws the eruption columns the server solved as a raymarched volume (products P1, mod display;
 * {@code docs/v1/products-post-effects.md}). A screen-filling pass after the main pass
 * ({@link LevelRenderEvents#END_MAIN}) marches each pixel's ray through a column's box, stopping at
 * the scene's depth: terrain in front hides the column, and where there is only sky the column
 * shows at its true size and at any distance, beyond the render distance.
 *
 * Cost is on the GPU: a fixed number of steps per ray inside the box, half resolution as a setting.
 * Nothing here touches the server. Where the pipeline does not compile, or an Iris shader pack is
 * on (its targets are not checked), the particles of {@link TyphonClient} draw the column instead.
 */
public final class ColumnRenderer {
    /**
     * Columns drawn at once, the nearest first; one draw each (presentation limit, flagged). More
     * would only cost frame time for columns behind the nearest ones.
     */
    static final int MAX_COLUMNS = 8;
    /** Ray steps the config screen offers ({@link TyphonConfig#columnSteps}). */
    public static final Integer[] STEP_CHOICES = {24, 48, 96};

    private static final BindGroupLayout COLUMN = BindGroupLayout.builder()
            .withUniform("TyphonColumn", UniformType.UNIFORM_BUFFER)
            .withUniform("DepthSampler", UniformType.COMBINED_IMAGE_SAMPLER)
            .build();
    private static final RenderPipeline.Snippet MARCH = RenderPipeline.builder()
            .withVertexShader(id("core/eruption_column"))
            .withFragmentShader(id("core/eruption_column"))
            .withBindGroupLayout(BindGroupLayouts.PROJECTION)
            .withBindGroupLayout(BindGroupLayouts.FOG)
            .withBindGroupLayout(COLUMN)
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .buildSnippet();
    /** Straight onto the main target's colour (premultiplied alpha over the scene). */
    static final RenderPipeline ON_SCENE = RenderPipeline.builder(MARCH)
            .withLocation(id("pipeline/eruption_column"))
            .withColorTargetState(new ColorTargetState(Optional.of(BlendFunction.TRANSLUCENT_PREMULTIPLIED_ALPHA), GpuFormat.RGBA8_UNORM,
                    ColorTargetState.WRITE_COLOR))
            .build();
    /** Into the half-resolution target, keeping the coverage in alpha for the composite. */
    static final RenderPipeline HALF = RenderPipeline.builder(MARCH)
            .withLocation(id("pipeline/eruption_column_half"))
            .withColorTargetState(new ColorTargetState(Optional.of(BlendFunction.TRANSLUCENT_PREMULTIPLIED_ALPHA), GpuFormat.RGBA8_UNORM,
                    ColorTargetState.WRITE_ALL))
            .build();
    /** The half-resolution columns, filtered up onto the scene. */
    static final RenderPipeline COMPOSITE = RenderPipeline.builder()
            .withLocation(id("pipeline/eruption_column_composite"))
            .withVertexShader("core/screenquad")
            .withFragmentShader("core/blit_screen")
            .withBindGroupLayout(BindGroupLayouts.IN_SAMPLER)
            .withColorTargetState(new ColorTargetState(Optional.of(BlendFunction.TRANSLUCENT_PREMULTIPLIED_ALPHA), GpuFormat.RGBA8_UNORM,
                    ColorTargetState.WRITE_COLOR))
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .build();

    private static final MappableRingBuffer[] rings = new MappableRingBuffer[MAX_COLUMNS];
    private static TextureTarget half;
    /** A pipeline did not compile: the particles draw the columns from then on. */
    private static boolean broken;
    private static Method irisInstance, irisPackInUse;
    private static boolean irisLooked, precompiled;

    private record Column(VentVisual vent, VentVisual.Plume plume, double distanceSq) {}

    private ColumnRenderer() {}

    public static void register() {
        LevelRenderEvents.END_MAIN.register(ColumnRenderer::endMain);
    }

    /** Whether this pass draws the columns (else the particles do). */
    public static boolean drawing() {
        return TyphonClient.config.render && TyphonClient.config.columnRaymarch && !broken && !irisShaderPackInUse();
    }

    private static void endMain(LevelRenderContext context) {
        if (!drawing()) return;
        if (!precompiled) {
            // in the first frame of a world, not the first eruption: a broken shader shows in the log at once
            precompiled = true;
            if (!precompile()) return;
        }
        LevelRenderState state = context.levelState();
        CameraRenderState camera = state.cameraRenderState;
        double cx = camera.pos.x, cy = camera.pos.y, cz = camera.pos.z;
        List<Column> columns = new ArrayList<>();
        for (TyphonClient.Received received : TyphonClient.volcanoes.values()) {
            for (VentVisual vent : received.visual().vents()) {
                VentVisual.Plume plume = vent.plume();
                if (plume == null || plume.centreline().size() < 2) continue;
                double dx = vent.x() - cx, dy = vent.y() - cy, dz = vent.z() - cz;
                columns.add(new Column(vent, plume, dx * dx + dy * dy + dz * dz));
            }
        }
        // the co-PDC plumes rising from density currents: columns like a vent's (products P13d)
        for (VentVisual vent : TyphonClient.coPlumes()) {
            VentVisual.Plume plume = vent.plume();
            if (plume == null || plume.centreline().size() < 2) continue;
            double dx = vent.x() - cx, dy = vent.y() - cy, dz = vent.z() - cz;
            columns.add(new Column(vent, plume, dx * dx + dy * dy + dz * dz));
        }
        if (columns.isEmpty()) return;
        columns.sort(Comparator.comparingDouble(Column::distanceSq));
        if (columns.size() > MAX_COLUMNS) columns = columns.subList(0, MAX_COLUMNS);
        columns = columns.reversed(); // far to near, for the blending

        boolean halfRes = TyphonClient.config.columnHalfResolution;
        CompiledRenderPipeline march = compiled(halfRes ? HALF : ON_SCENE);
        CompiledRenderPipeline composite = halfRes ? compiled(COMPOSITE) : null;
        if (march == null || (halfRes && composite == null)) return;

        float[] viewToWorld = new float[16];
        new Matrix4f(camera.viewRotationMatrix).invert().get(viewToWorld);
        ColumnBlock.Light light = light(state, camera);
        int steps = Math.clamp(TyphonClient.config.columnSteps, 1, STEP_CHOICES[STEP_CHOICES.length - 1]);
        GpuBuffer[] blocks = new GpuBuffer[columns.size()];
        int drawn = 0;
        for (Column column : columns) {
            int slot = drawn;
            if (rings[slot] == null) rings[slot] = new MappableRingBuffer(() -> "Typhon eruption column " + slot,
                    GpuBuffer.USAGE_MAP_WRITE | GpuBuffer.USAGE_UNIFORM, ColumnBlock.SIZE);
            GpuBuffer buffer = rings[slot].currentBuffer();
            boolean packed;
            try (GpuBufferSlice.MappedView view = buffer.map(false, true)) {
                packed = ColumnBlock.pack(column.vent(), column.plume(), cx, cy, cz, viewToWorld, light, steps, view.data());
            }
            if (packed) blocks[drawn++] = buffer;
        }
        if (drawn == 0) return;

        RenderTarget main = context.gameRenderer().mainRenderTarget();
        var encoder = RenderSystem.getDevice().createCommandEncoder();
        var nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
        var target = main.getColorTextureView();
        if (halfRes) {
            int w = Math.max(1, (main.width + 1) / 2), h = Math.max(1, (main.height + 1) / 2);
            if (half == null) half = new TextureTarget("Typhon eruption columns", w, h, GpuFormat.RGBA8_UNORM, null);
            else if (half.width != w || half.height != h) half.resize(w, h);
            target = half.getColorTextureView();
        }
        try (RenderPass pass = encoder.createRenderPass(() -> "Typhon eruption columns", target,
                halfRes ? Optional.of(new Vector4f(0, 0, 0, 0)) : Optional.empty())) {
            RenderSystem.bindDefaultUniforms(pass);
            pass.setPipeline(march);
            pass.setUniform("DepthSampler", main.getDepthTextureView(), nearest);
            for (int i = 0; i < drawn; i++) {
                pass.setUniform("TyphonColumn", blocks[i]);
                pass.draw(3, 1, 0, 0);
            }
        }
        for (int i = 0; i < drawn; i++) rings[i].rotate();
        if (halfRes) {
            try (RenderPass pass = encoder.createRenderPass(() -> "Typhon eruption columns composite", main.getColorTextureView(), Optional.empty())) {
                RenderSystem.bindDefaultUniforms(pass);
                pass.setPipeline(composite);
                pass.setUniform("InSampler", half.getColorTextureView(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
                pass.draw(3, 1, 0, 0);
            }
        }
    }

    /**
     * The sky's light on clouds where the dimension has a sky (vanilla's cloud colour follows the
     * day, night and weather), else its fog colour; the sun as vanilla's sky draws it.
     */
    static ColumnBlock.Light light(LevelRenderState state, CameraRenderState camera) {
        SkyRenderState sky = state.skyRenderState;
        if (sky.skybox == DimensionType.Skybox.NONE || sky.skybox == DimensionType.Skybox.END) {
            Vector4f fog = camera.fogData.color;
            return new ColumnBlock.Light(0, 1, 0, 0, fog.x, fog.y, fog.z);
        }
        int c = state.cloudColor;
        float a = sky.sunAngle;
        // SkyRenderer: the sun sits at +Y, turned −90° about Y and then by the sun angle about X
        float sunX = (float) -Math.sin(a), sunY = (float) Math.cos(a);
        return new ColumnBlock.Light(sunX, sunY, 0, sky.rainBrightness * Math.max(0, sunY),
                ((c >> 16) & 0xFF) / 255f, ((c >> 8) & 0xFF) / 255f, (c & 0xFF) / 255f);
    }

    /** Compiles on first use; a failure is logged once and turns the pass off. */
    static CompiledRenderPipeline compiled(RenderPipeline pipeline) {
        CompiledRenderPipeline compiled = null;
        try {
            compiled = RenderSystem.getCompiledPipelineNullable(pipeline);
        } catch (RuntimeException e) {
            TyphonMod.LOGGER.error("Typhon: the eruption column pipeline {} failed", pipeline.getLocation(), e);
        }
        if (compiled == null) {
            if (!broken) TyphonMod.LOGGER.error("Typhon: {} did not compile; eruption columns fall back to particles", pipeline.getLocation());
            broken = true;
        }
        return compiled;
    }

    /** Compiles the pipelines now (dev client check); true where all three compiled. */
    public static boolean precompile() {
        boolean ok = compiled(ON_SCENE) != null && compiled(HALF) != null && compiled(COMPOSITE) != null;
        if (ok) TyphonMod.LOGGER.info("Typhon: eruption column pipelines compiled");
        return ok;
    }

    /** Iris 26.x API v0 by reflection: the mod does not need Iris. */
    private static boolean irisShaderPackInUse() {
        if (!irisLooked) {
            irisLooked = true;
            try {
                Class<?> api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
                irisInstance = api.getMethod("getInstance");
                irisPackInUse = api.getMethod("isShaderPackInUse");
            } catch (ReflectiveOperationException | LinkageError e) {
                irisInstance = null;
            }
        }
        if (irisInstance == null) return false;
        try {
            return (Boolean) irisPackInUse.invoke(irisInstance.invoke(null));
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    private static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath(TyphonMod.MOD_ID, path);
    }
}
