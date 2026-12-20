package me.alex4386.typhon.core.plumbing;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The events a host drains, the quake rate, and where a dike's blade lies along its strike. */
class PlumbingEventsTest {
    /** A swarm of rock failures fills the queue: the oldest quakes go, not the collapse or the end of a sprint. */
    @Test
    void quakesDoNotPushOutWhatMattersMore() {
        Plumbing p = new PlumbingRig().plumbing;
        p.event(new PlumbingEvent.CalderaSlip(3, 0, 0, 1000, 1000, 1, 3, 3e6, 1e7, 6));
        for (int i = 0; i < 400; i++) p.event(new PlumbingEvent.Quake(new SeismicEvent(i, 0, 0, 1)));
        p.event(new PlumbingEvent.SprintEnded(10, false));
        for (int i = 0; i < 400; i++) p.event(new PlumbingEvent.Quake(new SeismicEvent(1000 + i, 0, 0, 1)));
        List<PlumbingEvent> drained = new ArrayList<>();
        p.drainEvents(drained::add);
        assertEquals(256, drained.size());
        assertTrue(drained.get(0) instanceof PlumbingEvent.CalderaSlip);
        assertTrue(drained.get(1) instanceof PlumbingEvent.SprintEnded);
        // the newest quakes are kept
        PlumbingEvent last = drained.get(drained.size() - 1);
        assertTrue(last instanceof PlumbingEvent.Quake q && q.event().x() == 1399);
    }

    /** A hydrothermal explosion reaches the host with its crater and the apron it throws, as the ground worked them out. */
    @Test
    void aHydrothermalExplosionCarriesItsRim() {
        PlumbingRig rig = new PlumbingRig();
        var blast = new me.alex4386.typhon.core.water.Groundwater.Explosion(0, PlumbingRig.VENT_Y, 0, 20, 30, 3.3, 2e6);
        rig.world.explosion(blast);
        List<PlumbingEvent> drained = new ArrayList<>();
        rig.plumbing.drainEvents(drained::add);
        PlumbingEvent.HydrothermalExplosion e = drained.stream().filter(PlumbingEvent.HydrothermalExplosion.class::isInstance)
                .map(PlumbingEvent.HydrothermalExplosion.class::cast).findFirst().orElseThrow();
        assertEquals(new PlumbingEvent.HydrothermalExplosion(0, PlumbingRig.VENT_Y, 0, 20, 30, 3.3, 2e6), e);
        assertEquals(blast.rimM(), e.rimM());
    }

    /** A dike that grew sideways: its middle (its dam, its stress, its ground) is the middle of its cells. */
    @Test
    void theMiddleOfALateralDikeIsTheMiddleOfItsCells() {
        PlumbingRig rig = new PlumbingRig();
        Dike d = new Dike(1, Plumbing.defaultSupply());
        d.baseX = d.tipX = 0.5;
        d.baseZ = d.tipZ = 0.5;
        d.baseM = -2000;
        d.tipM = -1000;
        d.strikeRad = 0.3;
        d.breadthM = 500;
        d.lateralM = 4000;
        double block = PlumbingRig.SCALE.horizontalMetresPerBlock();
        double[] sum = new double[3];
        d.forEachCell(rig.domain, (x, y, z, share) -> {
            sum[0] += (x + 0.5) * share;
            sum[1] += (z + 0.5) * share;
            sum[2] += share;
        });
        assertEquals(d.middleX(block), sum[0] / sum[2], 1.0);
        assertEquals(d.middleZ(block), sum[1] / sum[2], 1.0);
        // 2 km along the strike from the base, not on it
        assertEquals(2000 / block, Math.hypot(d.middleX(block) - 0.5, d.middleZ(block) - 0.5), 1e-9);
    }

    /** The same rock read again is the same crust: the stress field is not made again for it. */
    @Test
    void aCrustReadAgainEqualsTheOneBefore() {
        me.alex4386.typhon.core.field.CrustColumn a = new me.alex4386.typhon.core.field.CrustColumn(new double[] {10, -500},
                new me.alex4386.typhon.core.platform.BlockKind[] {me.alex4386.typhon.core.platform.BlockKind.ROCK, me.alex4386.typhon.core.platform.BlockKind.DENSE_ROCK});
        me.alex4386.typhon.core.field.CrustColumn b = new me.alex4386.typhon.core.field.CrustColumn(new double[] {10, -500},
                new me.alex4386.typhon.core.platform.BlockKind[] {me.alex4386.typhon.core.platform.BlockKind.ROCK, me.alex4386.typhon.core.platform.BlockKind.DENSE_ROCK});
        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
        assertTrue(!a.equals(me.alex4386.typhon.core.field.CrustColumn.uniform(10, me.alex4386.typhon.core.platform.BlockKind.ROCK)));
    }

    /** Steady failures give the same day rate whether the steps are minutes or a sprint's months. */
    @Test
    void theRateDoesNotDependOnTheStep() {
        double perDay = 3;
        for (double dt : new double[] {60, 3600, 86400, 1e6, 1e7}) {
            double rate = 0;
            for (double t = 0; t < 4e7; t += dt) rate = Plumbing.dayRate(rate, perDay * dt / 86400, dt);
            assertEquals(perDay, rate, 1e-6 * perDay, "steps of " + dt + " s");
        }
    }
}
