package me.alex4386.typhon.core.products;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.platform.PlacedBlocks;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

/** What one clast does where it hits, and the shock-tube launch of a blast. */
class BombImpactTest {
    @Test
    void theShockTubeMatchesTheTextbookCase() {
        // air into air at a pressure ratio of 10 and the same temperature: p2/p1 = 2.85 solves the shock-tube equation
        double a = Math.sqrt(1.4 * 287.05 * 288.15);
        double u = Launcher.shockTubeSpeed(10 * 101325, 1.4, a, 101325, 1.4, a);
        double p21 = 2.85, expected = a / 1.4 * (p21 - 1) * Math.sqrt(2 * 1.4 / 2.4 / (p21 + 0.4 / 2.4));
        assertEquals(expected, u, 0.01 * expected, "gas speed behind the shock");
        assertEquals(0, Launcher.shockTubeSpeed(101325, 1.4, a, 101325, 1.4, a), "no overpressure, no blast");
        assertTrue(Launcher.shockTubeSpeed(100 * 101325, 1.4, a, 101325, 1.4, a) > u, "harder for more pressure");
    }

    @Test
    void theFragilityCurvesSitOnTheirMedians() {
        for (BombImpact.Cladding c : BombImpact.Cladding.values()) {
            assertEquals(0.5, BombImpact.breakShare(c.medianJ, c, 0), 1e-9, c + " at its median");
            assertTrue(BombImpact.breakShare(c.medianJ / 10, c, 0) < 0.01, c + " far below");
            assertTrue(BombImpact.breakShare(c.medianJ * 10, c, 0) > 0.99, c + " far above");
        }
        // sheet roofs: 400–1000 J as ±1σ
        assertEquals(0.159, BombImpact.breakShare(400, BombImpact.Cladding.SHEET, 0), 0.002);
        assertEquals(0.841, BombImpact.breakShare(1000, BombImpact.Cladding.SHEET, 0), 0.002);
        // 5 cm of ash triples what it takes
        BombImpact.Cladding tile = BombImpact.Cladding.TILE;
        assertEquals(0.5, BombImpact.breakShare(3 * tile.medianJ, tile, 0.05), 1e-9, "cushioned at 5 cm");
        assertEquals(0, BombImpact.breakShare(0, tile, 0));
    }

    @Test
    void biggerClastsLightFiresAtLowerTemperatures() {
        assertEquals(Double.POSITIVE_INFINITY, BombImpact.ignitionC(1e-3), "nothing under 2.4 mm flamed");
        assertEquals(1200, BombImpact.ignitionC(2.4e-3), 1e-9);
        assertEquals(650, BombImpact.ignitionC(19.1e-3), 1e-9);
        assertEquals(650, BombImpact.ignitionC(0.5), 1e-9, "the largest tested's value for bombs");
        assertTrue(BombImpact.ignitionC(5e-3) < 1200 && BombImpact.ignitionC(5e-3) > 650);
    }

    @Test
    void playersAndRoofsHaveTheirAreas() {
        assertEquals(1, BombImpact.roofAreaM2(true, 10));
        assertEquals(100, BombImpact.roofAreaM2(false, 10));
        assertEquals(BombImpact.BODY_TOP_M2, BombImpact.playerAreaM2(0, true, 10), 1e-12, "from above: the shoulders");
        double sin45 = Math.sqrt(0.5);
        assertEquals(BombImpact.BODY_TOP_M2 + BombImpact.BODY_SIDE_M2, BombImpact.playerAreaM2(sin45, true, 10), 1e-12,
                "at 45°: the side takes as many clasts per m² as the ground (tan θ = 1)");
        assertEquals(0, BombImpact.playerAreaM2(1, true, 10), "a clast moving flat never comes down");
        assertEquals(36, BombImpact.playerAreaM2(0, false, 10), 1e-9, "the hitbox's top at 10 m a block");
        assertEquals(10, BombImpact.damageHp(100), 1e-12, "a heart per 20 J");
    }

    @Test
    void blocksAreCladAsTheirMaterial() {
        assertEquals(BombImpact.Cladding.GLASS, BombImpact.cladding("minecraft:glass_pane"));
        assertEquals(BombImpact.Cladding.GLASS, BombImpact.cladding("minecraft:red_stained_glass"));
        assertEquals(BombImpact.Cladding.TILE, BombImpact.cladding("minecraft:white_terracotta"));
        assertEquals(BombImpact.Cladding.SHEET, BombImpact.cladding("minecraft:iron_block"));
        assertEquals(BombImpact.Cladding.SHEET, BombImpact.cladding("minecraft:waxed_cut_copper"));
        assertEquals(BombImpact.Cladding.TIMBER, BombImpact.cladding("minecraft:spruce_planks"));
        assertEquals(BombImpact.Cladding.TIMBER, BombImpact.cladding("minecraft:oak_stairs"));
        assertEquals(BombImpact.Cladding.CONCRETE, BombImpact.cladding("minecraft:gray_concrete"));
        assertEquals(BombImpact.Cladding.MASONRY, BombImpact.cladding("minecraft:gray_concrete_powder"));
        assertEquals(BombImpact.Cladding.MASONRY, BombImpact.cladding("minecraft:stone_bricks"));
    }

    @Test
    void theRecordGivesTheTopMarkOfAColumn() {
        PlacedBlocks r = new PlacedBlocks();
        assertEquals(Integer.MIN_VALUE, r.topY(3, 5));
        r.set(3, 70, 5, true);
        r.set(3, 64, 5, true);
        r.set(3, -20, 5, true);
        r.set(4, 90, 5, true);
        assertEquals(70, r.topY(3, 5));
        assertEquals(70, r.topY(16 + 3, 5), "chunk-local");
        r.set(3, 70, 5, false);
        assertEquals(64, r.topY(3, 5));
        List<int[]> columns = new ArrayList<>();
        r.forEachColumn((x, z) -> columns.add(new int[] {x, z}));
        assertEquals(2, columns.size(), "two columns have marks");
        assertEquals(3, columns.get(0)[0]);
        assertEquals(4, columns.get(1)[0]);
    }

    @Test
    void theTargetsForgetAnUnloadedChunk() {
        BombTargets t = new BombTargets();
        t.roof(3, 5, 70, BombImpact.Cladding.GLASS, false);
        t.roof(20, 5, 70, BombImpact.Cladding.GLASS, false);
        t.chunkUnloaded(0, 0);
        assertEquals(1, t.roofCount());
        t.clearRoof(20, 5);
        assertEquals(0, t.roofCount());
    }
}
