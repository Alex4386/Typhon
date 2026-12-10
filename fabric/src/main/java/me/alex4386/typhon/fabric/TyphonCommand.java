package me.alex4386.typhon.fabric;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;

import me.alex4386.typhon.core.settings.SetResult;
import me.alex4386.typhon.core.settings.Settings;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;

import java.util.function.BiFunction;

/**
 * /typhon create|list|status|start|stop|timescale|delete. Start and stop run and pause the magma
 * system; when an eruption starts and ends is the physics' decision, not a command. Lava that is
 * already out keeps flowing and cooling while the magma system is paused.
 */
public final class TyphonCommand {
    private TyphonCommand() {}

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("typhon")
                .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .then(Commands.literal("create")
                        .then(Commands.argument("name", StringArgumentType.word()).executes(TyphonCommand::create)))
                .then(Commands.literal("list").executes(TyphonCommand::list))
                .then(Commands.literal("status").then(volcano().executes(on((c, v) -> String.join("\n", v.describe())
                        + "\n" + TyphonMod.NOT_SIMULATED))))
                .then(Commands.literal("start").then(volcano().executes(on((c, v) -> {
                    v.enabled = true;
                    return "The magma system of " + v.name + " is running. An eruption starts when the chamber wall"
                            + " fails; /typhon status shows how far that is.";
                }))))
                .then(Commands.literal("stop").then(volcano().executes(on((c, v) -> {
                    v.enabled = false;
                    return "The magma system of " + v.name + " is paused" + (v.driver.system.erupting ? " mid-eruption." : ".");
                }))))
                .then(Commands.literal("timescale").then(volcano()
                        .then(Commands.argument("secondsPerTick", DoubleArgumentType.doubleArg(1e-3, 1e9)).executes(on((c, v) -> {
                            SetResult result = v.settings.set(Settings.SCALE_TIME, DoubleArgumentType.getDouble(c, "secondsPerTick"));
                            TyphonMod.save(c.getSource().getServer());
                            return String.format("%s now simulates %.3f physical seconds per tick (0.05 is real time).%s",
                                    v.name, v.secondsPerTick(), result.warnings().isEmpty() ? "" : " " + String.join(" ", result.warnings()));
                        })))))
                .then(Commands.literal("delete").then(volcano().executes(on((c, v) -> {
                    // lava still molten freezes where it stands: left as vanilla lava it would start to run
                    ServerLevel level = TyphonMod.level(c.getSource().getServer(), v);
                    if (level != null) v.lava.freezeAll(new FabricWorld(level));
                    int waiting = v.lava.stats().waitingCells();
                    if (level != null && waiting > 0) {
                        // deleted now, its lava there would be vanilla lava when those chunks load
                        v.enabled = false;
                        TyphonMod.save(c.getSource().getServer());
                        return String.format("%s is stopped and its lava frozen, but %d columns of it are in chunks that are"
                                + " not loaded. It is kept until they are written as rock: go there (or wait until"
                                + " they load) and run the command again.", v.name, waiting);
                    }
                    TyphonMod.remove(c.getSource().getServer(), v);
                    TyphonMod.save(c.getSource().getServer());
                    return "Deleted " + v.name + ".";
                })))));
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
        if (TyphonMod.volcanoes.containsKey(name)) {
            source.sendFailure(Component.literal("A volcano named " + name + " already exists."));
            return 0;
        }
        BlockPos at = BlockPos.containing(source.getPosition());
        FabricVolcano volcano = FabricVolcano.create(name, source.getLevel(), at.getX(), at.getZ());
        TyphonMod.volcanoes.put(name, volcano);
        TyphonMod.save(source.getServer());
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
