package me.alex4386.typhon.core.products;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.physics.Column;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import me.alex4386.typhon.core.testing.TestWorld;
import me.alex4386.typhon.core.world.WorldReads;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The event tier (products plan P5): steam blasts of a known mass over flat ground, roofs and players
 * around them. Expected hits equal λ summed over the blasts; whole hits fire with no draw; hits never
 * change the deposit.
 */
class BombHitsTest {
    static final int TOP = 65;
    static final GeoScale SCALE = new GeoScale(10, 40, 63, 1);
    /** A steam blast with a focus 30 m down: a crater of about 43 m radius. */
    static final double DEPTH = 30, RADIUS = 43, OVER = 2e6, HYDRO = 1000 * 9.81 * DEPTH;

    static final class Rig implements BombField.World {
        final SettingsLayer settings = new SettingsLayer(SettingsLayer.Level.GLOBAL, "test", null, WorldProfile.NONE);
        final DepositLedger ledger;
        final BombField bombs;
        final BombTargets targets = new BombTargets();
        final List<BombHit> hits = new ArrayList<>();
        double clock;

        Rig(boolean aim) {
            ledger = new DepositLedger(new WorldReads(new TestWorld()), null, new DepositLedger.Context() {
                @Override
                public double clockS() {
                    return clock;
                }

                @Override
                public double ambientC(int x, int z) {
                    return 15;
                }

                @Override
                public double diffusivity() {
                    return 1e-6;
                }
            });
            bombs = new BombField(ledger, this);
            if (aim) bombs.targets(targets);
        }

        void blast() {
            bombs.blast(0, TOP, 0, DEPTH, RADIUS, OVER, HYDRO, Column.Air.STANDARD, SCALE, settings);
        }

        /** Steps until every blast has landed and been aimed. */
        void settle() {
            for (int i = 0; i < 1000 && (bombs.busy() || bombs.aiming()); i++) {
                clock += 1;
                bombs.step(clock, StepBudget.unlimited());
                bombs.drainHits(hits::add);
            }
            assertFalse(bombs.busy() || bombs.aiming(), "settled");
        }

        @Override
        public double surfaceY(int x, int z) {
            return TOP;
        }

        @Override
        public double waterBlocks(int x, int z) {
            return 0;
        }

        @Override
        public boolean splash(long uid, String vent, int x, int z, double volumeM3, Magma magma) {
            return false;
        }

        @Override
        public double clockS() {
            return clock;
        }
    }

    /** λ of one blast at a roof column, from its pattern: Σ_s kg · share / m_s · A / column area. */
    static double lambda(BombField.Pattern p, double kg, int dx, int dz, double areaM2) {
        int e = p.entry(dx, dz);
        if (e < 0) return 0;
        double sum = 0;
        for (int s = 0; s < BombField.SIZES; s++) {
            if (!(p.speeds[s] > 0)) continue;
            sum += kg * p.hitShare.get(e * BombField.SIZES + s) / BombImpact.mass(p.sizes[s], p.key.density()) * areaM2 / SCALE.columnAreaM2();
        }
        return sum;
    }

    @Test
    void expectedHitsOverManyBlastsAreLambdaTimesTheirNumber() {
        Rig rig = new Rig(true);
        // roofs on a line out from the crater, in its blocks of 10 m
        int[] xs = {5, 7, 9, 12, 16};
        for (int x : xs) rig.targets.roof(x, 0, TOP - 1, BombImpact.Cladding.GLASS, false);
        int n = 40;
        rig.blast();
        // the first blast's pattern, before its vent is done and goes
        BombField.Pattern pattern = null;
        for (int i = 0; i < 1000 && pattern == null; i++) {
            rig.clock += 1;
            rig.bombs.step(rig.clock, StepBudget.unlimited());
            pattern = rig.bombs.blastPattern();
        }
        assertTrue(pattern != null, "a pattern");
        for (int i = 1; i < n; i++) rig.blast();
        rig.settle();
        double kg = rig.bombs.blastKg / n, expected = 0;
        for (int x : xs) expected += n * lambda(pattern, kg, x, 0, 1);
        assertTrue(expected > 1, "the roofs owe hits: " + expected);
        assertEquals(expected, rig.bombs.hitsOwedTotal, 1e-9 * expected, "owed = Σ λ");
        assertEquals(expected, rig.bombs.hitsFired + rig.bombs.owedHitsLeft(), 1e-9 * expected, "fired + still owed = owed");
        assertTrue(rig.bombs.hitsFired > expected - xs.length * BombField.SIZES, "whole hits fired: " + rig.bombs.hitsFired + " of " + expected);
        int drained = 0;
        for (BombHit h : rig.hits) drained += h.hits();
        assertEquals(rig.bombs.hitsFired, drained, "every fired hit reached the host");
    }

