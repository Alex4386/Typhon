package me.alex4386.typhon.core.water;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.field.CrustColumn;
import me.alex4386.typhon.core.field.GroundStructure;
import me.alex4386.typhon.core.field.RockTable;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.stress.Seismicity;
import me.alex4386.typhon.core.stress.StressCells;
import org.junit.jupiter.api.Test;

import java.util.List;

/** The permeability structure of the ground: fractures from failed rock, lava rock, conduit breccia and frozen dikes. */
class PermeabilityTest {
    /** 10 m underground cells of 4 blocks, 2.5 m a block above the datum: fine enough for a dike's tip region. */
    static final GeoScale FINE = new GeoScale(2.5, 10, 63, 1);
    static final double MU = 3e9, NU = 0.25;

    /** The groundwater of a flat square around the origin, its surface at the datum, and the stress cells it reads. */
    private static final class Broken {
        final GroundwaterTest.Rig rig;
        final StressCells cells = new StressCells(null);
        final Seismicity seismicity;

        Broken(GeoScale scale, BlockKind rock) {
            rig = new GroundwaterTest.Rig(scale);
            rig.water.stress(cells);
            for (int px = -1; px <= 0; px++) for (int pz = -1; pz <= 0; pz++) rig.water.claim(px << 8, pz << 8);
            rig.floor(-256, -256, 256, 256, 62, 0);
            CrustColumn crust = CrustColumn.uniform(0, rock);
            seismicity = new Seismicity(cells, rig.domain.grid, crust, (x, z) -> 0, -64, 0, 0, MU, NU, 0.6, 0.5);
            // hydrostatic pores under a table at the ground
            seismicity.field.pore((x, e, z) -> e < 0 ? -e * 1000 * 9.81 : 0);
        }

        void update(List<Seismicity.Body> bodies) {
            seismicity.update(bodies, StepBudget.unlimited(), r -> {});
            rig.water.step(rig.water.nextDueS(), StepBudget.unlimited()); // projects what broke
        }

        WaterPatch patch(int x, int z) {
            return rig.water.patch(x, z);
        }

        /** Horizontal transmissivity the fractures of the cell at block x, z add (m²/s). */
        double fractureT(int x, int z) {
            WaterPatch p = patch(x, z);
            int c = p.cell(x, z);
            float top = p.fracTop[c];
            return top == top ? (p.fracX[c] + p.fracZ[c]) / 2 * (top - p.fracBottom[c]) : 0;
        }
    }

    /** A dike from 1.5 km down, 300 m long along 0.4 rad from +x, centred on block 0, 0, its tip at {@code tipM}. */
    private static Seismicity.Sheet dike(double tipM) {
        return Seismicity.Sheet.dike(1, 0, 0, 0.4, 300, -1500, tipM, 0.5);
    }

    private static Broken risenDike() {
        Broken b = new Broken(FINE, BlockKind.ROCK);
        for (double tip = -900; tip <= -50; tip += 50) b.update(List.of(dike(tip)));
        return b;
    }

    /** Distance (blocks) of block x, z from the dike's trace line, and its position along it. */
    private static double[] traceFrame(double x, double z) {
        double ex = Math.cos(0.4), ez = Math.sin(0.4);
        return new double[] {Math.abs(-ez * x + ez * 0 + ex * z), ex * x + ez * z};
    }

