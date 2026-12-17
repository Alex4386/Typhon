package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.VentOutput;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A fissure a dike opens: segments along its strike, focusing on the widest, then a crater; and a dead conduit is reported. */
class FissureTest {
    /** A feed at a fixed state: basalt, as a body that neither fills nor drains. */
    private static final class Fixed implements MagmaFeed {
        final Magma magma = Plumbing.defaultSupply();

        @Override public Magma magma() { return magma; }
        @Override public double overpressurePa() { return 1e7; }
        @Override public void overpressurePa(double pa) {}
        @Override public double capacityM3PerPa() { return 1; }
        @Override public double inflowM3PerS() { return 0; }
        @Override public double conduitLengthM() { return 3000; }
        @Override public double conduitRadiusM() { return 1; }
        @Override public double meanCrustDensityKgPerM3() { return 2700; }
        @Override public boolean open() { return true; }
        @Override public void withdraw(double m3, VentOutput out) {}
    }

    private static ConduitState fissure(double... widths) {
        ConduitState c = new ConduitState("f", 0, 63, 0, ConduitState.SOURCE, new Fixed(), new me.alex4386.typhon.core.physics.ConduitConfig());
        c.lengthM = 3000;
        c.strikeRad = 0;
        for (int i = 0; i < widths.length; i++) c.segments.add(new Segment(4 * i + 2, 0.5, 40, 300, widths[i]));
        c.fitRadius();
        return c;
    }

    @Test
    void flowSplitsAsWidthCubed() {
        ConduitState c = fissure(1, 2);
        assertEquals(1.0 / 9, c.share(c.segments.get(0)), 1e-12);
        assertEquals(8.0 / 9, c.share(c.segments.get(1)), 1e-12);
        // the pipe of the same conductance: π r⁴ / 8 = Σ l w³ / 12
        assertEquals(40 * 9 / 12.0, Math.PI * Math.pow(c.radiusM, 4) / 8, 1e-9);
        double total = 0;
        for (ConduitState.Source s : c.sources(10)) total += s.share();
        assertEquals(1, total, 1e-12, "every share of the flow comes out somewhere");
    }

    @Test
    void unevenSegmentsFreezeNarrowestFirstAndTheWidestTakesOver() {
        double[] widths = {0.6, 1.1, 0.8, 2.0, 0.7};
        ConduitState c = fissure(widths);
        double widest0 = 2.0, x = c.segments.get(3).x;
        List<Double> frozenWidths = new ArrayList<>();
        boolean focused = false;
        int focusedAt = -1;
        double dt = 600;
        for (int i = 0; i < 20_000 && c.segments.size() > 1; i++) {
            List<Segment> before = new ArrayList<>(c.segments);
            c.hotS += dt;
            c.aged(dt);
            // a fixed flow through the whole fissure, as a supply-fed eruption gives it
            boolean now = c.flow(dt, 100);
            for (Segment s : before) if (!c.segments.contains(s)) frozenWidths.add(widths[(int) Math.round((s.x - 2) / 4)]);
            if (now) {
                assertFalse(focused, "it focuses once");
                focused = true;
                focusedAt = i;
            }
        }
        assertTrue(focused, "the fissure focused");
        assertEquals(1, c.segments.size());
        assertEquals(x, c.segments.get(0).x, 1e-12, "the widest segment is the one left");
        assertTrue(c.segments.get(0).widthM > widest0, "the widest widened by melting its walls back: " + c.segments.get(0).widthM);
        for (int i = 1; i < frozenWidths.size(); i++)
            assertTrue(frozenWidths.get(i) >= frozenWidths.get(i - 1), "narrow segments freeze first: " + frozenWidths);
        assertTrue(focusedAt > 0);
    }

    @Test
    void segmentsAreSaved() throws Exception {
        ConduitState c = fissure(0.5, 1.5, 0.9);
        c.strikeRad = 0.3;
        ConduitState back = new ConduitState("f", 0, 63, 0, ConduitState.SOURCE, new Fixed(), new me.alex4386.typhon.core.physics.ConduitConfig());
        back.read(c.toJson());
        assertEquals(c.toJson(), back.toJson());
        assertEquals(3, back.segments().size());
    }

    @Test
    void theCollapseOfTheRecordIsSaved() throws Exception {
        ConduitState c = fissure(0.5, 1.5, 0.9);
        VentOutput out = new VentOutput();
        out.massRateKgPerS = 1e7;
        out.pdcKgPerS = 4e6;
        out.domeCollapseKgPerS = 4e6;
        assertTrue(c.record(out, 10, 10), "the first collapse stands for the eruption's");
        c.recCollapsed = new double[] {300, 800, 1500};
        ConduitState back = new ConduitState("f", 0, 63, 0, ConduitState.SOURCE, new Fixed(), new me.alex4386.typhon.core.physics.ConduitConfig());
        back.read(c.toJson());
        assertEquals(c.toJson(), back.toJson());
        assertEquals(c.recPdcKg, back.recPdcKg);
        org.junit.jupiter.api.Assertions.assertArrayEquals(c.recCollapsed, back.recCollapsed, "a record that collapsed before a load keeps its collapse");
        c.clearRecord();
        back.read(c.toJson());
        assertNull(back.recCollapsed);
    }

