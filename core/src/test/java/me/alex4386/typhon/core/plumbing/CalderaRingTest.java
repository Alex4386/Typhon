package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.field.CellGrid;
import me.alex4386.typhon.core.field.CrustColumn;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.stress.Failure;
import me.alex4386.typhon.core.stress.Seismicity;
import me.alex4386.typhon.core.stress.StressCells;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The ring fault over a body, traced from what the stress cascade broke (products plan P21.1). The
 * cascade is the S8 one with nothing added; these tests read its failures back as a ring and hold
 * them against the analogue models of Roche, Druitt &amp; Merle (2000) and the piston force balance
 * of Roche &amp; Druitt (2001, as Stix &amp; Kobayashi 2008 give it).
 */
class CalderaRingTest {
    static final GeoScale SCALE = new GeoScale(10, 40, 63, 1);
    static final CellGrid GRID = new CellGrid(SCALE, CellGrid.shiftFor(SCALE));
    static final CrustColumn ROCK = CrustColumn.uniform(0, BlockKind.ROCK);
    static final double FRICTION = 0.6;

    static Seismicity seismicity(StressCells cells) {
        return new Seismicity(cells, GRID, ROCK, (x, z) -> 0, -64, 0, 0, 3e9, 0.25, FRICTION, 0.5);
    }

    static List<Seismicity.Rupture> update(Seismicity s, Seismicity.Sphere body) {
        List<Seismicity.Rupture> out = new ArrayList<>();
        s.update(List.of(body), StepBudget.unlimited(), out::add);
        return out;
    }

    /** The ring over a body as one trace finds it, in steps of a small budget of units (it goes on where it stopped). */
    static Caldera trace(StressCells cells, Seismicity.Sphere s) {
        Caldera c = new Caldera((int) s.id());
        Caldera.Trace t = new Caldera.Trace(cells, GRID.shift, SCALE, (x, z) -> 0, s.x(), s.z(), s.elevationM(), s.radiusM(), 0);
        int steps = 0;
        while (!t.step(StepBudget.ofUnits(5000))) steps++;
        assertTrue(steps < 100_000);
        c.take(t);
        return c;
    }

    /**
     * A body 800 m down (centre) and 600 m in radius, drawn 20 MPa under its lithostatic pressure (about
     * what its 21 MPa allows): the cascade breaks a closed ring from the body to the ground, and it dips
     * outward, narrowing upward. Roche, Druitt &amp; Merle (2000): reverse ring faults dipping outward at
     * about 73° in their mechanical model. The same body inflating breaks no ring: its roof breaks on
     * inward planes and in tension.
     */
    @Test
    void aWithdrawingBodyBreaksAClosedOutwardRingAndAnInflatingOneNone() {
        StressCells cells = new StressCells(null);
        Seismicity.Sphere withdrawing = new Seismicity.Sphere(1, 0, -800, 0, 600, -20e6);
        update(seismicity(cells), withdrawing);
        Caldera c = trace(cells, withdrawing);
        assertEquals(Caldera.Shape.RING, c.shape(), c.linkedSectors() + " of " + c.sectors() + " sectors");
        assertTrue(c.sectors() >= 8, "the ring is resolved: " + c.sectors() + " sectors");
        assertTrue(c.surfaceRadiusM() < c.roofRadiusM(), "narrower at the ground (" + c.surfaceRadiusM() + " m) than at the body ("
                + c.roofRadiusM() + " m)");
        assertTrue(c.surfaceM() > -2 * SCALE.undergroundMetresPerBlock(), "it reaches the ground: " + c.surfaceM());
        double dip = Math.toDegrees(c.dipRad());
        assertTrue(dip > 60 && dip < 85, "dips outward, steeply: " + dip + "°");

        StressCells inflated = new StressCells(null);
        Seismicity.Sphere inflating = new Seismicity.Sphere(1, 0, -800, 0, 600, 20e6);
        assertTrue(update(seismicity(inflated), inflating).size() > 100, "the inflating roof breaks too");
        assertEquals(Caldera.Shape.NONE, trace(inflated, inflating).shape());
    }