    @Test
    void aDikesTraceIsALineOfBrokenGroundAlongItsStrike() {
        Broken b = risenDike();
        int on = 0, off = 0;
        double logOn = 0, logOff = 0;
        double along = 0, across = 0, minAlong = Double.MAX_VALUE, maxAlong = -Double.MAX_VALUE, sumX = 0, sumZ = 0;
        for (int z = -120; z < 120; z += 4) {
            for (int x = -120; x < 120; x += 4) {
                double t = b.fractureT(x, z);
                if (!(t > 0)) continue;
                double[] f = traceFrame(x + 2, z + 2);
                if (f[0] <= 12) {
                    on++;
                    logOn += Math.log10(t);
                } else {
                    off++;
                    logOff += Math.log10(t);
                }
                minAlong = Math.min(minAlong, f[1]);
                maxAlong = Math.max(maxAlong, f[1]);
                if (f[0] > 12) continue;
                WaterPatch p = b.patch(x, z);
                sumX += p.fracX[p.cell(x, z)];
                sumZ += p.fracZ[p.cell(x, z)];
            }
        }
        assertTrue(on > 20, "broken columns along the trace: " + on);
        // the rock mass is weak (RockTable, Hoek–Brown): a dike's few MPa break the rock for about its own length
        // around it, but the trace is where it is broken most, an order of magnitude more transmissive
        assertTrue(logOn / on > logOff / off + 0.5, "the trace carries more: " + logOn / on + " against " + logOff / off + " (log10 m²/s)");
        // 300 m long at 2.5 m a block: 120 blocks
        assertTrue(maxAlong - minAlong > 90, "as long as the dike: " + (maxAlong - minAlong) + " blocks");
        // its cracks run along the strike, which is mostly along x: on the trace the x faces carry more
        assertTrue(sumX > sumZ, "along x " + sumX + ", along z " + sumZ);
        // and the paths up are open there, not beside it
        double near = b.rig.water.pathConductivity(0, 0, 900), far = b.rig.water.pathConductivity(0, 80, 900);
        assertTrue(near > 5 * far, "path up over the trace " + near + " m/s, beside it " + far);

        // the dike freezes and goes: its opening cracks close, the cracks that slipped stay dilated along the trace
        b.update(List.of());
        int left = 0, leftOff = 0;
        double logLeft = 0, logLeftOff = 0;
        for (int z = -120; z < 120; z += 4) {
            for (int x = -120; x < 120; x += 4) {
                if (!(b.fractureT(x, z) > 0)) continue;
                if (traceFrame(x + 2, z + 2)[0] <= 12) {
                    left++;
                    logLeft += Math.log10(b.fractureT(x, z));
                } else {
                    leftOff++;
                    logLeftOff += Math.log10(b.fractureT(x, z));
                }
            }
        }
        assertTrue(left >= 5 && logLeft / left > logLeftOff / leftOff + 0.5,
                "a line of slipped cracks stays: " + left + " on at " + logLeft / left + ", " + leftOff + " off at " + logLeftOff / leftOff);
        assertTrue(left < on, "fewer than while it was open");
    }

    /** Fractures that broke while no patch was there (or whose projection a restart lost) reach a patch made after them. */
    @Test
    void aPatchMadeLaterProjectsTheFracturesUnderIt() {
        StressCells cells = new StressCells(null);
        Seismicity s = new Seismicity(cells, new GroundwaterTest.Rig(FINE).domain.grid, CrustColumn.uniform(0, BlockKind.ROCK), (x, z) -> 0, -64, 0, 0,
                MU, NU, 0.6, 0.5);
        s.field.pore((x, e, z) -> e < 0 ? -e * 1000 * 9.81 : 0);
        for (double tip = -900; tip <= -50; tip += 50) s.update(List.of(dike(tip)), StepBudget.unlimited(), r -> {});
        // a groundwater that starts on these cells, as after a restart: nothing of them is queued
        GroundwaterTest.Rig rig = new GroundwaterTest.Rig(FINE);
        rig.water.stress(cells);
        for (int px = -1; px <= 0; px++) for (int pz = -1; pz <= 0; pz++) rig.water.claim(px << 8, pz << 8);
        rig.floor(-256, -256, 256, 256, 62, 0);
        rig.water.step(rig.water.nextDueS(), StepBudget.unlimited());
        int on = 0;
        for (int z = -120; z < 120; z += 4) {
            for (int x = -120; x < 120; x += 4) {
                WaterPatch p = rig.water.patch(x, z);
                int c = p.cell(x, z);
                if (p.fracTop[c] == p.fracTop[c] && traceFrame(x + 2, z + 2)[0] <= 12) on++;
            }
        }
        assertTrue(on > 20, "the trace is projected: " + on);
    }

    /** Slip dilates a fracture for good; an elastic opening counts only while it gapes, whatever failed last. */
    @Test
    void slipAndOpeningAreKeptApart() {
        double tan = Math.tan(GroundStructure.DILATION_RAD);
        // slipped, then opened in tension and closed again: the dilation stays
        assertEquals(0.1 * tan, GroundStructure.apertureM(0.1, 0.02, false), 1e-15);
        // opened, then slipped: the opening is not dilation
        assertEquals(0.001 * tan + 0.02, GroundStructure.apertureM(0.001, 0.02, true), 1e-15);
        assertEquals(0.001 * tan, GroundStructure.apertureM(0.001, 0.02, false), 1e-15);
    }

