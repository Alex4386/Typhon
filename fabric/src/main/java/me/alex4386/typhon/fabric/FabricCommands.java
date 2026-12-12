package me.alex4386.typhon.fabric;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import me.alex4386.typhon.core.command.CommandTree;
import me.alex4386.typhon.core.command.Node;
import me.alex4386.typhon.core.command.Permission;
import me.alex4386.typhon.core.command.Reply;
import me.alex4386.typhon.core.command.Sender;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

import java.net.URI;
import java.util.Map;
import java.util.UUID;

/**
 * Registers the core's command tree ({@code TyphonCommands}) with Brigadier: one literal per word of
 * the tree, a word argument per parameter ({@code <v>}, {@code <vent>}), and one greedy argument for
 * the trailing arguments of a command, which the core parses. Nothing here knows what a command does.
 */
public final class FabricCommands {
    private FabricCommands() {}

    /** The tree of the running server; set when the commands are registered. */
    static CommandTree tree;

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher, CommandTree commands) {
        tree = commands;
        for (Node root : commands.roots()) dispatcher.register(build(Commands.literal(root.name), root));
        for (Map.Entry<String, String> alias : commands.aliases().entrySet()) {
            Node root = commands.rootOf(alias.getValue());
            dispatcher.register(build(Commands.literal(alias.getKey()), root));
        }
    }

    private static <T extends ArgumentBuilder<CommandSourceStack, T>> T build(T builder, Node node) {
        builder.requires(source -> tree.visible(node) && tree.mayUse(sender(source), node));
        if (node.executable()) {
            builder.executes(FabricCommands::run);
            if (!node.args().isEmpty())
                builder.then(Commands.argument("args", StringArgumentType.greedyString()).suggests(SUGGEST).executes(FabricCommands::run));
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
        for (String s : tree.complete(sender(context.getSource()), tokens[0], java.util.Arrays.copyOfRange(tokens, 1, tokens.length))) at.suggest(s);
        return at.buildFuture();
    };

    private static int run(CommandContext<CommandSourceStack> context) {
        // the line may be execute ... run <ours>, or our namespaced root
        String[] tokens = tree.commandTokens(context.getInput(), false);
        if (tokens.length == 0) return 0;
        CommandSourceStack source = context.getSource();
        Reply reply = tree.dispatch(sender(source), tokens[0], java.util.Arrays.copyOfRange(tokens, 1, tokens.length));
        show(source, reply);
        return reply.ok() ? 1 : 0;
    }

    /** A reply in chat: a line that is a link clickable, and the answer of /typhon web click-to-copy. */
    static void show(CommandSourceStack source, Reply reply) {
        for (String line : reply.lines()) {
            if (!reply.ok()) source.sendFailure(Component.literal(line));
            else if (me.alex4386.typhon.remote.WebCommand.isAnswer(reply, line)) source.sendSuccess(() -> copy(line), false);
            else if (me.alex4386.typhon.remote.WebCommand.isLink(line)) source.sendSuccess(() -> link(line), false);
            else source.sendSuccess(() -> Component.literal(line), false);
        }
    }

    private static Component copy(String text) {
        ClickEvent click = new ClickEvent.CopyToClipboard(text);
        HoverEvent hover = new HoverEvent.ShowText(Component.literal("Click to copy"));
        return Component.literal(text).withStyle(style -> style.withClickEvent(click).withHoverEvent(hover).withColor(ChatFormatting.AQUA));
    }

    private static Component link(String url) {
        try {
            ClickEvent click = new ClickEvent.OpenUrl(URI.create(url));
            return Component.literal(url).withStyle(style -> style.withClickEvent(click).withColor(ChatFormatting.AQUA).withUnderlined(true));
        } catch (IllegalArgumentException e) {
            return Component.literal(url);
        }
    }

    static Sender sender(CommandSourceStack source) {
        return new FabricSender(source);
    }

    /** A Brigadier source as the core's {@link Sender}: operators (level 2) hold every OPERATOR node. */
    record FabricSender(CommandSourceStack source) implements Sender {
        @Override
        public void tell(String line) {
            // on the server thread, where a source's messages belong
            source.getServer().execute(() -> source.sendSystemMessage(Component.literal(line)));
        }

        @Override
        public String name() {
            return source.getTextName();
        }

        @Override
        public boolean has(Permission permission) {
            return permission.grant() == Permission.Grant.EVERYONE || Commands.hasPermission(Commands.LEVEL_GAMEMASTERS).test(source);
        }

        @Override
        public UUID player() {
            ServerPlayer p = source.getPlayer();
            return p == null ? null : p.getUUID();
        }

        @Override
        public String world() {
            return source.getLevel().dimension().identifier().toString();
        }

        @Override
        public double x() {
            return source.getPosition().x;
        }

        @Override
        public double y() {
            return source.getPosition().y;
        }

        @Override
        public double z() {
            return source.getPosition().z;
        }

        @Override
        public float yaw() {
            return source.getRotation().y;
        }

        @Override
        public int[] lookTarget(int reach) {
            ServerPlayer p = source.getPlayer();
            if (p == null) return null;
            HitResult hit = p.pick(reach, 1f, true); // fluids stop the look, as on Paper and in inspect
            if (!(hit instanceof BlockHitResult block) || hit.getType() != HitResult.Type.BLOCK) return null;
            return new int[] {block.getBlockPos().getX(), block.getBlockPos().getY(), block.getBlockPos().getZ()};
        }
    }
}
