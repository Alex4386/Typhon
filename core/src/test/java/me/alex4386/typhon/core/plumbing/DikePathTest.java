package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.stress.StressCells;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** S8 step 3 in the plumbing: a dike takes its plane from the stress field and leaves a line of failed cells. */
class DikePathTest {
    private static double lineAngle(double a, double b) {
        double d = Math.abs(Math.IEEEremainder(a - b, Math.PI));
        return Math.min(d, Math.PI - d);
    }

    /**
     * On flat ground, over the deep source's axis (where the source's hoop stress does not pick a
     * direction), a dike strikes along the site's azimuth and rises straight; each cell its tip enters
     * breaks open in its plane, a quake each.
     */
    @Test
    void aDikeOnFlatGroundStrikesAlongTheRegionalAzimuthAndLeavesALineOfFailedCells() {
        PlumbingRig rig = new PlumbingRig().crust(-1500).observe(40).dynamics(0.3, 1e9);
        Plumbing p = rig.plumbing;
        rig.settings.set(me.alex4386.typhon.core.settings.Settings.SPEED_PLUMBING, 20000.0);
        double azimuth = p.site.stressAzimuthRad;
        List<PlumbingEvent.Quake> quakes = new ArrayList<>();
        for (int i = 0; i < 100_000 && p.dikes().isEmpty(); i++) {
            rig.tick(1);
            p.drainEvents(e -> {
                if (e instanceof PlumbingEvent.Quake q) quakes.add(q);
            });
        }
        // it rose in the step it left the source
        Dike d = p.dikes().get(0);
        assertTrue(lineAngle(d.strikeRad, azimuth) < 1e-6, "strike " + d.strikeRad + ", azimuth " + azimuth);
        assertEquals(Math.PI / 2, d.dipRad, 1e-9);
        double startM = d.baseM, x = d.baseX, z = d.baseZ;
        assertTrue(d.tipM > startM + 1000, "it rose: " + (d.tipM - startM) + " m");
        assertEquals(x, d.tipX, 1e-6, "straight up");
        assertEquals(z, d.tipZ, 1e-6);
        // the cells over the start, up to the tip, broke open in the dike's plane
        int broken = 0;
        int y0 = (int) Math.floor(PlumbingRig.SCALE.yAtElevation(startM)) + 1, y1 = (int) Math.floor(PlumbingRig.SCALE.yAtElevation(d.tipM));
        int size = 1 << rig.domain.grid.shift, cx = Math.floorDiv((int) Math.floor(x), size) * size, cz = Math.floorDiv((int) Math.floor(z), size) * size;
        for (int y = y0; y <= y1; y++) {
            StressCells.Cell c = rig.world.stress.get(cx, y, cz);
            assertTrue(c != null && c.damage > 0, "broken at y " + y);
            assertTrue(Double.isNaN(c.rakeRad()), "opened, not slipped");
            assertTrue(lineAngle(c.strikeRad(), azimuth) < 2 * Math.PI / 256, "in the dike's plane");
            broken++;
        }
        long opened = quakes.stream().filter(q -> Double.isNaN(q.event().rakeRad()) && q.event().x() == cx + size / 2 && q.event().z() == cz + size / 2).count();
        // a quake for each; the host's queue keeps only the latest MAX_EVENTS quakes of a step, and with the rock
        // mass's strength the dike also breaks the shallow ground around it, so then the newest openings are checked
        if (quakes.size() < Plumbing.MAX_EVENTS) assertTrue(opened >= broken, "a quake for each: " + opened + " of " + broken);
        else assertTrue(opened > 0 && quakes.stream().anyMatch(q -> q.event().y() == y1 && q.event().x() == cx + size / 2 && q.event().z() == cz + size / 2),
                "the newest openings are queued: " + opened + " of " + broken);
    }
}
