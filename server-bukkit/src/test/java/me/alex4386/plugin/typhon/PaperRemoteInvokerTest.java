package me.alex4386.plugin.typhon;

import io.papermc.paper.command.brigadier.CommandSourceStack;
import me.alex4386.plugin.typhon.command.PaperSender;
import me.alex4386.typhon.remote.Invoker;
import org.bukkit.command.ConsoleCommandSender;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.function.IntSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Who opens a web session on Paper. Paper gives the console as the sender of a datapack function too;
 * only a source at the owners' level (the console, RCON) is the console. Minecraft's own check is
 * stood in for by {@code net.minecraft.commands.Commands} in the test sources.
 */
class PaperRemoteInvokerTest {
    private static final ConsoleCommandSender CONSOLE = (ConsoleCommandSender) Proxy.newProxyInstance(
            PaperRemoteInvokerTest.class.getClassLoader(), new Class<?>[] {ConsoleCommandSender.class},
            (proxy, method, args) -> method.getName().equals("getName") ? "CONSOLE" : null);

    /** A Brigadier source of the console's sender at a permission level. */
    private static CommandSourceStack stack(int level) {
        return (CommandSourceStack) Proxy.newProxyInstance(PaperRemoteInvokerTest.class.getClassLoader(),
                new Class<?>[] {CommandSourceStack.class, IntSupplier.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getAsInt" -> level;
                    case "getSender" -> CONSOLE;
                    default -> null;
                });
    }

    @Test
    void theConsoleIsTheConsoleOnlyAtTheOwnersLevel() {
        assertEquals(Invoker.console("CONSOLE"), PaperRemote.invoker(new PaperSender(stack(4))));
        // a datapack function: the console's sender, at function-permission-level
        assertNull(PaperRemote.invoker(new PaperSender(stack(2))));
        // not through Brigadier: the level is unknown
        assertNull(PaperRemote.invoker(new PaperSender(CONSOLE)));
    }
}
