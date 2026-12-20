package me.alex4386.plugin.typhon;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.products.BlastWave;
import me.alex4386.typhon.core.products.Blasts;

import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Pig;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The Folia guard of the air blasts on Paper (products P17d): a player's thread applies a blast to the mobs near the player
 * only where its region owns them. A mob of another region is never touched: any call on it fails the test.
 */
class TyphonBlastsTest {
    private final List<String> touched = new ArrayList<>();

    /** A pig that fails the test on any call but identity; or, {@code dead}, one that answers its id and that it is dead. */
    private Pig pig(String name, boolean dead) {
        UUID id = UUID.randomUUID();
        return (Pig) Proxy.newProxyInstance(Pig.class.getClassLoader(), new Class<?>[] {Pig.class}, (proxy, method, args) -> switch (method.getName()) {
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            case "toString" -> name;
            default -> {
                touched.add(name + "." + method.getName());
                if (!dead) throw new UnsupportedOperationException(name + " touched off its region: " + method);
                yield switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "isDead" -> true;
                    default -> throw new UnsupportedOperationException(method.toString());
                };
            }
        });
    }

    /** A spectator at (x, 64, 0) with {@code near} around it. */
    private Player player(double x, List<Entity> near) {
        UUID id = UUID.randomUUID();
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[] {Player.class}, (proxy, method, args) -> switch (method.getName()) {
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            case "isValid" -> true;
            case "getLocation" -> new Location(null, x, 64, 0);
            case "getNearbyEntities" -> near;
            case "getUniqueId" -> id;
            case "isDead" -> false;
            case "getGameMode" -> GameMode.SPECTATOR;
            default -> throw new UnsupportedOperationException(method.toString());
        });
    }

    @Test
    void aMobOfAnotherRegionIsNeverTouched() {
        Pig foreign = pig("foreign", false), own = pig("own", true);
        Player player = player(10, List.of(foreign, own));
        Blasts.Event e = new Blasts.Event(0, 64, 0, 1000 * BlastWave.TNT_J_PER_KG, 1000, 1, 0);
        List<Set<UUID>> seen = List.of(ConcurrentHashMap.newKeySet());
        TyphonBlasts.around(player, List.of(e), seen, 0.05, entity -> entity == own);
        assertTrue(touched.stream().noneMatch(t -> t.startsWith("foreign")), "the other region's mob: " + touched);
        assertTrue(touched.contains("own.getUniqueId") && touched.contains("own.isDead"), "the region's own mob is looked at: " + touched);
        assertEquals(2, seen.get(0).size(), "the player and its region's mob");
    }

    @Test
    void aPlayerBeyondTheReachLooksAtNothing() {
        Pig foreign = pig("far", false);
        Blasts.Event e = new Blasts.Event(0, 64, 0, 1000 * BlastWave.TNT_J_PER_KG, 1000, 1, 0);
        Player player = player(e.reachBlocks() + TyphonBlasts.REACH + 10, List.of(foreign));
        List<Set<UUID>> seen = List.of(ConcurrentHashMap.newKeySet());
        TyphonBlasts.around(player, List.of(e), seen, 0.05, entity -> true);
        assertTrue(touched.isEmpty() && seen.get(0).isEmpty(), "nothing: " + touched);
    }
}