    @Test
    void aCappedDrainKeepsTheRestForLaterAndLosesNothing() {
        Rig capped = new Rig(true), free = new Rig(true);
        for (Rig r : new Rig[] {capped, free}) {
            for (int x = -20; x <= 20; x += 2) for (int z = -20; z <= 20; z += 2) r.targets.roof(x, z, TOP - 1, BombImpact.Cladding.TILE, true);
            for (int i = 0; i < 10; i++) r.blast();
        }
        int most = 0;
        for (int i = 0; i < 20_000 && (capped.bombs.busy() || capped.bombs.aiming() || capped.bombs.hitsWaiting() > 0); i++) {
            capped.clock += 1;
            capped.bombs.step(capped.clock, StepBudget.unlimited());
            int before = capped.hits.size();
            capped.bombs.drainHits(capped.hits::add, 3);
            most = Math.max(most, capped.hits.size() - before);
        }
        free.settle();
        assertTrue(most <= 3, most + " hits handed over in one call");
        assertEquals(0, capped.bombs.hitsWaiting(), "all handed over in the end");
        double owed = capped.bombs.hitsOwedTotal;
        assertEquals(free.bombs.hitsOwedTotal, owed, 1e-9 * owed, "the same hits owed");
        assertEquals(owed, capped.bombs.hitsFired + capped.bombs.owedHitsLeft(), 1e-9 * owed, "fired + still owed = owed");
        int drained = 0;
        for (BombHit h : capped.hits) drained += h.hits();
        assertEquals(capped.bombs.hitsFired, drained, "every fired hit reached the host");
    }

    @Test
    void aPassCopiesOnlyTheRoofsInReach() {
        BombTargets t = new BombTargets();
        t.roof(3, 5, 70, BombImpact.Cladding.GLASS, false);
        t.roof(40, 5, 70, BombImpact.Cladding.GLASS, false);
        t.roof(1000, 1000, 70, BombImpact.Cladding.GLASS, false);
        BombTargets.View view = new BombTargets.View();
        t.copy(view, new int[] {0, 0, 2, 0}, 1);
        assertEquals(2, view.roofs, "the chunks 0 to 2 along x: two roofs");
        assertEquals(3, view.rx[0]);
        assertEquals(40, view.rx[1]);
        t.chunkUnloaded(0, 0);
        t.copy(view, new int[] {0, 0, 2, 0}, 1);
        assertEquals(1, view.roofs, "the unloaded chunk's roof is gone, the others stay");
        assertEquals(2, t.roofCount());
    }

    /** Products P27a: the punishing layer's eligibility goes with each player into a pass's copy, the roofs keep their order. */
    @Test
    void aPassCopiesWhichPlayersAreEligible() {
        BombTargets t = new BombTargets();
        t.roof(40, 5, 70, BombImpact.Cladding.GLASS, false);
        t.roof(3, 5, 70, BombImpact.Cladding.GLASS, false);
        t.roof(3, 4, 70, BombImpact.Cladding.GLASS, false);
        UUID a = new UUID(0, 1), b = new UUID(0, 2), c = new UUID(0, 3);
        t.players(3, new UUID[] {a, b, c, new UUID(0, 4)}, new double[] {1, 2, 3, 4}, new double[] {70, 70, 70, 70},
                new double[] {5, 6, 7, 8}, new boolean[] {false, true, false, false}, new boolean[] {true, true, false, true});
        BombTargets.View view = new BombTargets.View();
        t.copy(view, new int[] {0, 0, 2, 0}, 1);
        assertEquals(3, view.roofs);
        assertEquals(3, view.rx[0]);
        assertEquals(4, view.rz[0], "column order within the chunk");
        assertEquals(5, view.rz[1]);
        assertEquals(40, view.rx[2], "chunk order");
        assertEquals(3, view.players, "only the n reported");
        assertEquals(a, view.ids[0]);
        assertEquals(c, view.ids[2]);
        assertTrue(view.eligible[0], "eligible in the open");
        assertTrue(view.eligible[1] && view.sheltered[1], "eligible under a roof: the flag stays apart from the shelter");
        assertTrue(!view.eligible[2], "not eligible");
        assertEquals(3, view.eligible.length, "a copy of the n reported, not the host's buffer");
    }