    /**
     * A body whose roof is twice as thick as it is wide (radius 150 m, top 600 m down: R = 2) drawn
     * nearly to its lithostatic pressure: the roof breaks on steep reverse faults right over the body
     * (and on a few flat planes; its sides break on normal faults), which do not reach the ground, so no ring links and the roof stopes
     * instead (Roche, Druitt &amp; Merle 2000, R of 2 and 4.5). No rule about R is in the code: the
     * cascade decides.
     */
    @Test
    void aThickRoofBreaksOnReverseFaultsThatDoNotLink() {
        StressCells cells = new StressCells(null);
        double centre = -750, radius = 150;
        Seismicity.Sphere body = new Seismicity.Sphere(1, 0, centre, 0, radius, -0.9 * ROCK.pressurePa(centre));
        List<Seismicity.Rupture> all = update(seismicity(cells), body);
        int roof = 0, reverse = 0;
        double highest = Double.NEGATIVE_INFINITY;
        for (Seismicity.Rupture r : all) {
            highest = Math.max(highest, r.elevationM());
            // the roof's steep planes (over the upper half of the body), where a ring fault would start
            if (r.mode() != Failure.Mode.SHEAR || r.elevationM() < centre + radius / 2 || r.dipRad() < Math.PI / 4) continue;
            roof++;
            if (Math.sin(r.rakeRad()) > 0) reverse++;
        }
        assertTrue(roof > 5, "the roof breaks: " + roof);
        assertTrue(reverse > 0.9 * roof, "on reverse faults: " + reverse + " of " + roof);
        assertTrue(highest < centre + radius + 100, "they stay next to the body: the highest at " + highest + " m");
        assertEquals(Caldera.Shape.NONE, trace(cells, body).shape());
    }

    /**
     * The underpressure at which the ring links, against the piston force balance of Roche &amp; Druitt
     * (2001), ΔP = 4 R τc with R = H / D and τc = τ0 + μ k ρ g H / 2 (μ 0.6, k 0.6; quoted by Stix &amp;
     * Kobayashi 2008, the primary paper is closed). H and D are the piston's as the ring was traced:
     * from where it leaves the body to the ground, and twice its radius there. Drawn down 0.5 MPa at a
     * time, the body's ring links within a factor of 2 of it. A deeper body, whose 4 R τc is more than
     * its lithostatic pressure (the most it can be drawn down), links none.
     */
    @Test
    void theRingLinksNearThePistonsForceBalance() {
        StressCells cells = new StressCells(null);
        Seismicity s = seismicity(cells);
        double linkedPa = Double.NaN;
        Caldera ring = null;
        for (double p = -0.5e6; p >= -0.99 * ROCK.pressurePa(-800); p -= 0.5e6) {
            Seismicity.Sphere body = new Seismicity.Sphere(1, 0, -800, 0, 600, p);
            update(s, body);
            Caldera c = trace(cells, body);
            if (c.shape() == Caldera.Shape.NONE) continue;
            linkedPa = -p;
            ring = c;
            break;
        }
        assertNotNull(ring, "a ring links before the body is drawn to its lithostatic pressure");
        double h = 0 - ring.roofM(), d = 2 * ring.roofRadiusM();
        double balance = 4 * (h / d) * tauC(h);
        System.out.printf("linked at %.3g MPa; H %.0f m, D %.0f m, R %.2f, 4 R tau_c %.3g MPa; %s, %d of %d sectors%n", linkedPa / 1e6, h, d, h / d,
                balance / 1e6, ring.shape(), ring.linkedSectors(), ring.sectors());
        assertTrue(linkedPa > balance / 2 && linkedPa < 2 * balance, "linked at " + linkedPa + " Pa, the force balance gives " + balance + " Pa");

        // 1200 m down: a piston from the body's middle to the ground needs more than the lithostatic pressure there
        double deep = 1200, r = 600;
        assertTrue(4 * (deep / (2 * r)) * tauC(deep) > ROCK.pressurePa(-deep));
        StressCells deeper = new StressCells(null);
        Seismicity sd = seismicity(deeper);
        Seismicity.Sphere body = null;
        for (double p = -0.5e6; p >= -0.99 * ROCK.pressurePa(-deep); p -= 0.5e6) update(sd, body = new Seismicity.Sphere(1, 0, -deep, 0, r, p));
        assertEquals(Caldera.Shape.NONE, trace(deeper, body).shape());
    }

