package me.alex4386.typhon.core.products.pdc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.express.Alteration;
import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.platform.HostWorld;
import org.junit.jupiter.api.Test;

/**
 * Trees and a density current (products plan P13b): the snapping rule against Guinn et al. 2022's eq. 6, the real
 * allometry, a layer thinner than the tree, the side a tree falls to, and the block-count modes.
 */
class TreeFallTest {
    /** A dense layer only: speed, thickness, density and vector. NaN times for the surge. */
    static FieldView.Current dense(double speed, double thicknessM, double density, double vx, double vz, double tempC) {
        return new FieldView.Current(0, 10, (float) speed, (float) thicknessM, (float) density, (float) vx, (float) vz, (float) tempC, Double.NaN,
                Double.NaN, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
    }

    @Test
    void aUniformFullLoadReproducesGuinnsEquationSix() {
        // eq. 6: Pdyn = π r² σ / (4 z² Cd); a trunk of r 0.5 m and z 15 m (Clarke & Voight's tree at 8 km, as Guinn et al. cite it)
        TreeFall.Tree t = new TreeFall.Tree(15, 1.0);
        double r = 0.5, z = 15;
        double eq6 = Math.PI * r * r * TreeFall.STRENGTH_PA / (4 * z * z * TreeFall.DRAG);
        assertEquals(eq6, TreeFall.uniformCriticalPa(t), 1e-9 * eq6);
        // a layer deeper than the tree loads it uniformly: it snaps just past eq. 6's pressure and stands just below it
        double h = 40;
        Impact.Profile over = Impact.dense(1, Math.sqrt(2 * eq6 * 1.0001), h), under = Impact.dense(1, Math.sqrt(2 * eq6 * 0.9999), h);
        assertTrue(TreeFall.falls(over, t), "snaps above eq. 6");
        assertFalse(TreeFall.falls(under, t), "stands below eq. 6");
        assertEquals(TreeFall.criticalMomentNm(t), TreeFall.momentNm(Impact.dense(1, Math.sqrt(2 * eq6), h), t), 1e-9 * TreeFall.criticalMomentNm(t),
                "the moment at eq. 6's pressure is the snapping moment");
        System.out.printf("eq. 6 for r 0.5 m, z 15 m: %.1f kPa (Clarke & Voight's tree: 39.7 kPa, from its own σ)%n", eq6 / 1e3);
    }

    @Test
    void underTheRealAllometryTallerTreesNeedMorePressure() {
        double last = 0;
        for (double h = 5; h <= 60; h += 5) {
            TreeFall.Tree t = new TreeFall.Tree(h, TreeFall.diameterM(h));
            double p = TreeFall.uniformCriticalPa(t);
            assertTrue(p > last, "P_crit grows with height: " + p + " at " + h + " m");
            last = p;
        }
        // d ∝ H^1.4, so P_crit ∝ d² / H² ∝ H^0.8
        TreeFall.Tree a = new TreeFall.Tree(10, TreeFall.diameterM(10)), b = new TreeFall.Tree(40, TreeFall.diameterM(40));
        double ratio = TreeFall.uniformCriticalPa(b) / TreeFall.uniformCriticalPa(a);
        assertEquals(Math.pow(4, 0.8), ratio, 1e-9);
        // the allometry as read: a 20 m tree is about 64 cm thick
        assertEquals(0.64, TreeFall.diameterM(20), 0.01);
        // in the real mode, a spruce is taller than an acacia and needs more
        TreeFall.Tree spruce = TreeFall.size(TreeFall.Mode.REAL, "minecraft:spruce_log", 7, 1, 10);
        TreeFall.Tree acacia = TreeFall.size(TreeFall.Mode.REAL, "minecraft:stripped_acacia_wood", 7, 1, 10);
        assertTrue(spruce.heightM() > acacia.heightM());
        assertTrue(TreeFall.uniformCriticalPa(spruce) > TreeFall.uniformCriticalPa(acacia));
        assertEquals(TreeFall.DEFAULT_HEIGHT_M, TreeFall.size(TreeFall.Mode.REAL, "somemod:odd_log", 7, 1, 10).heightM());
        for (String s : new String[] {"oak", "spruce", "birch", "jungle", "acacia", "dark_oak", "mangrove", "cherry", "pale_oak"}) {
            TreeFall.Tree t = TreeFall.size(TreeFall.Mode.REAL, "minecraft:" + s + "_log", 1, 1, 1);
            System.out.printf("%s: H %.0f m, d %.2f m, uniform P_crit %.1f kPa%n", s, t.heightM(), t.diameterM(), TreeFall.uniformCriticalPa(t) / 1e3);
        }
    }

    @Test
    void aDenseLayerThinnerThanTheTreeToppleLessThanAFullLoad() {
        TreeFall.Tree t = new TreeFall.Tree(25, TreeFall.diameterM(25));
        double p = TreeFall.uniformCriticalPa(t), rho = 1000, u = Math.sqrt(2 * p * 1.5 / rho);
        Impact.Profile full = Impact.dense(rho, u, 30), thin = Impact.dense(rho, u, 5);
        assertEquals(full.pressurePa(1), thin.pressurePa(1), 1e-9, "the same pressure");
        assertTrue(TreeFall.momentNm(thin, t) < TreeFall.momentNm(full, t), "less moment from a thinner layer");
        assertEquals(25.0 / 625, TreeFall.momentNm(thin, t) / TreeFall.momentNm(full, t), 1e-12, "h² / H²: only the lower part is loaded");
        assertTrue(TreeFall.falls(full, t), "the full load fells it");
        assertFalse(TreeFall.falls(thin, t), "the thin layer does not");
    }

    @Test
    void theLogAxisAndSideFollowTheFlowInEveryQuadrant() {
        double[][] vectors = {{3, 1}, {-3, 1}, {3, -1}, {-3, -1}, {1, 3}, {-1, 3}, {1, -3}, {-1, -3}};
        for (double[] v : vectors) {
            TreeFall.Fall f = TreeFall.direction(v[0], v[1]);
            assertNotNull(f);
            boolean alongX = Math.abs(v[0]) > Math.abs(v[1]);
            assertEquals(alongX ? HostWorld.AXIS_X : HostWorld.AXIS_Z, f.axis(), "axis of " + v[0] + "," + v[1]);
            assertEquals(alongX ? (int) Math.signum(v[0]) : 0, f.stepX(), "x side of " + v[0] + "," + v[1]);
            assertEquals(alongX ? 0 : (int) Math.signum(v[1]), f.stepZ(), "z side of " + v[0] + "," + v[1]);
        }
        assertNull(TreeFall.direction(0, 0), "no flow, no side");
        // through a passage: the layer that fells it gives the side
        TreeFall.Tree t = new TreeFall.Tree(10, 0.3);
        TreeFall.Fall f = TreeFall.fall(dense(30, 20, 1000, -2, 5, 400), t);
        assertNotNull(f, "30 m/s of a dense layer fells a 10 m tree");
        assertEquals(HostWorld.AXIS_Z, f.axis());
        assertEquals(1, f.stepZ());
        assertNull(TreeFall.fall(dense(0.5, 20, 1000, -2, 5, 400), t), "a slow layer does not");
        assertNull(TreeFall.fall(null, t));
    }

    @Test
    void theApparentAndWorldModesUseTheBlockCounts() {
        TreeFall.Tree apparent = TreeFall.size(TreeFall.Mode.APPARENT, "minecraft:oak_log", 6, 2, 10);
        assertEquals(6, apparent.heightM());
        assertEquals(2, apparent.diameterM());
        TreeFall.Tree world = TreeFall.size(TreeFall.Mode.WORLD, "minecraft:oak_log", 6, 2, 10);
        assertEquals(60, world.heightM());
        assertEquals(20, world.diameterM());
        // P_crit depends on d / H only: the two modes snap at the same uniform pressure
        assertEquals(TreeFall.uniformCriticalPa(apparent), TreeFall.uniformCriticalPa(world), 1e-9 * TreeFall.uniformCriticalPa(world));
        assertEquals(TreeFall.Mode.REAL, TreeFall.Mode.of(0));
        assertEquals(TreeFall.Mode.APPARENT, TreeFall.Mode.of(1));
        assertEquals(TreeFall.Mode.WORLD, TreeFall.Mode.of(2));
        assertEquals("real", me.alex4386.typhon.core.settings.Settings.EFFECTS_TREE_SIZE.text(0));
        assertEquals("world", me.alex4386.typhon.core.settings.Settings.EFFECTS_TREE_SIZE.text(2));
    }

    @Test
    void theHeatOfAPassageKillsOrBurnsWhatItDoesNotFell() {
        assertNull(TreeFall.heat(dense(10, 5, 1000, 1, 0, 50)), "50 °C: no harm");
        assertEquals(Alteration.KILL_TREE, TreeFall.heat(dense(10, 5, 1000, 1, 0, 150)));
        assertEquals(Alteration.BURN_TREE, TreeFall.heat(dense(10, 5, 1000, 1, 0, 300)));
    }
}
