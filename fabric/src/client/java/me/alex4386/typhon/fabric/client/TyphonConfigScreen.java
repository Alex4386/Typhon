package me.alex4386.typhon.fabric.client;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/** Edits {@link TyphonConfig}; opened from ModMenu. Changes apply at once and are saved when the screen closes. */
public final class TyphonConfigScreen extends Screen {
    private final Screen parent;

    public TyphonConfigScreen(Screen parent) {
        super(Component.literal("Typhon"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        TyphonConfig config = TyphonClient.config;
        int x = width / 2 - 100, y = height / 4;
        addRenderableWidget(CycleButton.onOffBuilder(config.render).create(x, y, 200, 20,
                Component.literal("Draw eruptions from simulation data"), (button, value) -> config.render = value));
        addRenderableWidget(CycleButton.<Integer>builder(value -> Component.literal(value + " per tick"),
                        config.plumeParticlesPerTick).withValues(TyphonConfig.PARTICLE_BUDGETS)
                .create(x, y + 24, 200, 20, Component.literal("Plume particles"),
                        (button, value) -> config.plumeParticlesPerTick = value));
        addRenderableWidget(CycleButton.onOffBuilder(config.columnRaymarch).create(x, y + 48, 200, 20,
                Component.literal("Volumetric columns"), (button, value) -> config.columnRaymarch = value));
        addRenderableWidget(CycleButton.onOffBuilder(config.columnHalfResolution).create(x, y + 72, 200, 20,
                Component.literal("Columns at half resolution"), (button, value) -> config.columnHalfResolution = value));
        addRenderableWidget(CycleButton.<Integer>builder(value -> Component.literal(value + " steps"), config.columnSteps)
                .withValues(ColumnRenderer.STEP_CHOICES)
                .create(x, y + 96, 200, 20, Component.literal("Column ray"), (button, value) -> config.columnSteps = value));
        addRenderableWidget(CycleButton.onOffBuilder(config.debugOverlay).create(x, y + 120, 200, 20,
                Component.literal("Debug overlay"), (button, value) -> config.debugOverlay = value));
        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, button -> onClose()).bounds(x, y + 156, 200, 20).build());
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
        graphics.centeredText(font, title, width / 2, 20, 0xFFFFFFFF);
    }

    @Override
    public void onClose() {
        TyphonClient.config.save();
        minecraft.setScreenAndShow(parent);
    }
}