    /** τc = τ0 + μ k ρ g H / 2 of a roof H thick (Roche &amp; Druitt 2001 via Stix &amp; Kobayashi 2008), τ0 the rock mass's cohesion. */
    private static double tauC(double h) {
        return ROCK.cohesionPa(-h / 2) + FRICTION * 0.6 * ROCK.densityAt(-h / 2) * 9.81 * h / 2;
    }

    /** The same cascade gives the same ring, bit for bit, whatever budget the trace had; and it reads back from its JSON as it was. */
    @Test
    void theRingIsTheSameEveryTimeAndReadsBack() throws Exception {
        String[] json = new String[2];
        for (int run = 0; run < 2; run++) {
            StressCells cells = new StressCells(null);
            Seismicity.Sphere body = new Seismicity.Sphere(1, 0, -800, 0, 600, -20e6);
            update(seismicity(cells), body);
            Caldera c;
            if (run == 0) {
                c = trace(cells, body);
            } else {
                c = new Caldera(1);
                Caldera.Trace t = new Caldera.Trace(cells, GRID.shift, SCALE, (x, z) -> 0, 0, 0, -800, 600, 0);
                assertTrue(t.step(StepBudget.unlimited()));
                c.take(t);
            }
            json[run] = c.toJson().toString();
        }
        assertEquals(json[0], json[1]);
        Caldera back = Caldera.fromJson(com.google.gson.JsonParser.parseString(json[0]).getAsJsonObject());
        assertEquals(json[0], back.toJson().toString());
        assertEquals(Caldera.Shape.RING, back.shape());
    }

    /**
     * In the plumbing: a body of 1e8 m³ 300 m down, held at 0.9 of its lithostatic pressure under it.
     * The cascade breaks its roof, and the failures in its reach have the plumbing trace the ring
     * (an arc of it here: where the sill's intrusion lifted the inside first, no path links). The ring is saved with the plumbing and read back as it was. Its block does
     * not drop: the hold fixes the pressure a drop would raise.
     */
    @Test
    void thePlumbingTracesTheRingItsCascadeBroke() throws Exception {
        PlumbingRig rig = new PlumbingRig().crust(-1500).observe(80);
        Plumbing p = rig.plumbing;
        p.intrude(Plumbing.Intrusion.SILL, 1e8, 400);
        for (int i = 0; i < 400 && p.reservoirs().isEmpty(); i++) rig.tick(60);
        assertEquals(1, p.reservoirs().size(), "the sill became a body");
        Reservoir r = p.reservoirs().get(0);
        Caldera before = p.caldera(r.id);
        assertTrue(before == null || before.shape() == Caldera.Shape.NONE, "the sill's intrusion links no ring");
        assertTrue(p.holdPressure(r.id, -0.9 * r.lithostaticPa));
        for (int i = 0; i < 5; i++) rig.tick(60);
        Caldera c = p.caldera(r.id);
        assertNotNull(c, "the cascade broke rock in its reach");
        // the slips of the sill's own intrusion lifted the inside on part of the circle: an arc links there, not a closed ring
        assertTrue(c.shape() != Caldera.Shape.NONE, "a ring or an arc links");
        System.out.printf("plumbing: %s, %d of %d sectors, %.0f m at the ground, %.0f m at the body%n", c.shape(), c.linkedSectors(), c.sectors(),
                c.surfaceRadiusM(), c.roofRadiusM());
        String ring = c.toJson().toString();
        p.load(p.toJson());
        assertEquals(ring, p.caldera(r.id).toJson().toString(), "read back as it was");
        List<PlumbingEvent> drained = new ArrayList<>();
        p.drainEvents(drained::add);
        assertTrue(drained.stream().noneMatch(PlumbingEvent.CalderaSlip.class::isInstance), "no collapse fires: a held body keeps its block");
    }
}