    @Test
    void aWaningFissureFreezesFromItsEndsAndFocusesOnItsWidestMiddle() {
        // a source fed at 100 m³/s, waning with an e-folding time of 20 days
        double supplyM3PerS = 100, waningS = 20 * 86_400;
        PlumbingRig rig = new PlumbingRig().crust(-2000).dynamics(supplyM3PerS, 2e9).observe(80);
        Plumbing p = rig.plumbing;
        p.holdDikes = true; // only the dike below reaches the surface
        rig.tick(1);
        MeltSource source = p.source();
        source.overpressurePa(5e6);
        List<PlumbingEvent.FlankBreakout> flanks = new ArrayList<>();
        List<PlumbingEvent.FissureFocused> focused = new ArrayList<>();
        List<String> dead = new ArrayList<>();
        p.onFlank = flanks::add;
        p.onFocused = focused::add;
        p.onDead = dead::add;

        // a blade 600 m broad, 1.5 m open, striking along z, 60 blocks east of the summit
        Dike d = new Dike(999, source.magma());
        d.feed = ConduitState.SOURCE;
        d.baseX = d.tipX = 60.5;
        d.baseZ = d.tipZ = 0.5;
        d.baseM = source.topM();
        d.tipM = PlumbingRig.SCALE.elevationM(PlumbingRig.VENT_Y + 1) - 1;
        d.breadthM = 600;
        d.openingM = 1.5;
        d.strikeRad = d.tipStrikeRad = Math.PI / 2;
        p.arrive(d, source, rig.domain);

        assertEquals(1, flanks.size());
        PlumbingEvent.FlankBreakout flank = flanks.get(0);
        assertEquals(60, flank.x());
        assertEquals(0, flank.z());
        assertEquals(60, flank.lengthBlocks(), "the record is as long as the stretch the blade opened");
        ConduitState c = p.conduit(flank.ventName());
        assertNotNull(c);
        // 600 m in segments of about one 40 m heat cell, an odd number so that the middle one is widest
        assertEquals(15, c.segments().size());
        Segment middle = c.segments().get(7);
        for (Segment s : c.segments()) assertTrue(s.widthM <= middle.widthM, "the middle of an elliptical opening is widest");
        assertEquals(1.5, middle.widthM, 0.01);

        // up to 120 days, until the conduit has frozen shut
        List<Integer> left = new ArrayList<>();
        List<Segment> before = new ArrayList<>(c.segments());
        double nearestFrozen = Double.POSITIVE_INFINITY;
        int focusedOn = -1;
        for (int i = 0; i < 17_280 && p.conduit(flank.ventName()) != null; i++) {
            rig.settings.set(me.alex4386.typhon.core.settings.Settings.PLUMBING_SUPPLY, supplyM3PerS * Math.exp(-i * 600 / waningS));
            rig.tick(600);
            if (i % 144 == 0) left.add(c.segments().size());
            if (focusedOn < 0 && !focused.isEmpty()) {
                focusedOn = i;
                assertTrue(dead.isEmpty(), "it focused before it froze");
            }
            if (focusedOn >= 0) continue;
            for (Segment s : before) if (!c.segments().contains(s)) nearestFrozen = Math.min(nearestFrozen, Math.hypot(s.x - middle.x, s.z - middle.z));
            for (Segment s : c.segments()) {
                assertTrue(Math.hypot(s.x - middle.x, s.z - middle.z) < nearestFrozen, "the ends froze first, on step " + i + "; segments left by day: " + left);
                assertTrue(s.widthM <= middle.widthM, "the middle stays widest, on step " + i);
            }
            before = new ArrayList<>(c.segments());
        }
        assertEquals(1, focused.size(), "the fissure focused; segments left by day: " + left);
        PlumbingEvent.FissureFocused f = focused.get(0);
        assertEquals(middle.blockX(), f.x(), "on the widest segment");
        assertEquals(middle.blockZ(), f.z());
        assertEquals(c.ventX, f.x(), "the vent moved to that segment");
        // as the supply runs out, the crater freezes shut and its vent is reported dead
        assertNull(p.conduit(flank.ventName()), "the conduit froze shut; segments left by day: " + left);
        assertEquals(List.of(flank.ventName()), dead);
    }

    @Test
    void eachSegmentWarmsItsOwnColumnFromItsGroundToTheConduitBase() {
        PlumbingRig rig = new PlumbingRig().crust(-2000).observe(80);
        // a slope across the fissure's strike: the ground rises a block every 4 blocks along z
        for (int x = -80; x <= 80; x++) for (int z = -80; z <= 80; z++) rig.surface.observe(x, z, PlumbingRig.VENT_Y + Math.floorDiv(z, 4), false);
        ConduitState c = new ConduitState("f", 60, PlumbingRig.VENT_Y, 0, ConduitState.SOURCE, new Fixed(), new me.alex4386.typhon.core.physics.ConduitConfig());
        c.lengthM = 3000;
        for (int z = -40; z <= 40; z += 20) c.segments.add(new Segment(60.5, z + 0.5, 40, 300, 1));
        Plumbing p = rig.plumbing;
        int base = p.wallBaseY(c, rig.domain);
        java.util.Set<Integer> tops = new java.util.HashSet<>();
        for (Segment s : c.segments()) {
            int top = p.wallTopY(s, rig.domain);
            assertEquals(rig.surface.topY(s.blockX(), s.blockZ(), rig.domain.scale.datumY()), top, "the ground of the segment's own column at z " + s.blockZ());
            assertTrue(top > base);
            tops.add(top);
        }
        assertTrue(tops.size() > 1, "segments up and down the slope have their own tops: " + tops);
    }
}
