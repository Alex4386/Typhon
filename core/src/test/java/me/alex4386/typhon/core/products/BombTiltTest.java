package me.alex4386.typhon.core.products;

import static me.alex4386.typhon.core.products.BombHitsTest.SCALE;
import static me.alex4386.typhon.core.products.BombHitsTest.TOP;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.products.BombHitsTest.Rig;
import me.alex4386.typhon.core.settings.Settings;
import org.junit.jupiter.api.Test;

import java.util.UUID;

/**
 * The punishing layer's bomb tilt (products P27b, gameplay, not physics): an eligible player in the open owes
 * λ·(1 + k) / E[w] and every other target λ / E[w], E[w] = 1 + k·P_S per launch and size. Off or at k = 0 the
 * event tier runs bit for bit as without it; the deposit never moves.
 */
class BombTiltTest {
    static final UUID OPEN = new UUID(0, 1), UNDER = new UUID(0, 2), IDLE = new UUID(0, 3), FAR = new UUID(0, 4);
    static final int BLASTS = 20;
    /** The roof the tests watch, and where the players stand. */
    static final int ROOF_X = 8, PLAYER_X = 12;

    /** A rig with the layer on at odds k, or off (k NaN). */
    static Rig rig(double k) {
        Rig rig = new Rig(true);
        if (k == k) {
            rig.settings.set(Settings.PUNISHING_ENABLED, 1);
            rig.settings.set(Settings.PUNISHING_BOMBS_PLAYER_ODDS, k);
        }
        return rig;
    }

    /** A roof, and the players: eligible in the open, eligible under a roof, not eligible in the open, eligible far beyond any bomb. */
    static void aim(Rig rig) {
        rig.targets.roof(ROOF_X, 0, TOP - 1, BombImpact.Cladding.TILE, true);
        rig.targets.players(4, new UUID[] {OPEN, UNDER, IDLE, FAR}, new double[] {PLAYER_X + .5, PLAYER_X + .5, -PLAYER_X + .5, 3000.5},
                new double[] {TOP, TOP, TOP, TOP}, new double[] {.5, .5, .5, .5}, new boolean[] {false, true, false, false},
                new boolean[] {true, true, false, true});
    }

    /** Throws {@link #BLASTS} blasts and lets them land; returns the first blast's pattern. */
    static BombField.Pattern run(Rig rig) {
        aim(rig);
        rig.blast();
        BombField.Pattern pattern = null;
        for (int i = 0; i < 1000 && pattern == null; i++) {
            rig.clock += 1;
            rig.bombs.step(rig.clock, StepBudget.unlimited());
            pattern = rig.bombs.blastPattern();
        }
        assertTrue(pattern != null, "a pattern");
        for (int i = 1; i < BLASTS; i++) rig.blast();
        rig.settle();
        return pattern;
    }

    /** Per size, the share of one blast's clasts that land on the eligible player in the open: P_S of the tilt. */
    static double[] shareOnPlayer(BombField.Pattern p) {
        double[] sizes = p.sizeShares(StepBudget.unlimited()), out = new double[BombField.SIZES];
        int e = p.entry(PLAYER_X, 0);
        if (e < 0) return out;
        for (int s = 0; s < BombField.SIZES; s++) {
            int h = e * BombField.SIZES + s;
            if (!(p.speeds[s] > 0) || !(sizes[s] > 0)) continue;
            out[s] = p.hitShare.get(h) * BombImpact.playerAreaM2(p.hitSin.get(h), true, SCALE.metresPerBlock()) / SCALE.columnAreaM2() / sizes[s];
        }
        return out;
    }

    /** Per size, a target's natural λ of one blast at (dx, 0), for a target of that area (null: a player's). */
    static double[] lambdas(BombField.Pattern p, double kg, int dx, boolean roof) {
        double[] out = new double[BombField.SIZES];
        int e = p.entry(dx, 0);
        if (e < 0) return out;
        for (int s = 0; s < BombField.SIZES; s++) {
            int h = e * BombField.SIZES + s;
            if (!(p.speeds[s] > 0)) continue;
            double area = roof ? BombImpact.roofAreaM2(true, SCALE.metresPerBlock()) : BombImpact.playerAreaM2(p.hitSin.get(h), true, SCALE.metresPerBlock());
            out[s] = kg * p.hitShare.get(h) / BombImpact.mass(p.sizes[s], p.key.density()) * area / SCALE.columnAreaM2();
        }
        return out;
    }

    @Test
    void atZeroOddsAndWithTheGateOffTheTierRunsAsWithoutTheLayer() {
        Rig off = rig(Double.NaN), zero = rig(0);
        run(off);
        run(zero);
        assertTrue(off.bombs.playerHits > 0 && off.bombs.hitsFired > 0, "something was hit");
        assertEquals(off.hits, zero.hits, "the same hits, in the same order");
        assertEquals(off.bombs.hitsOwedTotal, zero.bombs.hitsOwedTotal, "owed, bit for bit");
        assertEquals(off.bombs.owedHitsLeft(), zero.bombs.owedHitsLeft(), "left, bit for bit");
        assertEquals(off.ledger.bookedM, zero.ledger.bookedM, "the same deposit, bit for bit");
        assertEquals(0, zero.bombs.hitsTiltedExtra);
    }