    @Test
    void anInflatingBodyBreaksTheGroundOverItsRoof() {
        Broken b = new Broken(new GeoScale(10, 40, 63, 1), BlockKind.ROCK);
        // up to 14 MPa: a few times the rock mass's strength (RockTable)
        for (double p = 2e6; p <= 14e6; p += 2e6) b.update(List.of(new Seismicity.Sphere(7, 0, -600, 0, 200, p)));
        double rim = 0, centre = 0, reach = 0;
        int nRim = 0, nCentre = 0;
        for (int z = -60; z < 60; z += 4) for (int x = -60; x < 60; x += 4) if (b.fractureT(x, z) > 0) reach = Math.max(reach, Math.hypot(x + 2, z + 2));
        assertTrue(reach > 10, "the body broke the rock around it: " + reach + " blocks");
        for (int z = -60; z < 60; z += 4) {
            for (int x = -60; x < 60; x += 4) {
                double t = b.fractureT(x, z), r = Math.hypot(x + 2, z + 2);
                if (!(t > 0)) continue;
                if (r < reach / 2) {
                    centre += Math.log10(t);
                    nCentre++;
                } else {
                    rim += Math.log10(t);
                    nRim++;
                }
            }
        }
        // the ground over the roof and out to the wall is broken. No contrast between them is asserted: the rim had
        // about 0.1 more in log10 while a rule took the conjugate dipping away from an inflating source; since the
        // cascade picks the plane (owner, 2026-12-12) the same columns break, the rim about 0.1 less (−5.35 against
        // −5.23 over the roof)
        assertTrue(nRim > 0 && nCentre > 0, "rim " + nRim + ", centre " + nCentre + " columns");
    }

    @Test
    void identicalRunsGiveIdenticalFields() {
        Broken a = risenDike(), b = risenDike();
        for (int px = -1; px <= 0; px++) {
            for (int pz = -1; pz <= 0; pz++) {
                WaterPatch p = a.patch(px << 8, pz << 8), q = b.patch(px << 8, pz << 8);
                assertArrayEquals(p.fracX, q.fracX);
                assertArrayEquals(p.fracZ, q.fracZ);
                assertArrayEquals(p.fracUp, q.fracUp);
                assertArrayEquals(p.fracTop, q.fracTop);
                assertArrayEquals(p.fracBottom, q.fracBottom);
                assertArrayEquals(p.head, q.head);
            }
        }
    }

    /** A strip of basalt between two lakes along x (380 m and 370 m), no rain, the table in the weathered zone. */
    private static GroundwaterTest.Rig basaltStrip() {
        GroundwaterTest.Rig rig = new GroundwaterTest.Rig(GroundwaterTest.COARSE);
        rig.water.farField = false;
        rig.water.quietM = 0;
        rig.settings.set(Settings.WATER_RAIN_MAX, 0);
        rig.settings.set(Settings.WATER_WEATHERED_DEPTH, 100);
        WaterPatch p = rig.water.claim(0, 0);
        byte basalt = (byte) BlockKind.BASALT.ordinal();
        for (int z = GroundwaterTest.HALF; z < 256; z += 4) {
            for (int x = GroundwaterTest.HALF; x < 256; x += 4) {
                int floor = x < 16 ? 99 : x >= 240 ? 98 : 103, water = x < 16 || x >= 240 ? 1 : 0;
                rig.surface.observe(x, z, floor, water > 0);
                rig.water.observed(x, z, floor, water, basalt);
            }
        }
        rig.run(1e-3);
        for (int i = 0; i < p.cells; i++) {
            if (p.flags[i] != 0) continue;
            p.budget.seatedKg += Groundwater.WATER_DENSITY * p.yield[i] * p.areaM2 * (375 - p.head[i]);
            p.head[i] = 375;
        }
        return rig;
    }