    @Test
    void hitsNeverChangeTheDeposit() {
        Rig aimed = new Rig(true), blind = new Rig(false);
        for (int x = -20; x <= 20; x += 2) for (int z = -20; z <= 20; z += 2) aimed.targets.roof(x, z, TOP - 1, BombImpact.Cladding.TILE, true);
        aimed.targets.players(1, new UUID[] {new UUID(0, 1)}, new double[] {12.5}, new double[] {TOP}, new double[] {0.5}, new boolean[] {false},
                new boolean[] {false});
        for (Rig r : new Rig[] {aimed, blind}) {
            for (int i = 0; i < 3; i++) r.blast();
            r.settle();
        }
        assertTrue(aimed.bombs.hitsFired > 0, "something was hit");
        assertEquals(blind.bombs.depositedKg, aimed.bombs.depositedKg, "the same mass landed");
        assertEquals(blind.ledger.bookedM, aimed.ledger.bookedM, "the same deposit, bit for bit");
        for (int x = -40; x <= 40; x++) {
            for (int z = -40; z <= 40; z++) {
                var a = aimed.ledger.stored(x, TOP - 1, z);
                var b = blind.ledger.stored(x, TOP - 1, z);
                assertEquals(b == null, a == null, "column " + x + " " + z);
                if (a != null) assertEquals(b.residualM, a.residualM, "column " + x + " " + z);
            }
        }
        assertEquals(blind.bombs.launchedKg, blind.bombs.depositedKg + blind.bombs.airborneKg() + blind.bombs.splashedKg, 1e-9 * blind.bombs.launchedKg);
    }

    @Test
    void twoRunsFireTheSameHits() {
        Rig a = new Rig(true), b = new Rig(true);
        for (Rig r : new Rig[] {a, b}) {
            for (int x = -12; x <= 12; x += 3) r.targets.roof(x, 4, TOP - 1, BombImpact.Cladding.SHEET, false);
            for (int i = 0; i < 5; i++) r.blast();
            r.settle();
        }
        assertEquals(a.hits, b.hits, "the same hits, in the same order");
    }

    @Test
    void aSmallerHitAreaIsHitLessInProportion() {
        Rig apparent = new Rig(true), world = new Rig(true);
        world.settings.set(Settings.BOMBS_APPARENT_HIT_AREA, 0);
        for (Rig r : new Rig[] {apparent, world}) {
            r.targets.roof(8, 0, TOP - 1, BombImpact.Cladding.CONCRETE, false);
            r.blast();
            r.settle();
        }
        double ratio = world.bombs.hitsOwedTotal / apparent.bombs.hitsOwedTotal;
        assertEquals(SCALE.columnAreaM2(), ratio, 1e-9 * ratio, "a block's face at the world's scale against 1 m²");
    }

    @Test
    void sheltredPlayersAreNotHitAndThoseInTheOpenAre() {
        Rig rig = new Rig(true);
        UUID open = new UUID(0, 1), under = new UUID(0, 2);
        rig.targets.players(2, new UUID[] {open, under}, new double[] {12.5, 12.5}, new double[] {TOP, TOP}, new double[] {0.5, 0.5},
                new boolean[] {false, true}, new boolean[] {false, false});
        for (int i = 0; i < 20; i++) rig.blast();
        rig.settle();
        double damage = 0;
        for (BombHit h : rig.hits) {
            assertEquals(open, h.player(), "only the player in the open");
            assertTrue(h.damageHp() > 0, "a hit hurts");
            damage += h.damageHp();
        }
        assertTrue(rig.bombs.playerHits > 0, "hit: owed " + rig.bombs.hitsOwedTotal);
        assertTrue(damage > 0);
    }
}
