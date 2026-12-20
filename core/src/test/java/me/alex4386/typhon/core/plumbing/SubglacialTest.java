package me.alex4386.typhon.core.plumbing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import me.alex4386.typhon.core.physics.VentEnvironment;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.platform.Keys;
import org.junit.jupiter.api.Test;

/**
 * A vent under snow and ice (products P26d): the ice's weight confines it, the magma's heat melts a vault of water that wets
 * the eruption, the ice cauldron over it sinks by the volume melted, and the eruption breaks through once no ice is left over
 * the vent.
 */
class SubglacialTest {
    static final int Y = PlumbingRig.VENT_Y;

    /** Ice blocks over flat ground, {@code blocks} deep out to {@code radius} columns from the vent. */
    static final class Ice implements IceCover {
        final Long2IntOpenHashMap blocks = new Long2IntOpenHashMap();
        double airC = -5;
        long sunk;

        Ice(int radius, int deep) {
            for (int x = -radius; x <= radius; x++) for (int z = -radius; z <= radius; z++) if (deep > 0) blocks.put(Keys.column(x, z), deep);
        }

        @Override
        public int frozen(int x, int z) {
            return blocks.get(Keys.column(x, z)) << 16;
        }

        @Override
        public double top(int x, int z) {
            return blocks.get(Keys.column(x, z)) > 0 ? ICE : 0;
        }

        @Override
        public boolean sink(int x, int z) {
            long k = Keys.column(x, z);
            int n = blocks.get(k);
            if (n <= 0) return false;
            blocks.put(k, n - 1);
            sunk++;
            return true;
        }

        @Override
        public double iceC(int x, int z) {
            return Math.min(0, airC);
        }

        long total() {
            long n = 0;
            for (int b : blocks.values()) n += b;
            return n;
        }
    }

    static PlumbingRig rig(IceCover ice) {
        PlumbingRig rig = new PlumbingRig().crust(-1500).observe(40);
        // a basaltic eruption of some 30 m³/s, Gjálp's order (about 0.45 km³ over 13 days)
        rig.plumbing.manualFluxM3PerS = 30;
        if (ice != null) rig.world.ice(ice);
        return rig;
    }

    static ConduitState open(PlumbingRig rig) {
        ConduitState c = rig.plumbing.open("main", 0, Y, 0, Plumbing.FeedChoice.MANUAL);
        assertNotNull(c);
        return c;
    }

    @Test
    void theMeltIsTheHeatOverWhatAKgOfIceTakes() {
        SubglacialVault v = new SubglacialVault(1e4);
        double heat = 7.3e12, iceC = -12;
        double melt = v.melt(heat, 0, 2.6e6, iceC, IceCover.ICE);
        assertEquals(heat / (3.34e5 + 2100 * 12), melt, melt * 1e-12);
        assertEquals(melt, v.waterKg, melt * 1e-12);
        assertEquals(melt / IceCover.ICE, v.owedM3, 1e-9 * v.owedM3);
        // steam leaves with its heat; it takes no more than the vault holds and the step melts
        double steam = 1e6, s = 2.6e6;
        double more = v.melt(heat, steam, s, iceC, IceCover.ICE);
        assertEquals((heat - steam * s) / (3.34e5 + 2100 * 12), more, more * 1e-12);
        assertEquals(melt + more - steam, v.waterKg, v.waterKg * 1e-12);
        SubglacialVault dry = new SubglacialVault(1e4);
        dry.melt(0, 5e3, s, 0, IceCover.ICE);
        assertEquals(0, dry.steamKg, "no water, no steam");
        assertEquals(0, dry.waterKg);
        // the books
        assertEquals(v.meltKg - v.steamKg, v.waterKg, v.waterKg * 1e-12);
        assertEquals(v.heatJ, v.meltKg * (3.34e5 + 2100 * 12), v.heatJ * 1e-12);
    }

    @Test
    void theRingsWalkOutFromTheVent() {
        int[] at = new int[2];
        java.util.HashSet<Long> seen = new java.util.HashSet<>();
        for (int n = 0; n < SubglacialVault.ringColumns(5); n++) {
            SubglacialVault.ring(n, at);
            int k = Math.max(Math.abs(at[0]), Math.abs(at[1]));
            assertTrue(SubglacialVault.ringColumns(k) > n && (k == 0 || SubglacialVault.ringColumns(k - 1) <= n), "column " + n + " in ring " + k);
            assertTrue(seen.add(Keys.column(at[0], at[1])), "each column once");
        }
        assertEquals(121, seen.size());
    }

    @Test
    void noIceNoChange() {
        PlumbingRig bare = rig(null), cover = rig(new Ice(0, 0));
        ConduitState a = open(bare), b = open(cover);
        assertEquals(bare.plumbing.environment(a, bare.domain), cover.plumbing.environment(b, cover.domain));
        for (int i = 0; i < 30; i++) {
            bare.tick(60);
            cover.tick(60);
            VentOutput x = a.lastOutput, y = b.lastOutput;
            if (x == null) {
                assertNull(y);
                continue;
            }
            assertEquals(x.massRateKgPerS, y.massRateKgPerS, 0, "bit for bit at tick " + i);
            assertEquals(x.wetKgPerS, y.wetKgPerS, 0);
            assertEquals(x.ashKgPerS, y.ashKgPerS, 0);
        }
        assertEquals(a.eruptedM3, b.eruptedM3, 0);
        assertNull(b.vault, "no ice, no vault");
    }