    @Test
    void anEligiblePlayerInTheOpenOwesBetweenTheBoundsAndExactlyTheTiltedRate() {
        double k = 3;
        Rig off = rig(Double.NaN), on = rig(k);
        BombField.Pattern p = run(off);
        run(on);
        double natural = off.bombs.playerOwedTotal(OPEN), tilted = on.bombs.playerOwedTotal(OPEN);
        assertTrue(natural > 0, "the player stands where bombs land");
        double[] ps = shareOnPlayer(p), lambda = lambdas(p, off.bombs.blastKg / BLASTS, PLAYER_X, false);
        double expected = 0, most = 0;
        for (int s = 0; s < BombField.SIZES; s++) {
            expected += BLASTS * lambda[s] * (1 + k) / (1 + k * ps[s]);
            most = Math.max(most, ps[s]);
        }
        assertEquals(expected, tilted, 1e-9 * expected, "λ·(1 + k) / (1 + k·P_S), per size");
        assertTrue(tilted <= (1 + k) * natural, tilted + " at most (1 + k) times " + natural);
        assertTrue(tilted >= (1 + k) / (1 + k * most) * natural * (1 - 1e-12), tilted + " at least (1 + k) / (1 + k·P_S) times " + natural);
        assertEquals(on.bombs.hitsOwedTotal - off.bombs.hitsOwedTotal, on.bombs.hitsTiltedExtra, 1e-9 * on.bombs.hitsOwedTotal,
                "the books: owed minus the natural rate");
        assertTrue(on.bombs.hitsTiltedExtra > 0);
    }

    @Test
    void aPlayerBeyondThePatternIsNeverHitAtAnyOdds() {
        Rig on = rig(3);
        run(on);
        assertEquals(0, on.bombs.playerOwedTotal(FAR), "nothing lands there: no tilt brings it");
        for (BombHit h : on.hits) assertTrue(!FAR.equals(h.player()), "not hit");
    }

    @Test
    void shelteredAndIneligiblePlayersAndRoofsOweAtMostTheNaturalRate() {
        double k = 3;
        Rig off = rig(Double.NaN), on = rig(k);
        BombField.Pattern p = run(off);
        run(on);
        assertEquals(0, on.bombs.playerOwedTotal(UNDER), "sheltered: the roof over them takes the hits");
        for (BombHit h : on.hits) assertTrue(!UNDER.equals(h.player()), "the sheltered player is not hit");
        double[] ps = shareOnPlayer(p);
        double most = 0;
        for (double v : ps) most = Math.max(most, v);
        // the player not eligible stands at -x: the blast is round, so as much lands there
        double idle = on.bombs.playerOwedTotal(IDLE), idleNatural = off.bombs.playerOwedTotal(IDLE);
        assertTrue(idleNatural > 0);
        assertTrue(idle <= idleNatural && idle >= idleNatural / (1 + k * most) * (1 - 1e-12), idle + " of " + idleNatural);
        double kg = off.bombs.blastKg / BLASTS, roofExpected = 0;
        double[] roof = lambdas(p, kg, ROOF_X, true);
        for (int s = 0; s < BombField.SIZES; s++) roofExpected += BLASTS * roof[s] / (1 + k * ps[s]);
        double roofOn = on.bombs.roofOwedTotal(ROOF_X, 0), roofOff = off.bombs.roofOwedTotal(ROOF_X, 0);
        assertTrue(roofOff > 0);
        assertEquals(roofExpected, roofOn, 1e-9 * roofExpected, "a roof owes λ / E[w]");
        assertTrue(roofOn <= roofOff && roofOn >= roofOff / (1 + k * most) * (1 - 1e-12), roofOn + " of " + roofOff);
    }

    @Test
    void theTiltNeverMovesTheDepositAndReplaysTheSame() {
        Rig off = rig(Double.NaN), a = rig(3), b = rig(3);
        run(off);
        run(a);
        run(b);
        assertEquals(a.hits, b.hits, "the same hits from the same state");
        assertEquals(off.bombs.depositedKg, a.bombs.depositedKg, "the same mass landed");
        assertEquals(off.bombs.launchedKg, a.bombs.launchedKg, "the same mass thrown");
        assertEquals(off.ledger.bookedM, a.ledger.bookedM, "the same deposit, bit for bit");
        for (int x = -40; x <= 40; x++) {
            for (int z = -40; z <= 40; z++) {
                var p = off.ledger.stored(x, TOP - 1, z);
                var q = a.ledger.stored(x, TOP - 1, z);
                assertEquals(p == null, q == null, "column " + x + " " + z);
                if (p != null) assertEquals(p.residualM, q.residualM, "column " + x + " " + z);
            }
        }
    }
}
