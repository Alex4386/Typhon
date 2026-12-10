package me.alex4386.typhon.core.water;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import me.alex4386.typhon.core.engine.StepBudget;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.Keys;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;

/** What the cave observer makes of the sections it is shown: flooded caves for the groundwater, lava pockets for the world. */
class CaveObserverTest {
    static final byte ROCK = (byte) BlockKind.ROCK.ordinal(), AIR = (byte) BlockKind.AIR.ordinal(), WATER = (byte) BlockKind.WATER.ordinal(),
            LAVA = (byte) BlockKind.LAVA.ordinal();

    private static void set(byte[] kinds, int x0, int x1, int y, int z0, int z1, byte kind) {
        for (int x = x0; x < x1; x++) for (int z = z0; z < z1; z++) kinds[Keys.local(x, y, z)] = kind;
    }

    private static CaveObserver observer(GroundwaterTest.Rig rig, int lavaLevelY) {
        CaveObserver caves = new CaveObserver(rig.water, rig.surface, null, null, rig.settings);
        caves.range(() -> -64, () -> 320, () -> lavaLevelY);
        return caves;
    }

    @Test
    void aFloodedCaveAndALavaPocketAreFound() throws IOException {
        GroundwaterTest.Rig rig = new GroundwaterTest.Rig(GroundwaterTest.FINE);
        WaterPatch p = rig.water.claim(0, 0);
        rig.floor(0, 0, 256, 256, 100, 0);
        CaveObserver caves = observer(rig, -55);
        // the section y 48..63 of chunk 1, 1: rock, a cave with a pool, a cave full of water, lava in a hole
        byte[] kinds = new byte[4096];
        Arrays.fill(kinds, ROCK);
        set(kinds, 0, 4, 2, 0, 4, WATER);
        set(kinds, 0, 4, 3, 0, 4, WATER);
        set(kinds, 0, 4, 4, 0, 4, AIR); // the pool's surface is at the top of y 51
        set(kinds, 8, 12, 6, 8, 12, WATER); // rock over it
        set(kinds, 4, 8, 9, 12, 16, LAVA);
        set(kinds, 4, 8, 10, 12, 16, LAVA);
        long section = Keys.section(1, 3, 1);
        caves.sectionObserved(section, kinds);
        rig.run(1);
        assertEquals(WaterPatch.FIXED_AQUIFER, rig.water.flags(17, 17), "air over the water: its surface is the table");
        assertEquals(rig.domain.scale.elevationM(52), p.head[p.cell(17, 17)], 1e-9);
        assertEquals(WaterPatch.AQUIFER_FLOOR, rig.water.flags(25, 25), "rock over the water: the table is at least that high");
        assertEquals(0, rig.water.flags(21, 17), "no water under this column");
        assertEquals(32, caves.flooded, "two caves of sixteen columns");
        List<CaveObserver.LavaPocket> pockets = caves.lavaPockets();
        assertEquals(1, pockets.size());
        assertEquals(58, pockets.get(0).y(), "its highest lava");
        assertEquals(32, pockets.get(0).blocks());
        assertTrue(caves.dirty());

        // world.json keeps the list
        JsonArray json = caves.toJson();
        assertFalse(caves.dirty());
        CaveObserver other = observer(rig, -55);
        other.load(json);
        assertEquals(pockets, other.lavaPockets());
        assertFalse(other.dirty());
        json.get(0).getAsJsonObject().addProperty("blocks", 0);
        assertThrows(IOException.class, () -> observer(rig, -55).load(json), "a pocket without lava cannot be");

        // read again after the pool was drained and the lava froze: both are gone
        set(kinds, 0, 4, 2, 0, 4, AIR);
        set(kinds, 0, 4, 3, 0, 4, AIR);
        set(kinds, 4, 8, 9, 12, 16, ROCK);
        set(kinds, 4, 8, 10, 12, 16, ROCK);
        caves.sectionObserved(section, kinds);
        rig.run(2);
        assertEquals(0, rig.water.flags(17, 17));
        assertEquals(WaterPatch.AQUIFER_FLOOR, rig.water.flags(25, 25));
        assertTrue(caves.lavaPockets().isEmpty() && caves.dirty());
        assertEquals(2, caves.observed);
    }

    @Test
    void lavaAtTheBottomOfTheWorldOrOfAFlowIsNoPocket() {
        GroundwaterTest.Rig rig = new GroundwaterTest.Rig(GroundwaterTest.FINE);
        rig.water.claim(0, 0);
        rig.floor(0, 0, 256, 256, 100, 0);
        byte[] kinds = new byte[4096];
        Arrays.fill(kinds, ROCK);
        set(kinds, 0, 16, 5, 0, 16, LAVA);
        // at or under the world's lava level: the lava sea
        CaveObserver sea = observer(rig, 60);
        sea.sectionObserved(Keys.section(0, 3, 0), kinds);
        assertTrue(sea.lavaPockets().isEmpty());
        // the level is not known: nothing can be told
        CaveObserver unknown = observer(rig, Integer.MIN_VALUE);
        unknown.sectionObserved(Keys.section(0, 3, 0), kinds);
        assertTrue(unknown.lavaPockets().isEmpty());
        // lava of a simulated flow that ran into a hole
        CaveObserver own = observer(rig, -55);
        own.ownLava(column -> Keys.columnX(column) < 8);
        own.sectionObserved(Keys.section(0, 3, 0), kinds);
        assertEquals(1, own.lavaPockets().size());
        assertTrue(own.lavaPockets().get(0).x() >= 8, "the highest lava that is nobody's: " + own.lavaPockets().get(0));
        // without a world service nothing is asked for
        own.step(1, StepBudget.unlimited());
        assertEquals(0, own.asked);
    }

    @Test
    void whatLiesOnTheFloorIsNoCave() {
        GroundwaterTest.Rig rig = new GroundwaterTest.Rig(GroundwaterTest.FINE);
        rig.water.claim(0, 0);
        rig.floor(0, 0, 256, 256, 52, 3); // the floor of a lake at y 52, in the section that is read
        byte[] kinds = new byte[4096];
        Arrays.fill(kinds, ROCK);
        for (int y = 5; y < 8; y++) set(kinds, 0, 16, y, 0, 16, WATER); // the lake itself, y 53..55
        for (int y = 8; y < 16; y++) set(kinds, 0, 16, y, 0, 16, AIR);
        CaveObserver caves = observer(rig, -55);
        caves.sectionObserved(Keys.section(0, 3, 0), kinds);
        rig.run(1);
        assertEquals(0, caves.flooded, "water over the floor is surface water");
        assertEquals(WaterPatch.FIXED_SURFACE, rig.water.flags(8, 8));
    }
}
