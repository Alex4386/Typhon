package me.alex4386.typhon.core.stress;

import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.field.CellGrid;
import me.alex4386.typhon.core.field.CrustColumn;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.settings.GeoScale;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SeismicityTest {
    static final GeoScale SCALE = new GeoScale(10, 40, 63, 1);
    static final CellGrid GRID = new CellGrid(SCALE, CellGrid.shiftFor(SCALE));
    static final double MU = 3e9, NU = 0.25, FRICTION = 0.6, RESIDUAL = 0.5;

    /** Cells of 10 m: fine enough to resolve the tensile zone ahead of a dike's tip, which is below 40 m cells. */
    static final GeoScale FINE = new GeoScale(2.5, 10, 63, 1);
    static final CellGrid FINE_GRID = new CellGrid(FINE, CellGrid.shiftFor(FINE));

    static Seismicity seismicity(StressCells cells) {
        return seismicity(cells, GRID);
    }

    static Seismicity seismicity(StressCells cells, CellGrid grid) {
        return seismicity(cells, grid, CrustColumn.uniform(0, BlockKind.ROCK));
    }

    static Seismicity seismicity(StressCells cells, CellGrid grid, CrustColumn crust) {
        return new Seismicity(cells, grid, crust, (x, z) -> 0, -64, 0, 0, MU, NU, FRICTION, RESIDUAL);
    }

    static List<Seismicity.Rupture> update(Seismicity s, List<Seismicity.Body> bodies) {
        ArrayList<Seismicity.Rupture> out = new ArrayList<>();
        assertTimeoutPreemptively(Duration.ofSeconds(60), () -> s.update(bodies, StepBudget.unlimited(), out::add));
        return out;
    }

    /** A dike from 1.5 km down, 300 m long, whose tip is at {@code tipM}. */
    static Seismicity.Sheet dike(double tipM) {
        return Seismicity.Sheet.dike(1, 0, 0, 0.4, 300, -1500, tipM, 0.5);
    }

    /**
     * The ground holds the regional term at the friction its slips leave, never at more than the peak
     * friction: a residual set above the peak would let the loose top of the ground stand past failure.
     */
    @Test
    void theRegionalTermIsHeldAtNoMoreThanThePeakFriction() {
        Seismicity s = new Seismicity(new StressCells(null), GRID, CrustColumn.uniform(0, BlockKind.ROCK), (x, z) -> 0, -64, 0, 0, MU, NU,
                FRICTION, 0.8);
        s.regional(0.3, 20e6);
        StressField peak = new StressField(CrustColumn.uniform(0, BlockKind.ROCK), MU, NU, SCALE.horizontalMetresPerBlock());
        peak.regional(0.3, 20e6, FRICTION);
        StressTensor held = s.field.at(5, -30, 5), expected = peak.at(5, -30, 5);
        assertEquals(expected.ee, held.ee, 1e-6 * Math.abs(expected.ee));
        assertEquals(expected.nn, held.nn, 1e-6 * Math.abs(expected.nn));
        assertEquals(expected.en, held.en, 1e-6 * Math.abs(expected.en) + 1e-9);
    }

    @Test
    void aDikesQuakesComeFromFailureAheadOfItsTip() {
        Seismicity s = seismicity(new StressCells(null), FINE_GRID);
        update(s, List.of(dike(-900)));
        List<Seismicity.Rupture> after = update(s, List.of(dike(-800)));
        assertTrue(after.size() > 0, "the tip moved: the rock ahead of it breaks");
        int ahead = 0;
        for (Seismicity.Rupture r : after) {
            assertTrue(r.elevationM() > -1500, "nothing breaks below the dike: " + r);
            if (r.elevationM() > -800 && r.elevationM() < -800 + 60 && r.mode() == Failure.Mode.TENSILE) ahead++;
        }
        assertTrue(ahead > 0, "tensile failures just above the new tip");
    }

    /**
     * A pressurised body under a caldera fill of tuff (tensile strength 3 MPa); within 400 m of its
     * axis the pore pressure is a share of the lithostatic load (a sealed hydrothermal zone), outside
     * it 0.4 of it, about hydrostatic.
     */
    static Seismicity pressurisedZone(StressCells cells, double[] share) {
        CrustColumn crust = CrustColumn.uniform(0, BlockKind.TUFF);
        Seismicity s = seismicity(cells, GRID, crust);
        s.field.pore((x, elevation, z) -> (Math.hypot(x, z) * 10 < 400 ? share[0] : 0.4) * crust.pressurePa(elevation));
        return s;
    }

    static final List<Seismicity.Body> SMALL_BODY = List.of(new Seismicity.Sphere(7, 0, -1200, 0, 300, 12e6));

    @Test
    void aPorePressureRiseAloneMakesASwarm() {
        double[] share = {0.4};
        Seismicity s = pressurisedZone(new StressCells(null), share);
        update(s, SMALL_BODY);
        assertTrue(s.trackedCells() > 100, "the body's neighbourhood is looked at: " + s.trackedCells());
        assertEquals(List.of(), update(s, SMALL_BODY), "nothing changed, nothing breaks");
        share[0] = 0.95; // the water in the pores nearly carries the rock
        for (int px = -1; px <= 0; px++)
            for (int pz = -1; pz <= 0; pz++) s.poreChanged(Seismicity.patchOf(px << 8, pz << 8));
        List<Seismicity.Rupture> swarm = update(s, SMALL_BODY);
        assertTrue(swarm.size() >= 10, "a swarm without any magma moving: " + swarm.size());
    }

    @Test
    void theCascadeAccountsForItsStressAndMoment() {
        StressCells cells = new StressCells(null);
        Seismicity s = seismicity(cells, FINE_GRID);
        List<Seismicity.Rupture> all = new ArrayList<>(update(s, List.of(dike(-900))));
        all.addAll(update(s, List.of(dike(-800))));
        assertTrue(all.size() > 0);
        double dropped = 0;
        for (Seismicity.Rupture r : all) {
            double r3 = r.radiusM() * r.radiusM() * r.radiusM();
            if (r.mode() == Failure.Mode.SHEAR) {
                // M0 = (16/7) Δτ r³ = μ A D
                assertEquals(16.0 / 7 * r.dropPa() * r3, r.momentNm(), 1e-9 * r.momentNm());
                assertEquals(MU * Math.PI * r.radiusM() * r.radiusM() * r.slipM(), r.momentNm(), 1e-9 * r.momentNm());
            } else {
                assertEquals(8 * (1 - NU) * r.dropPa() * r.radiusM() / (3 * Math.PI * MU), r.slipM(), 1e-9 * r.slipM());
            }
            dropped += r.dropPa();
        }
        // what a failure takes off its cell its neighbours get, or the medium carries off
        double[] sum = new double[6];
        double[] size = {0};
        cells.forEach((x, y, z, c) -> {
            for (int i = 0; i < 6; i++) {
                sum[i] += c.offset[i];
                size[0] += Math.abs(c.offset[i]);
            }
        });
        // what the neighbours did not take is carried off by the medium; the rest is in the cells
        double[] lost = {s.notPassed.ee, s.notPassed.nn, s.notPassed.uu, s.notPassed.en, s.notPassed.eu, s.notPassed.nu};
        for (int i = 0; i < 6; i++) assertEquals(lost[i], sum[i], 1e-5 * size[0], "component " + i);
        assertTrue(dropped > 0);
    }

    @Test
    void identicalRunsGiveIdenticalCatalogues() {
        List<Seismicity.Rupture> a = run(), b = run();
        assertTrue(a.size() > 0);
        assertEquals(a, b);
    }

    private static List<Seismicity.Rupture> run() {
        double[] share = {0.4};
        Seismicity s = pressurisedZone(new StressCells(null), share);
        List<Seismicity.Rupture> all = new ArrayList<>(update(s, SMALL_BODY));
        share[0] = 0.9;
        for (int px = -1; px <= 0; px++)
            for (int pz = -1; pz <= 0; pz++) s.poreChanged(Seismicity.patchOf(px << 8, pz << 8));
        all.addAll(update(s, SMALL_BODY));
        all.addAll(update(s, List.of(new Seismicity.Sphere(7, 0, -1200, 0, 300, 14e6))));
        return all;
    }

    @Test
    void aFailedCellKeepsItsPlaneAndSlip() {
        StressCells cells = new StressCells(null);
        Seismicity s = seismicity(cells, FINE_GRID);
        update(s, List.of(dike(-900)));
        List<Seismicity.Rupture> r = update(s, List.of(dike(-800)));
        Seismicity.Rupture first = r.get(0);
        int size = 1 << FINE_GRID.shift;
        StressCells.Cell c = cells.get(Math.floorDiv(first.x(), size) * size, first.y(), Math.floorDiv(first.z(), size) * size);
        assertTrue(c != null && c.damage >= 1);
        assertTrue((first.mode() == Failure.Mode.SHEAR ? c.shearSlipM : c.openingM) > 0);
        assertEquals(first.dipRad(), c.dipRad(), Math.PI / 2 / 255);
    }

    /**
     * A shallow body that withdraws (centre 800 m down, radius 600 m, 20 MPa under the lithostatic
     * pressure, about what its 21 MPa there allows) breaks its roof through to the surface. Where the
     * failures reach the ground they dip outward with a reverse sense, and the broken zone narrows
     * upward: an outward-dipping ring around a piston that widens downward, as in the analogue models of
     * Roche, Druitt &amp; Merle (2000) and Anderson (1936). No rule about the source picks the conjugate:
     * the cascade does (owner, 2026-12-12). Over the same body inflating the roof breaks on inward-dipping
     * planes and only tensile cracks reach the surface; that is not asserted.
     */
    @Test
    void aWithdrawingBodyBreaksAnOutwardDippingRingToTheSurface() {
        Seismicity s = seismicity(new StressCells(null));
        List<Seismicity.Rupture> all = update(s, List.of(new Seismicity.Sphere(1, 0, -800, 0, 600, -20e6)));
        int outward = 0, inward = 0, reverse = 0;
        double atSurface = 0, deeper = 0;
        for (Seismicity.Rupture r : all) {
            double e = r.x() * 10.0, n = -r.z() * 10.0, h = Math.hypot(e, n);
            if (r.elevationM() > -40) atSurface = Math.max(atSurface, h);
            if (r.elevationM() < -440 && r.elevationM() > -480) deeper = Math.max(deeper, h);
            if (r.mode() != Failure.Mode.SHEAR || r.elevationM() < -80) continue;
            double[] normal = new double[3];
            Seismicity.normal(r.strikeRad(), r.dipRad(), normal);
            if (normal[0] * e + normal[1] * n > 0) outward++;
            else inward++;
            if (Math.sin(r.rakeRad()) > 0) reverse++;
        }
        assertTrue(outward + inward > 100, "the roof breaks through to the surface: " + (outward + inward));
        assertTrue(outward > 0.95 * (outward + inward), "outward " + outward + ", inward " + inward);
        assertTrue(reverse > 0.95 * (outward + inward), "reverse " + reverse + " of " + (outward + inward));
        assertTrue(atSurface < deeper - 100, "the ring narrows upward: " + atSurface + " m at the surface, " + deeper + " m at 460 m down");
    }

    /**
     * The same withdrawing body under 200 m of wet gravel over rock: the rock still breaks in quakes, the
     * gravel (velocity strengthening, unconsolidated) slips stably, with no quake in it. Under rock alone the
     * same top 200 m do break in quakes: the material decides, not the depth (Marone &amp; Scholz 1988).
     */
    @Test
    void wetGravelSlipsQuietlyWhileRockStillMakesQuakes() {
        double cover = 200;
        CrustColumn gravelOverRock = new CrustColumn(new double[] {0, -cover}, new BlockKind[] {BlockKind.GRAVEL, BlockKind.ROCK});
        List<Seismicity.Body> body = List.of(new Seismicity.Sphere(1, 0, -800, 0, 600, -20e6));
        Seismicity covered = seismicity(new StressCells(null), GRID, gravelOverRock);
        covered.field.pore((x, elevation, z) -> elevation < 0 ? 1000 * 9.81 * -elevation : 0);
        List<Seismicity.Rupture> quakes = update(covered, body);
        int inGravel = 0;
        for (Seismicity.Rupture r : quakes) if (gravelOverRock.velocityStrengtheningAt(r.elevationM())) inGravel++;
        assertTrue(quakes.size() > 0, "the rock still breaks in quakes");
        assertEquals(0, inGravel, "no quake in the gravel; " + quakes.size() + " in the rock");
        assertTrue(covered.slips > 0, "the gravel slipped stably: " + covered.slips);
        assertEquals(quakes.size(), covered.failures);

        CrustColumn rock = CrustColumn.uniform(0, BlockKind.ROCK);
        Seismicity bare = seismicity(new StressCells(null), GRID, rock);
        bare.field.pore((x, elevation, z) -> elevation < 0 ? 1000 * 9.81 * -elevation : 0);
        int shallow = 0;
        for (Seismicity.Rupture r : update(bare, body)) if (r.elevationM() > -cover) shallow++;
        assertTrue(shallow > 0, "rock in the top " + cover + " m does break in quakes");
        assertEquals(0, bare.slips, "rock never slips stably");
    }

    /**
     * Owner decision 15: ground that slips stably passes the stress it relaxes on to the cells next to it,
     * as afterslip, and loses none of it but where a way reaches the air, the bottom or magma. Under wet
     * gravel alone no cell quakes, and cells that never failed hold stress only afterslip can have given
     * them. What every cell holds sums to what
     * reached the air, the bottom or magma.
     */
    @Test
    void aseismicSlipPassesItsStressOnAsAfterslip() {
        CrustColumn gravel = CrustColumn.uniform(0, BlockKind.GRAVEL);
        StressCells cells = new StressCells(null);
        Seismicity s = seismicity(cells, GRID, gravel);
        s.field.pore((x, elevation, z) -> elevation < 0 ? 1000 * 9.81 * -elevation : 0);
        List<Seismicity.Body> body = List.of(new Seismicity.Sphere(1, 0, -800, 0, 600, -20e6));
        List<Seismicity.Rupture> quakes = new ArrayList<>(update(s, body));
        assertTrue(s.slips > 0, "the gravel slipped stably");
        assertEquals(0, s.queuedCells(), "the afterslip ends");
        assertEquals(0, quakes.size(), "no quake in the gravel");
        assertEquals(0, s.failures);
        double[] sum = new double[6], size = {0}, intact = {0};
        cells.forEach((x, y, z, c) -> {
            for (int i = 0; i < 6; i++) {
                sum[i] += c.offset[i];
                size[0] += Math.abs(c.offset[i]);
                if (c.damage == 0) intact[0] += Math.abs(c.offset[i]);
            }
        });
        assertTrue(intact[0] > 0, "cells that never slipped hold the stress the afterslip gave them");
        double[] lost = {s.notPassed.ee, s.notPassed.nn, s.notPassed.uu, s.notPassed.en, s.notPassed.eu, s.notPassed.nu};
        for (int i = 0; i < 6; i++) assertEquals(lost[i], sum[i], 1e-5 * size[0], "component " + i);
    }

    /**
     * Owner decision 16: rock hotter than the plastic onset of its most ductile mineral slips stably (Scholz
     * 1998: about 300 °C with quartz, 450 °C without). The withdrawing body that breaks rock in quakes
     * breaks none at 500 °C; at 400 °C granite slips without quakes and basalt, below its 450 °C, still
     * quakes; at 250 °C both quake.
     */
    @Test
    void hotRockSlipsWithoutQuakes() {
        List<Seismicity.Body> body = List.of(new Seismicity.Sphere(1, 0, -800, 0, 600, -20e6));
        int[] cool = quakesAt(BlockKind.GRANITE, 250, body), granite = quakesAt(BlockKind.GRANITE, 400, body);
        int[] basalt = quakesAt(BlockKind.BASALT, 400, body), hot = quakesAt(BlockKind.BASALT, 500, body);
        assertTrue(cool[0] > 0, "granite at 250 °C quakes: " + cool[0]);
        assertEquals(0, cool[1], "and does not slip stably");
        assertEquals(0, granite[0], "granite at 400 °C, past quartz's onset, makes no quake");
        assertTrue(granite[1] > 0, "it slips stably: " + granite[1]);
        assertTrue(basalt[0] > 0, "basalt at 400 °C, below feldspar's onset, quakes: " + basalt[0]);
        assertEquals(0, hot[0], "basalt at 500 °C makes no quake");
        assertTrue(hot[1] > 0, "it slips stably: " + hot[1]);
    }

    /** {failures, stable slips} of a body under a uniform crust of {@code kind} at {@code temperatureC}, the afterslip run out. */
    private static int[] quakesAt(BlockKind kind, double temperatureC, List<Seismicity.Body> body) {
        Seismicity s = seismicity(new StressCells(null), GRID, CrustColumn.uniform(0, kind));
        s.heat((x, y, z) -> temperatureC);
        int quakes = update(s, body).size();
        for (int step = 0; step < 1000 && s.queuedCells() > 0; step++) quakes += update(s, body).size();
        assertEquals(quakes, s.failures);
        return new int[] {quakes, (int) s.slips};
    }

    /**
     * Owner decision (hot-rock-relax): rock past its plastic onset creeps and does not break. Its stress
     * relaxes in place and is passed to no other cell: no cell is marked broken, and what every cell holds
     * sums to what was dissipated ({@code notPassed}).
     */
    @Test
    void hotRockCreepsInPlaceAndPassesNothingOn() {
        StressCells cells = new StressCells(null);
        Seismicity s = seismicity(cells, GRID, CrustColumn.uniform(0, BlockKind.GRANITE));
        s.heat((x, y, z) -> 500);
        List<Seismicity.Body> body = List.of(new Seismicity.Sphere(1, 0, -800, 0, 600, -20e6));
        int quakes = update(s, body).size();
        assertEquals(0, quakes, "no quake in rock past its onset");
        assertTrue(s.slips > 0, "the rock crept: " + s.slips);
        assertEquals(0, s.relaxingCells(), "without a clock the creep runs to its end");
        double[] sum = new double[6], size = {0};
        int[] broken = {0};
        cells.forEach((x, y, z, c) -> {
            if (c.damage > 0) broken[0]++;
            for (int i = 0; i < 6; i++) {
                sum[i] += c.offset[i];
                size[0] += Math.abs(c.offset[i]);
            }
        });
        assertEquals(0, broken[0], "creep breaks no cell");
        assertTrue(size[0] > 0, "the creeping cells gave up stress");
        double[] lost = {s.notPassed.ee, s.notPassed.nn, s.notPassed.uu, s.notPassed.en, s.notPassed.eu, s.notPassed.nu};
        for (int i = 0; i < 6; i++) assertEquals(lost[i], sum[i], 1e-5 * size[0], "component " + i);
    }

    /** Afterslip follows its logarithmic course: half the first year's afterslip comes in the first fortnight (Marone 1998). */
    @Test
    void halfTheYearsAfterslipComesInTheFirstFortnight() {
        assertEquals(0, Seismicity.afterslipShare(0));
        assertEquals(0.5, Seismicity.afterslipShare(14 * 86400.0), 1e-9);
        assertEquals(1, Seismicity.afterslipShare(Seismicity.AFTERSLIP_S));
        assertTrue(Seismicity.afterslipShare(86400) > 1.0 / 365, "a fast start");
    }

    /**
     * With the world's clock the afterslip of wet gravel is not passed on at once: at the slip no cell that
     * never slipped holds stress; a day later some do, and the slipping cells still have some to give up.
     */
    @Test
    void afterslipIsPassedOnOverTime() {
        StressCells cells = new StressCells(null);
        Seismicity s = seismicity(cells, GRID, CrustColumn.uniform(0, BlockKind.GRAVEL));
        s.field.pore((x, elevation, z) -> elevation < 0 ? 1000 * 9.81 * -elevation : 0);
        List<Seismicity.Body> body = List.of(new Seismicity.Sphere(1, 0, -800, 0, 600, -20e6));
        s.update(body, 0, StepBudget.unlimited(), r -> { });
        assertTrue(s.slips > 0, "the gravel slipped");
        assertTrue(s.relaxingCells() > 0, "its afterslip is still to come");
        assertEquals(0, intactStress(cells), "nothing passed on at the slip itself");
        s.update(body, 86400, StepBudget.unlimited(), r -> { });
        assertTrue(intactStress(cells) > 0, "a day later the afterslip has loaded cells that never slipped");
        assertTrue(s.relaxingCells() > 0, "and is not over");
    }

    /**
     * Pending afterslip is kept across a save: reopened, the cells hold the pending stress, and a new
     * instance that tests them again goes on giving it up by the clock, from where the save left it.
     */
    @Test
    void pendingAfterslipOutlivesASave(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws java.io.IOException {
        me.alex4386.typhon.core.store.StoreIo io = me.alex4386.typhon.core.store.StoreIo.inline((level, message) -> { });
        List<Seismicity.Body> body = List.of(new Seismicity.Sphere(1, 0, -800, 0, 600, -20e6));
        double pendingBefore;
        try (me.alex4386.typhon.core.store.WorldStore store = me.alex4386.typhon.core.store.WorldStore.open(dir, io)) {
            StressCells cells = new StressCells(store);
            Seismicity s = gravel(cells);
            s.update(body, 0, StepBudget.unlimited(), r -> { });
            assertTrue(s.relaxingCells() > 0, "afterslip is pending");
            pendingBefore = pending(cells);
            store.save();
        }
        assertTrue(pendingBefore > 0);
        try (me.alex4386.typhon.core.store.WorldStore store = me.alex4386.typhon.core.store.WorldStore.open(dir, io)) {
            StressCells cells = new StressCells(store);
            assertEquals(pendingBefore, pending(cells), 1e-6 * pendingBefore, "the pending stress is read back");
            Seismicity s = gravel(cells);
            double held = offsets(cells);
            s.update(body, 0, StepBudget.unlimited(), r -> { });
            assertTrue(s.relaxingCells() > 0, "the new instance finds the pending cells as it tests them");
            assertEquals(held, offsets(cells), 1e-6 * held, "at the clock of the save nothing more is given up");
            s.update(body, 14 * 86400.0, StepBudget.unlimited(), r -> { });
            assertTrue(Math.abs(offsets(cells) - held) > 1e-3 * held, "a fortnight later the afterslip has gone on");
        }
    }

    private static Seismicity gravel(StressCells cells) {
        Seismicity s = seismicity(cells, GRID, CrustColumn.uniform(0, BlockKind.GRAVEL));
        s.field.pore((x, elevation, z) -> elevation < 0 ? 1000 * 9.81 * -elevation : 0);
        return s;
    }

    private static double offsets(StressCells cells) {
        double[] sum = {0};
        cells.forEach((x, y, z, c) -> {
            for (int i = 0; i < 6; i++) sum[0] += Math.abs(c.offset[i]);
        });
        return sum[0];
    }

    private static double pending(StressCells cells) {
        double[] sum = {0};
        cells.forEach((x, y, z, c) -> {
            for (int i = 0; i < 6; i++) sum[0] += Math.abs(c.pending[i]);
        });
        return sum[0];
    }

    private static double intactStress(StressCells cells) {
        double[] intact = {0};
        cells.forEach((x, y, z, c) -> {
            if (c.damage == 0) for (int i = 0; i < 6; i++) intact[0] += Math.abs(c.offset[i]);
        });
        return intact[0];
    }

    /** Hot rock relaxes over a Maxwell time that falls steeply with temperature (Jellinek &amp; DePaolo 2003: 1e17–1e22 Pa s at 300–600 °C). */
    @Test
    void hotterRockRelaxesFaster() {
        double e = 2 * MU * (1 + NU);
        double at400 = Seismicity.maxwellS(10e6, 400, e), at600 = Seismicity.maxwellS(10e6, 600, e);
        assertTrue(at600 < at400 / 100, at600 + " s at 600 °C, " + at400 + " s at 400 °C");
        double year = 365.25 * 86400;
        assertTrue(at600 > 86400 && at600 < year, "months at 600 °C: " + at600);
        assertEquals(Double.POSITIVE_INFINITY, Seismicity.maxwellS(0, 600, e));
    }

    /** Whether rock carries quartz follows its silica: the crust's own rock by rock.crustSilica. */
    @Test
    void thePlasticOnsetFollowsTheCrustsSilica() {
        assertEquals(me.alex4386.typhon.core.field.RockTable.QUARTZ_PLASTIC_C, me.alex4386.typhon.core.field.RockTable.plasticOnsetC(BlockKind.ROCK, 66));
        assertEquals(me.alex4386.typhon.core.field.RockTable.FELDSPAR_PLASTIC_C, me.alex4386.typhon.core.field.RockTable.plasticOnsetC(BlockKind.ROCK, 52));
        assertEquals(me.alex4386.typhon.core.field.RockTable.FELDSPAR_PLASTIC_C, me.alex4386.typhon.core.field.RockTable.plasticOnsetC(BlockKind.MASSIVE_ORE, 66));
        List<Seismicity.Body> body = List.of(new Seismicity.Sphere(1, 0, -800, 0, 600, -20e6));
        Seismicity felsic = seismicity(new StressCells(null), GRID, CrustColumn.uniform(0, BlockKind.ROCK));
        felsic.heat((x, y, z) -> 400);
        assertEquals(0, update(felsic, body).size(), "a crust of 66 wt% silica creeps at 400 °C");
        Seismicity mafic = seismicity(new StressCells(null), GRID, CrustColumn.uniform(0, BlockKind.ROCK));
        mafic.heat((x, y, z) -> 400);
        mafic.silica(k -> me.alex4386.typhon.core.field.RockTable.silicaWt(k, 52, 52));
        assertTrue(update(mafic, body).size() > 0, "a crust of 52 wt% silica still quakes at 400 °C");
    }

    @Test
    void theNextCellTakesSneddonsShareOfTheDrop() {
        // (2/π)[q/√(1 − q²) − arcsin q] at q = 1/2
        assertEquals(2 / Math.PI * (1 / Math.sqrt(3) - Math.PI / 6), Seismicity.transfer(0.5), 1e-12);
        assertEquals(0.034, Seismicity.transfer(0.5), 5e-4);
        assertTrue(Seismicity.transfer(0.25) < Seismicity.transfer(0.5), "less farther away");
    }
}