    @Test
    void aFrozenDikeHoldsTheTableHigherOnItsUphillSide() {
        GroundwaterTest.Rig open = basaltStrip(), dammed = basaltStrip();
        // a dike 1 m thick of gabbro's conductivity, along z through the middle of the strip, its tip above the ground
        double k = RockTable.hydraulicConductivity(BlockKind.GABBRO);
        dammed.water.dam(128, 0.5, 128, 255.5, 1 / k, 1000);
        WaterPatch p = dammed.water.patch(0, 0);
        assertTrue(p.damX[5 * 16 + 7] > 0 && p.damX[5 * 16 + 6] == 0 && p.damZ[5 * 16 + 7] == 0, "the faces across the trace, only");
        // T of the saturated basalt: 1e-5 m/s over about 65 m; the relaxation time S L² / (π² T) about 3 years
        double years = 40 * 365.25 * 86400;
        open.run(years);
        dammed.run(years);
        WaterPatch a = open.water.patch(0, 0);
        int row = 5 * 16;
        double openStep = a.head[row + 7] - a.head[row + 8], dammedStep = p.head[row + 7] - p.head[row + 8];
        assertTrue(openStep < 1.5, "without the dike the table falls evenly: " + openStep + " m across the middle");
        assertTrue(dammedStep > 6, "the dike holds it: " + dammedStep + " m across it");
        assertTrue(p.head[row + 7] > a.head[row + 7] + 2, "higher on the uphill side: " + p.head[row + 7] + " against " + a.head[row + 7]);
        assertTrue(p.head[row + 8] < a.head[row + 8] - 2, "lower below it");
        assertTrue(dammed.imbalance() < 1e-9, "water: " + dammed.imbalance());
    }

    @Test
    void lavaRockIsTightInsideAndOpenAtItsEdgesAndRubble() {
        GroundwaterTest.Rig rig = new GroundwaterTest.Rig(GroundwaterTest.FINE);
        // a flow three blocks thick (30 m) over the square 64..192
        rig.water.deposits((x, z, out) -> {
            if (x < 64 || x >= 192 || z < 64 || z >= 192) return 0;
            out[0] = 103;
            out[1] = 100;
            return 1;
        });
        rig.water.claim(0, 0);
        rig.floor(0, 0, 256, 256, 103, 0);
        rig.run(1e-3);
        WaterPatch p = rig.water.patch(0, 0);
        int inside = p.cell(128, 128), edge = p.cell(64, 128), outside = p.cell(32, 128);
        assertFalse(p.lavaEdge[inside]);
        assertTrue(p.lavaEdge[edge] && p.lavaEdge[p.cell(188, 130)]);
        assertTrue(Float.isNaN(p.lavaTop[outside]));
        // three layers: 5 m of clinker on top, 20 m of jointed interior, 5 m of rubble at the base
        assertEquals(GroundStructure.LAVA_RUBBLE_K, rig.water.conductivity(128, 128, 2), 1e-12, "the clinker top");
        assertEquals(GroundStructure.LAVA_INTERIOR_K, rig.water.conductivity(128, 128, 10), 1e-15, "the interior");
        assertEquals(GroundStructure.LAVA_RUBBLE_K, rig.water.conductivity(128, 128, 28), 1e-12, "the base");
        assertEquals(GroundStructure.LAVA_RUBBLE_K, rig.water.conductivity(64, 128, 10), 1e-12, "the front is rubble through");
        // straight up through the flow: rubble and interior in series, the interior decides
        double up = rig.water.pathConductivity(128, 128, 30);
        assertEquals(GroundStructure.LAVA_V_K, up, 1e-3 * up);
        assertTrue(GroundStructure.LAVA_INTERIOR_K > GroundStructure.LAVA_MASSIVE_K, "the cooling joints count");
        assertTrue(rig.water.pathConductivity(64, 128, 30) > 1e4 * up, "the edges are where water gets through");
        // rain goes in through the clinker: all of it, more than the bare rock beside the flow takes, more than the flow's bulk would let in
        WaterPatch q = rig.water.patch(0, 0);
        assertTrue(q.recharge[inside] >= q.recharge[outside], "a flow takes in the rain: " + q.recharge[inside] + " against " + q.recharge[outside]);
        assertTrue(q.recharge[inside] > GroundStructure.LAVA_V_K, "not capped by the flow's bulk: " + q.recharge[inside]);
        // the lava field forgets a cold flow; the cell keeps it while its ground is there
        rig.water.deposits((x, z, out) -> 0);
        rig.water.surfaceChanged(128, 128, 103, 103);
        rig.run(1);
        assertEquals(GroundStructure.LAVA_INTERIOR_K, rig.water.conductivity(128, 128, 10), 1e-15);
    }

