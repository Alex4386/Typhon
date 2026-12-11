package me.alex4386.plugin.typhon.command;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import me.alex4386.plugin.typhon.TyphonPlugin;
import me.alex4386.typhon.core.command.CommandTree;
import me.alex4386.typhon.core.command.Node;
import me.alex4386.typhon.core.command.Reply;
import me.alex4386.typhon.core.command.TyphonCommands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Registers the core's command tree with Paper's Brigadier ({@code LifecycleEvents.COMMANDS}): one
 * literal per word, a word argument per parameter, and one greedy argument for the trailing
 * arguments, which the core parses. Permissions are the tree's; {@code plugin.yml} declares them
 * (generated from the same tree by the build).
 */
public final class PaperCommands {
    private PaperCommands() {}

    /** The tree of the running plugin: the commands, also for remote sessions. */
    public static CommandTree tree;

    public static void register(JavaPlugin plugin) {
        tree = TyphonCommands.build(new PaperActions());
        plugin.getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> {
            Commands registrar = event.registrar();
            for (Node root : tree.roots()) registrar.register(build(Commands.literal(root.name), root).build(), root.help(), List.of());
            for (Map.Entry<String, String> alias : tree.aliases().entrySet()) {
                Node root = tree.rootOf(alias.getValue());
                registrar.register(build(Commands.literal(alias.getKey()), root).build(), root.help(), List.of());
            }
        });
    }

    private static <T extends ArgumentBuilder<CommandSourceStack, T>> T build(T builder, Node node) {
        builder.requires(source -> tree.visible(node) && tree.mayUse(new PaperSender(source.getSender(), source.getLocation(), source.getExecutor()), node));
        if (node.executable()) {
            builder.executes(PaperCommands::run);
            if (!node.args().isEmpty())
                builder.then(Commands.argument("args", StringArgumentType.greedyString()).suggests(SUGGEST).executes(PaperCommands::run));
        }
        for (Node child : node.children()) {
            if (!tree.visible(child)) continue;
            if (child.isParam()) builder.then(build(Commands.argument(child.name, StringArgumentType.word()).suggests(SUGGEST), child));
            else builder.then(build(Commands.literal(child.name), child));
        }
        return builder;
    }

    private static final SuggestionProvider<CommandSourceStack> SUGGEST = (context, builder) -> {
        String full = builder.getInput();
        // the line may be execute ... run <ours>, or our namespaced root
        String[] tokens = tree.commandTokens(full, true);
        if (tokens.length < 2) return builder.buildFuture();
        SuggestionsBuilder at = builder.createOffset(full.lastIndexOf(' ') + 1);
        CommandSourceStack source = context.getSource();
        for (String s : tree.complete(new PaperSender(source.getSender(), source.getLocation(), source.getExecutor()), tokens[0],
                Arrays.copyOfRange(tokens, 1, tokens.length))) at.suggest(s);
        return at.buildFuture();
    };

    private static int run(CommandContext<CommandSourceStack> context) {
        // the line may be execute ... run <ours>, or our namespaced root
        String[] tokens = tree.commandTokens(context.getInput(), false);
        if (tokens.length == 0) return 0;
        CommandSourceStack source = context.getSource();
        Reply reply = tree.dispatch(new PaperSender(source.getSender(), source.getLocation(), source.getExecutor()), tokens[0],
                Arrays.copyOfRange(tokens, 1, tokens.length));
        show(source.getSender(), reply);
        return reply.ok() ? 1 : 0;
    }

    /**
     * A reply in chat: lines of a refused command in red, a line that is a link clickable, and the
     * answer of /typhon web click-to-copy.
     */
    public static void show(CommandSender sender, Reply reply) {
        for (String line : reply.lines()) {
            if (!reply.ok()) sender.sendMessage(Component.text(line, NamedTextColor.RED));
            else if (me.alex4386.typhon.remote.WebCommand.isAnswer(reply, line))
                sender.sendMessage(Component.text(line, NamedTextColor.AQUA).clickEvent(ClickEvent.copyToClipboard(line))
                        .hoverEvent(net.kyori.adventure.text.event.HoverEvent.showText(Component.text("Click to copy"))));
            else if (me.alex4386.typhon.remote.WebCommand.isLink(line))
                sender.sendMessage(Component.text(line, NamedTextColor.AQUA).clickEvent(ClickEvent.openUrl(line)));
            else sender.sendMessage(Component.text(line));
        }
    }

    static TyphonPlugin plugin() {
        return (TyphonPlugin) TyphonPlugin.plugin;
    }
}
