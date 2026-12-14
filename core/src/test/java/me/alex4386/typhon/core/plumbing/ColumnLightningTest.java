package me.alex4386.typhon.core.plumbing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.geo.WorldEffect;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.physics.EruptionClassifier.Style;
import me.alex4386.typhon.core.products.Lightning;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.Map;

/** The plumbing feeds the lightning from the columns it solves: a Plinian column storms, a Hawaiian fountain does not. */
class ColumnLightningTest {
    private static Map<WorldEffect, Double> erupt(Style style, double hours) {
        PlumbingRig rig = new PlumbingRig().crust(-1500).observe(40);
        Plumbing p = rig.plumbing;
        Lightning lightning = new Lightning();
        rig.world.columns(lightning);
        p.mode(ControlMode.GUIDED);
        Plumbing.GuidedStart start = p.startGuided("main", 0, PlumbingRig.VENT_Y, 0, style, null, Double.NaN, hours * 3600,
                Plumbing.defaultSupply());
        assertNotNull(start.conduit(), style + " is feasible here: " + start.solution());
        Map<WorldEffect, Double> seen = new EnumMap<>(WorldEffect.class);
        double dt = 30, t = 0;
        for (int i = 0; i < hours * 3600 / dt; i++) {
            rig.tick(dt);
            t += dt;
            lightning.step(t, StepBudget.unlimited());
            lightning.drainEffects((kind, x, y, z, intensity) -> seen.merge(kind, (double) intensity, Double::sum));
        }
        return seen;
    }

    @Test
    void aPlinianColumnFlashesAndStrikes() {
        Map<WorldEffect, Double> seen = erupt(Style.PLINIAN, 1);
        assertTrue(seen.getOrDefault(WorldEffect.FLASH, 0.0) > 100, "flashes " + seen);
        assertTrue(seen.getOrDefault(WorldEffect.STRIKE, 0.0) >= 1, "strikes " + seen);
        assertTrue(seen.getOrDefault(WorldEffect.VENT_SPARKS, 0.0) > 0, "vent discharges " + seen);
    }

    @Test
    void aHawaiianFountainHardlyEverStrikes() {
        Map<WorldEffect, Double> seen = erupt(Style.HAWAIIAN, 1);
        assertEquals(0, seen.getOrDefault(WorldEffect.STRIKE, 0.0), "strikes " + seen);
    }
}