    @Test
    void aConduitLeavesAPipeOfBreccia() {
        GroundwaterTest.Rig rig = new GroundwaterTest.Rig(GroundwaterTest.FINE);
        rig.water.claim(0, 0);
        rig.floor(0, 0, 256, 256, 103, 0);
        rig.run(1e-3);
        double before = rig.water.pathConductivity(130, 130, 200);
        rig.water.breccia(130, 130, 15, 500, -2000);
        double after = rig.water.pathConductivity(130, 130, 200);
        assertEquals(GroundStructure.BRECCIA_K, after, 1e-9 * after, "breccia all the way up");
        assertTrue(after > 1e3 * before);
        assertEquals(before, rig.water.pathConductivity(150, 130, 200), 1e-12, "outside its radius the rock is as it was");
    }

    @Test
    void aPatchTakenInPiecesWritesWhatTheWholeWrites() throws Exception {
        Broken b = risenDike();
        b.rig.water.dam(-40, 9, 40, 9, 1e9, 0);
        WaterPatch p = b.patch(0, 0);
        WaterLayer layer = new WaterLayer(b.rig.water, b.rig.domains);
        me.alex4386.typhon.core.store.ByteSink whole = new me.alex4386.typhon.core.store.ByteSink(1 << 12);
        layer.write(p, whole);
        me.alex4386.typhon.core.store.RegionLayer.SnapshotPieces pieces = layer.snapshotInPieces(p);
        int steps = 0;
        while (!pieces.step(me.alex4386.typhon.core.job.StepBudget.ofUnits(1))) steps++;
        assertTrue(steps > 10, "taken in pieces: " + steps);
        me.alex4386.typhon.core.store.ByteSink out = new me.alex4386.typhon.core.store.ByteSink(1 << 12);
        me.alex4386.typhon.core.store.RegionLayer.Payload payload = pieces.payload();
        payload.write(out);
        assertEquals(out.size(), payload.size());
        assertArrayEquals(whole.toByteArray(), out.toByteArray(), "the same bytes, in the same order");
    }

    @Test
    void aPatchReadInPiecesReadsWhatTheWholeReads() throws Exception {
        Broken b = risenDike();
        b.rig.water.dam(-40, 9, 40, 9, 1e9, 0);
        WaterPatch p = b.patch(0, 0);
        WaterLayer layer = new WaterLayer(b.rig.water, b.rig.domains);
        me.alex4386.typhon.core.store.ByteSink whole = new me.alex4386.typhon.core.store.ByteSink(1 << 12);
        layer.write(p, whole);
        byte[] bytes = whole.toByteArray();
        java.io.DataInputStream in = new java.io.DataInputStream(new java.io.ByteArrayInputStream(bytes));
        me.alex4386.typhon.core.store.RegionLayer.Pieces<WaterPatch> pieces = layer.readInPieces(p.key, in);
        int steps = 0;
        while (!pieces.step(me.alex4386.typhon.core.job.StepBudget.ofUnits(97))) steps++;
        assertTrue(steps > 10, "read in pieces: " + steps);
        assertEquals(0, in.available(), "the whole patch is read");
        me.alex4386.typhon.core.store.ByteSink again = new me.alex4386.typhon.core.store.ByteSink(1 << 12);
        layer.write(pieces.region(), again);
        assertArrayEquals(bytes, again.toByteArray(), "the same patch as the whole read");
    }

    @Test
    void theStructureIsSavedWithThePatch() throws Exception {
        Broken b = risenDike();
        b.rig.water.dam(-40, 9, 40, 9, 1e9, 0);
        WaterPatch p = b.patch(0, 0);
        WaterLayer layer = new WaterLayer(b.rig.water, b.rig.domains);
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        layer.write(p, new java.io.DataOutputStream(bytes));
        WaterPatch q = layer.read(p.key, new java.io.DataInputStream(new java.io.ByteArrayInputStream(bytes.toByteArray())));
        assertArrayEquals(p.fracX, q.fracX);
        assertArrayEquals(p.fracUp, q.fracUp);
        assertArrayEquals(p.fracTop, q.fracTop);
        assertTrue(p.damZ[p.cell(8, 4)] > 0);
        assertArrayEquals(p.damZ, q.damZ);
        assertArrayEquals(p.damTopZ, q.damTopZ);
        assertArrayEquals(p.lavaTop, q.lavaTop);
        assertArrayEquals(p.seal, q.seal);
        assertArrayEquals(p.fracPore, q.fracPore);
        assertTrue(p.fracPore[p.cell(0, 0)] > 0, "the fractures' pores");
        // the minerals' ledger and the alteration
        b.rig.water.gas(gas(0, 2e10));
        b.rig.water.deposit(0, 0, 5e5, 0, -100);
        b.rig.water.gasChanged(0, 0);
        bytes.reset();
        layer.write(p, new java.io.DataOutputStream(bytes));
        q = layer.read(p.key, new java.io.DataInputStream(new java.io.ByteArrayInputStream(bytes.toByteArray())));
        assertArrayEquals(p.silicaKg, q.silicaKg);
        assertArrayEquals(p.sealMean, q.sealMean);
        assertArrayEquals(p.sealVar, q.sealVar);
        assertArrayEquals(p.poreM3, q.poreM3);
        assertArrayEquals(p.alteration, q.alteration);
        assertArrayEquals(p.alterBottom, q.alterBottom);
        assertTrue(p.alteration[p.cell(0, 0)] > 0);
    }

