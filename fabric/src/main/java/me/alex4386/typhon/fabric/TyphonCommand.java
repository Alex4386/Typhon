package me.alex4386.typhon.fabric;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;

import me.alex4386.typhon.core.inspect.InspectLayer;
import me.alex4386.typhon.core.settings.Resolved;
import me.alex4386.typhon.core.settings.SetResult;
import me.alex4386.typhon.core.settings.Setting;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.UnresolvedSettingException;
import me.alex4386.typhon.core.world.WorldRuntime;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

import me.alex4386.typhon.core.lava.LavaField;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * /typhon create|list|status|start|stop|settings|delete. Start and stop run and pause the magma
 * system; when an eruption starts and ends is the physics' decision, not a command. Lava that is
 * already out keeps flowing and cooling while the magma system is paused.
 *
 * <p>{@code /typhon settings (global | world | volcano <name>) [key] [value]} lists the settings of a
 * layer with where each value comes from, shows one, or sets one; -1 follows the layer above again.
 */
public final class TyphonCommand {
    private TyphonCommand() {}

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("typhon")
                .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .then(Commands.literal("create")
                        .then(Commands.argument("name", StringArgumentType.word()).executes(TyphonCommand::create)))
                .then(Commands.literal("list").executes(TyphonCommand::list))
                // the reports of the subsurface engines (core Diagnostics), until the command system binds them
                .then(Commands.literal("debug")
                        .then(Commands.literal("engines").executes(c -> diagnostics(c, null)))
                        .then(Commands.literal("cell")
                                .executes(c -> diagnostics(c, BlockPos.containing(c.getSource().getPosition()).below()))
                                .then(Commands.argument("pos", BlockPosArgument.blockPos())
                                        .executes(c -> diagnostics(c, BlockPosArgument.getBlockPos(c, "pos")))))
                        // the minimal inspect display: one line above the hotbar about the block looked at
                        .then(Commands.literal("inspect")
                                .executes(c -> inspect(c, null))
                                .then(Commands.argument("layer", StringArgumentType.word())
                                        .suggests((c, builder) -> SharedSuggestionProvider.suggest(List.of("heat", "water", "gas", "off"), builder))
                                        .executes(c -> inspect(c, StringArgumentType.getString(c, "layer"))))))
                .then(Commands.literal("status").then(volcano().executes(on((c, v) -> String.join("\n", v.describe())
                        + "\n" + TyphonMod.NOT_SIMULATED))))
                .then(Commands.literal("start").then(volcano().executes(on((c, v) -> {
                    v.enabled(true);
                    if (!v.open()) return "No reservoir under the vent of " + v.name + ": nothing to open a conduit on.";
                    return "A conduit is open at the vent of " + v.name + "; /typhon status shows what it erupts.";
                }))))
                .then(Commands.literal("stop").then(volcano().executes(on((c, v) -> {
                    boolean erupting = v.erupting();
                    v.close();
                    return "The conduit of " + v.name + " is closed" + (erupting ? ": the eruption is over." : ".");
                }))))
                .then(Commands.literal("settings")
                        .then(settings(Commands.literal("global"), c -> new Target(TyphonMod.SETTINGS,
                                (setting, value) -> {
                                    SetResult result = TyphonMod.SETTINGS.set(setting, value);
                                    if (result.applied()) TyphonMod.saveSettings();
                                    return result;
                                })))
                        .then(settings(Commands.literal("world"), c -> {
                            SettingsLayer layer = TyphonMod.dimension(c.getSource().getLevel()).runtime().settings;
                            return new Target(layer, layer::set);
                        }))
                        .then(Commands.literal("volcano").then(settings(volcano(), c -> {
                            FabricVolcano v = TyphonMod.volcanoes.get(StringArgumentType.getString(c, "name"));
                            return v == null ? null : new Target(v.settings, v.core::set);
                        }))))
                .then(Commands.literal("delete").then(volcano().executes(on((c, v) -> {
                    // lava still molten freezes where it stands: left as vanilla lava it would start to run
                    v.lava().freezeAll(v.in.world());
                    // cells() counts the molten lava read from disk that still waits for its chunk, which
                    // freezeAll cannot reach; waitingCells() the frozen lava that is not written yet
                    LavaField.Stats left = v.lava().stats();
                    int waiting = left.cells() + left.waitingCells();
                    if (waiting > 0) {
                        // deleted now, its lava there would be vanilla lava when those chunks load
                        v.enabled(false);
                        return String.format("%s is stopped and its lava frozen, but %d columns of it are in chunks that are"
                                + " not loaded. It is kept until they are written as rock: go there (or wait until"
                                + " they load) and run the command again.", v.name, waiting);
                    }
                    TyphonMod.remove(v);
                    return "Deleted " + v.name + ".";
                })))));
    }

    /** A settings layer and how a value is set on it (a volcano freezes its lava before a re-scale). */
    private record Target(SettingsLayer layer, BiFunction<Setting, Double, SetResult> set) {}

    /** {@code [key] [value]} under {@code node}: list, show one, set one. */
    private static <T extends com.mojang.brigadier.builder.ArgumentBuilder<CommandSourceStack, T>> T settings(T node,
            Function<CommandContext<CommandSourceStack>, Target> target) {
        return node.executes(c -> settings(c, target.apply(c), null, null))
                .then(Commands.argument("key", StringArgumentType.word())
                        .suggests((context, builder) -> {
                            List<String> keys = new ArrayList<>();
                            for (Setting setting : Settings.all()) keys.add(setting.key);
                            return SharedSuggestionProvider.suggest(keys, builder);
                        })
                        .executes(c -> settings(c, target.apply(c), StringArgumentType.getString(c, "key"), null))
                        .then(Commands.argument("value", DoubleArgumentType.doubleArg())
                                .executes(c -> settings(c, target.apply(c), StringArgumentType.getString(c, "key"),
                                        DoubleArgumentType.getDouble(c, "value")))));
    }

    /** The engines' table, or everything the fields hold for one block. */
    /** Turns the inspect display of the player on in a layer, or off; without a layer it toggles (heat). */
    private static int inspect(CommandContext<CommandSourceStack> context, String name) {
        CommandSourceStack source = context.getSource();
        net.minecraft.server.level.ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("Only a player can inspect: the display is about the block you look at."));
            return 0;
        }
        InspectLayer layer;
        if (name == null) {
            layer = TyphonMod.inspecting(player) == null ? InspectLayer.HEAT : null;
        } else if (name.equalsIgnoreCase("off")) {
            layer = null;
        } else if ((layer = InspectLayer.of(name)) == null) {
            source.sendFailure(Component.literal("There is no inspect layer named " + name + ": heat, water, gas or off."));
            return 0;
        }
        TyphonMod.inspect(player, layer);
        String text = layer == null ? "Inspect is off." : "Inspecting " + layer.name().toLowerCase(java.util.Locale.ROOT) + ": look at a block.";
        source.sendSuccess(() -> Component.literal(text), false);
        return 1;
    }

    private static int diagnostics(CommandContext<CommandSourceStack> context, BlockPos at) {
        WorldRuntime runtime = TyphonMod.dimension(context.getSource().getLevel()).runtime();
        List<String> lines = at == null ? runtime.diagnostics.engines() : runtime.diagnostics.cell(at.getX(), at.getY(), at.getZ());
        context.getSource().sendSuccess(() -> Component.literal(String.join("\n", lines)), false);
        return 1;
    }

    private static int settings(CommandContext<CommandSourceStack> context, Target target, String key, Double value) {
        CommandSourceStack source = context.getSource();
        if (target == null) {
            source.sendFailure(Component.literal("There is no volcano named " + StringArgumentType.getString(context, "name") + "."));
            return 0;
        }
        if (key == null) {
            StringBuilder lines = new StringBuilder("Settings of " + target.layer() + ":");
            for (Resolved resolved : target.layer().resolveAll()) lines.append("\n").append(resolved.describe());
            source.sendSuccess(() -> Component.literal(lines.toString()), false);
            return 1;
        }
        Setting setting = Settings.byKey(key);
        if (setting == null) {
            source.sendFailure(Component.literal("There is no setting named " + key + "."));
            return 0;
        }
        if (value == null) {
            source.sendSuccess(() -> Component.literal(target.layer().resolve(setting).describe() + "\n" + setting.description), false);
            return 1;
        }
        SetResult result = target.set().apply(setting, value);
        if (!result.applied()) {
            source.sendFailure(Component.literal(String.join("\n", result.warnings())));
            return 0;
        }
        StringBuilder lines = new StringBuilder(target.layer().resolve(setting).describe());
        for (String warning : result.warnings()) lines.append("\nWarning: ").append(warning);
        source.sendSuccess(() -> Component.literal(lines.toString()), true);
        return 1;
    }

    /** The name of an existing volcano, with suggestions. */
    private static RequiredArgumentBuilder<CommandSourceStack, String> volcano() {
        return Commands.argument("name", StringArgumentType.word())
                .suggests((context, builder) -> SharedSuggestionProvider.suggest(TyphonMod.volcanoes.keySet(), builder));
    }

    /** Runs {@code action} on the named volcano and reports what it returns. */
    private static com.mojang.brigadier.Command<CommandSourceStack> on(
            BiFunction<CommandContext<CommandSourceStack>, FabricVolcano, String> action) {
        return context -> {
            String name = StringArgumentType.getString(context, "name");
            FabricVolcano volcano = TyphonMod.volcanoes.get(name);
            if (volcano == null) {
                context.getSource().sendFailure(Component.literal("There is no volcano named " + name + "."));
                return 0;
            }
            String message = action.apply(context, volcano);
            context.getSource().sendSuccess(() -> Component.literal(message), true);
            return 1;
        };
    }

    private static int create(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        String name = StringArgumentType.getString(context, "name");
        BlockPos at = BlockPos.containing(source.getPosition());
        FabricVolcano volcano;
        try {
            volcano = TyphonMod.create(name, source.getLevel(), at.getX(), at.getZ());
        } catch (IllegalArgumentException | UnresolvedSettingException e) {
            // an unresolved scale: a world without a finite vertical range needs explicit values first
            source.sendFailure(Component.literal("Cannot create " + name + ": " + e.getMessage()
                    + (e instanceof UnresolvedSettingException ? ". Set it with /typhon settings world <key> <value>." : "")));
            return 0;
        }
        source.sendSuccess(() -> Component.literal(String.format(
                "Created volcano %s with its vent at %d %d %d; its magma system is running with the default basaltic"
                        + " magma at %.2f s/tick. %s", name, volcano.x, volcano.y, volcano.z,
                volcano.secondsPerTick(), TyphonMod.NOT_SIMULATED)), true);
        return 1;
    }

    private static int list(CommandContext<CommandSourceStack> context) {
        if (TyphonMod.volcanoes.isEmpty()) {
            context.getSource().sendSuccess(() -> Component.literal("No volcanoes. Stand where the vent should be and"
                    + " run /typhon create <name>."), false);
            return 0;
        }
        StringBuilder lines = new StringBuilder("Volcanoes:");
        for (FabricVolcano v : TyphonMod.volcanoes.values()) lines.append("\n- ").append(v.describe().get(0));
        context.getSource().sendSuccess(() -> Component.literal(lines.toString()), false);
        return TyphonMod.volcanoes.size();
    }
}