    @Test
    void aVentUnder400MetresOfIceEruptsWetWhileItsVaultHoldsWater() {
        Ice ice = new Ice(60, 40);
        PlumbingRig rig = rig(ice);
        ConduitState c = open(rig);
        VentEnvironment dry = rig.plumbing.environment(c, rig.domain);
        assertEquals(400, dry.iceThicknessM(), 1e-9);
        assertFalse(dry.wet(), "no meltwater yet: dry under the ice");
        boolean wet = false;
        double surfacedOrSteam = 0, magmaJ = 0, magmaM3 = 0;
        for (int i = 0; i < 40; i++) {
            rig.tick(60);
            VentOutput o = c.lastOutput;
            if (o != null && o.massRateKgPerS > 0) {
                magmaJ += o.massRateKgPerS * rig.config.clastHeatCapacityJPerKgK * (c.feed.magma().temperatureK() - 273.15) * 60;
                magmaM3 += o.massRateKgPerS / o.magmaDensityKgPerM3 * 60;
            }
            if (o != null && c.system.erupting && c.vault != null && c.vault.waterKg > 0) {
                wet |= o.wetKgPerS > 0 && o.rimWaterKgPerS > 0;
                surfacedOrSteam += o.columnSteamKgPerS + o.submarineMixedKgPerS;
            }
        }
        assertNotNull(c.vault, "the vault formed");
        assertTrue(c.vault.waterKg > 0, "it holds water");
        VentEnvironment env = rig.plumbing.environment(c, rig.domain);
        assertTrue(env.wet(), "the vault wets the vent");
        double blocks = ice.blocks.get(Keys.column(0, 0));
        assertEquals(IceCover.ICE * blocks * 10 / rig.config.waterDensityKgPerM3, env.waterDepthM(), 1e-9, "the ice's weight as a depth of water");
        assertEquals(blocks * 10, env.iceThicknessM(), 1e-9);
        assertTrue(env.weirHeadM() > 0 && env.weirHeadM() <= env.waterDepthM());
        assertTrue(wet, "the vault's water fragmented magma");
        assertTrue(surfacedOrSteam > 0, "the water made steam or mixed with the jet");
        System.out.printf("400 m of ice: vault %.3g kg, melt %.3g kg, steam %.3g kg, heat %.3g J, sunk %d blocks%n", c.vault.waterKg,
                c.vault.meltKg, c.vault.steamKg, c.vault.heatJ, rig.plumbing.iceBlocksSunk);
        // Gjálp 1996 for comparison only (Gudmundsson et al. 2004, abstract only, not read): 50–60 % of the magma's heat went
        // into melting, about 3 km³ of ice for some 0.45 km³ of magma
        System.out.printf("heat to the vault %.0f %% of the magma's down to 0 °C (Gjálp 50–60 %%); ice melted %.1f m³ per m³ of magma%n",
                100 * c.vault.heatJ / magmaJ, c.vault.meltM3 / magmaM3);
    }

    @Test
    void theCauldronSinksByTheMeltUntilTheEruptionBreaksThrough() {
        Ice ice = new Ice(10, 3);
        PlumbingRig rig = rig(ice);
        ConduitState c = open(rig);
        long before = ice.total();
        double block = PlumbingRig.SCALE.cubicMetresPerBlock();
        int i = 0;
        for (; i < 5000 && ice.blocks.get(Keys.column(0, 0)) > 0; i++) {
            rig.tick(60);
            SubglacialVault v = c.vault;
            if (v == null) continue;
            // the books: what sank and what is owed is what melted, as ice; the water is what melted less the steam
            assertEquals(v.meltM3, v.sunkM3 + v.owedM3 + v.widenedM3, 1e-9 * Math.max(1, v.meltM3), "tick " + i);
            assertTrue(v.owedM3 < block, "a whole block's volume owed sinks");
            assertEquals(v.meltKg - v.steamKg, v.waterKg, 1e-9 * Math.max(1, v.meltKg));
            assertEquals((before - ice.total()) * block, v.sunkM3, 1e-6);
            assertEquals(rig.plumbing.iceBlocksSunk, before - ice.total());
        }
        SubglacialVault v = c.vault;
        assertNotNull(v);
        assertEquals(0, ice.blocks.get(Keys.column(0, 0)), "the ice over the vent is gone after " + i + " ticks");
        // the cauldron deepened by the melt over its footprint: the vent's column lost a block a layer
        double radius = Math.sqrt(v.areaM2 / Math.PI);
        assertEquals(30, radius, 1e-9, "the footprint is the ice's thickness around the vent");
        int columns = 0;
        for (int x = -3; x <= 3; x++) for (int z = -3; z <= 3; z++) if (x * x + z * z <= 9) columns++;
        assertTrue(ice.sunk > 2 * columns && ice.sunk <= 3 * columns, "the vent's third block went in the third layer: " + ice.sunk);
        // broken through: the vent is dry and in the open, and the vault melts no more
        VentEnvironment env = rig.plumbing.environment(c, rig.domain);
        assertEquals(0, env.iceThicknessM());
        assertFalse(env.wet(), "no water stands over the vent");
        double melted = v.meltKg, water = v.waterKg;
        for (int k = 0; k < 10; k++) rig.tick(60);
        assertEquals(melted, v.meltKg, "no ice over the vent, no melt");
        assertEquals(water, v.waterKg, "the vault keeps its water until it drains (P26e)");
        System.out.printf("30 m of ice broken through after %d ticks: melt %.3g kg, heat %.3g J%n", i, v.meltKg, v.heatJ);
    }

    @Test
    void theVaultIsSavedWithItsConduit() throws Exception {
        SubglacialVault v = new SubglacialVault(2827.4);
        v.melt(1e12, 1e5, 2.6e6, -3, IceCover.ICE);
        v.cursor = 17;
        SubglacialVault back = SubglacialVault.fromJson(v.toJson());
        assertEquals(v.toJson(), back.toJson());
    }
}