    /** Gas that left the same sulfur (kg/m²) and acid dose (ppm·s) everywhere. */
    private static Groundwater.Gas gas(double sulfurKgPerM2, double dosePpmS) {
        return new Groundwater.Gas() {
            @Override
            public double sulfurKgPerM2(int x, int z) {
                return sulfurKgPerM2;
            }

            @Override
            public double acidDosePpmS(int x, int z) {
                return dosePpmS;
            }
        };
    }

    /**
     * Acid gas turns the ground over the water table to clay: {@code 1 − exp(−dose / D)}. The clay is
     * tight, so the ground takes in less rain and a fluid's path up is longer; and it is weak.
     */
    @Test
    void acidTurnsTheGroundOverTheTableToTightWeakClay() {
        GroundwaterTest.Rig rig = new GroundwaterTest.Rig(GroundwaterTest.FINE);
        rig.water.claim(0, 0);
        rig.floor(0, 0, 256, 256, 103, 0);
        rig.settings.set(Settings.WATER_INITIAL_DEPTH, 30);
        rig.run(1e-3);
        double table = rig.water.headM(130, 130), ground = rig.water.structureAt(130, 130).surfaceM;
        assertTrue(ground - table > 5, "a vadose zone: the table " + (ground - table) + " m down");
        double k = rig.water.conductivity(130, 130, 1), path = rig.water.pathConductivity(130, 130, 200);
        rig.water.gas(gas(0, Groundwater.ALTERATION_DOSE_PPM_S));
        rig.water.gasChanged(130, 130);
        double a = rig.water.alteration(130, 130);
        assertEquals(1 - Math.exp(-1), a, 1e-6, "one e-folding dose");
        assertEquals(a, rig.water.alteration(130, 130, ground - 1), 1e-9, "near the ground");
        assertEquals(0, rig.water.alteration(130, 130, table - 1), "not under the table");
        double clay = GroundStructure.CLAY_K;
        assertEquals(Math.pow(k, 1 - a) * Math.pow(clay, a), rig.water.conductivity(130, 130, 1), 1e-6 * k, "clay through the rock: the geometric mean");
        assertTrue(rig.water.pathConductivity(130, 130, 200) < path / 2, "the path up crosses the clay");
        assertEquals(k, rig.water.conductivity(150, 130, 1), 1e-15, "the next column had no acid");

        // weak: the tensile strength (and the cohesion 2T) of the intact rock falls with the share of clay
        StressCells cells = new StressCells(null);
        CrustColumn crust = CrustColumn.uniform(0, BlockKind.ROCK);
        Seismicity strong = new Seismicity(cells, rig.domain.grid, crust, (x, z) -> 0, -64, 0, 0, MU, NU, 0.6, 0.5);
        Seismicity weak = new Seismicity(new StressCells(null), rig.domain.grid, crust, (x, z) -> 0, -64, 0, 0, MU, NU, 0.6, 0.5);
        weak.weakness((x, z, e) -> a);
        List<Seismicity.Body> body = List.of(new Seismicity.Sphere(1, 0.5, -1500, 0.5, 300, 5e6));
        strong.update(body, StepBudget.unlimited(), r -> {});
        weak.update(body, StepBudget.unlimited(), r -> {});
        int compared = 0;
        for (int y = -64; y < 63; y++) {
            double m0 = strong.marginPa(0, y, 0), m1 = weak.marginPa(0, y, 0);
            if (!(m0 == m0) || !(m1 == m1) || !(m0 > 0)) continue;
            assertTrue(m1 < m0, "weaker rock is nearer failure at y " + y + ": " + m1 + " against " + m0);
            compared++;
        }
        assertTrue(compared > 0, "cells over the body were tested");
    }
}
