package me.alex4386.typhon.core.plumbing;

import com.google.gson.JsonObject;
import me.alex4386.typhon.core.field.PhaseModel;
import me.alex4386.typhon.core.physics.Magma;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Metals through settling, saturation, fluid loss and eruption (steps 10 and 11 of the palette note). */
class SegregationTest {
    // ---- the saturation functions ----

    @Test
    void scssIsThatOfBasaltAndFallsInAWetAndesite() {
        double morb = PhaseModel.scssWt(1200, 1e8, 50.5, 10.4 * 0.84, 7.6, 0.2);
        assertTrue(morb > 0.10 && morb < 0.20, "MORB at 1200 °C holds 1000–2000 ppm S as sulfide: " + morb);
        double andesite = PhaseModel.scssWt(1000, 2e8, 60, 5.5, 3.5, 3);
        assertTrue(andesite < 0.06, "a wet andesite holds a few hundred ppm: " + andesite);
        assertTrue(PhaseModel.scssWt(1100, 1e8, 50.5, 8, 7, 0.2) < PhaseModel.scssWt(1200, 1e8, 50.5, 8, 7, 0.2), "colder holds less");
        assertTrue(PhaseModel.scssWt(1200, 1e8, 50.5, 6, 7, 0.2) < PhaseModel.scssWt(1200, 1e8, 50.5, 10, 7, 0.2), "less FeO holds less");
    }

    @Test
    void sulfateAndFerricIronFollowTheOxygenFugacity() {
        assertEquals(0.5, PhaseModel.sulfateFraction(1.05), 1e-12, "half sulfate at FMQ + 1.05 (Jugo et al. 2010)");
        assertTrue(PhaseModel.sulfateFraction(0) < 0.02 && PhaseModel.sulfateFraction(2) > 0.98);
        assertEquals(0.16, Segregation.ferricShare(0.1), 1e-12, "MORB's Fe3+/ΣFe");
        assertEquals(1.3, PhaseModel.dfmqOfFerricRatio(PhaseModel.ferricRatio(1.3)), 1e-9);
        double nFe = 0.13, nS = 0.003, cap = Segregation.capacity(nFe, nS, 0.7);
        assertEquals(0.7, Segregation.solveDfmq(nFe, nS, cap), 1e-9, "the redox budget gives back its fO2");
    }

    @Test
    void tiMagnetiteIsRicherInUlvospinelWhereTheMeltIsReduced() {
        assertEquals(0.5, Segregation.ulvospinel(0), 0.05, "about half ulvöspinel at FMQ");
        assertTrue(Segregation.ulvospinel(-1) > Segregation.ulvospinel(0));
        assertTrue(Segregation.ulvospinel(2.5) < 0.1, "near-pure magnetite in an oxidised melt");
    }

    private static Segregation.Melt basalt(double feoWt, double dfmq) {
        Segregation.Melt m = new Segregation.Melt();
        m.silicaWt = 50.5;
        m.waterWt = 0.2;
        m.feoWt = feoWt;
        m.mgoWt = 7.6;
        m.sulfurWt = 0.1;
        m.crPpm = 250;
        m.pressurePa = 1e8;
        m.fo2Dfmq = dfmq;
        return m;
    }

    /** The highest temperature (1 °C steps) at which a fresh melt of this FeO and fO2 grows Ti-magnetite. */
    private static double magnetiteSaturationC(double feoWt, double dfmq) {
        for (double t = 1300; t >= 900; t -= 1) {
            Segregation.Melt m = basalt(feoWt, dfmq);
            m.temperatureC = t;
            if (Segregation.magnetite(m, 0, false).massKg > 0) return t;
        }
        return Double.NaN;
    }

    /**
     * The anchors of {@link PhaseModel#magnetiteProduct} hold as the melt sees them: the ferrobasalt of
     * Toplis &amp; Carroll (12.8 wt% FeOt at FMQ) saturates near 1100 °C, and plain MORB (Magma.Metals.BASALT,
     * FMQ + 0.1) not within 100 °C of its liquidus: it needs strong Fe enrichment first.
     */
    @Test
    void magnetiteSaturatesAtItsAnchorsAndNotNearTheLiquidusOfPlainBasalt() {
        double ferrobasalt = magnetiteSaturationC(12.8, 0);
        assertEquals(1100, ferrobasalt, 30, "ferrobasalt at FMQ");
        double morb = magnetiteSaturationC(Magma.Metals.BASALT.feoWt(), 0.1), liquidus = PhaseModel.liquidusC(50.5, 0.2);
        assertTrue(morb < liquidus - 100, "MORB saturates at " + morb + " °C, liquidus " + liquidus + " °C");
    }

    /** Ti-magnetite grown at any u and dissolved again gives back the Fe3+ it took: the fO2 comes back. */
    @Test
    void tiMagnetiteDissolvesAsItGrew() {
        for (double dfmq : new double[] {-1, 0, 1.5}) {
            Segregation.Melt m = basalt(14, dfmq);
            m.temperatureC = 1000;
            double feo = m.feoWt;
            MetalPhase ox = Segregation.magnetite(m, 0, false);
            assertTrue(ox.massKg > 0, "oxide grows at FMQ " + dfmq);
            double[] f = Segregation.oxideFormula(ox);
            assertEquals(Segregation.ulvospinel(dfmq), f[1], 1e-6, "u read back from mass and Fe");
            // heated past saturation, all of it dissolves again
            m.temperatureC = 1300;
            MetalPhase back = Segregation.magnetite(m, -f[0] * 100, f[1], false);
            assertEquals(-ox.massKg, back.massKg, 1e-9 * ox.massKg);
            assertEquals(feo, m.feoWt, 1e-9, "Fe back");
            assertEquals(dfmq, m.fo2Dfmq, 1e-6, "Fe3+ back at FMQ " + dfmq);
        }
    }

    private static Segregation.Melt arcAndesite() {
        Segregation.Melt m = new Segregation.Melt();
        m.silicaWt = 60;
        m.waterWt = 3;
        m.feoWt = 9;
        m.mgoWt = 3;
        m.sulfurWt = 0.1;
        m.clWt = 0.1;
        m.niPpm = 30;
        m.crPpm = 50;
        m.cuPpm = 100;
        m.auPpb = 2;
        m.pgePpb = 1;
        m.pressurePa = 2e8;
        m.fo2Dfmq = 1.5;
        return m;
    }

    /**
     * The magnetite crisis (Jenner et al. 2010): an oxidised melt cooling in a closed body grows
     * magnetite, which takes Fe3+; its fO2 falls, sulfate turns to sulfide, and sulfide saturates and
     * strips Cu. Held at its fO2, the same melt reaches sulfide saturation later, or not at all.
     */
    @Test
    void magnetiteMakesAnOxidisedMeltSaturateInSulfide() {
        Segregation.Melt closed = arcAndesite(), held = arcAndesite();
        double firstOxide = Double.NaN, firstSulfide = Double.NaN, heldSulfide = Double.NaN, fo2AtSulfide = Double.NaN, sulfateBefore = Double.NaN;
        for (double t = 1150; t >= 950; t -= 5) {
            closed.temperatureC = held.temperatureC = t;
            boolean oxide = Segregation.magnetite(closed, 0, false).massKg > 0;
            if (oxide && firstOxide != firstOxide) {
                firstOxide = t;
                sulfateBefore = PhaseModel.sulfateFraction(1.5);
            }
            if (firstOxide != firstOxide)
                assertTrue(closed.sulfurWt < closed.saturationSWt(), "no sulfide before the oxide: the sulfate keeps S in the melt");
            if (Segregation.sulfide(closed, false).massKg > 0 && firstSulfide != firstSulfide) {
                firstSulfide = t;
                fo2AtSulfide = closed.fo2Dfmq;
            }
            Segregation.magnetite(held, 0, true);
            if (Segregation.sulfide(held, true).massKg > 0 && heldSulfide != heldSulfide) heldSulfide = t;
        }
        assertTrue(firstOxide > firstSulfide, "magnetite first (" + firstOxide + " °C), sulfide after (" + firstSulfide + " °C)");
        assertTrue(fo2AtSulfide < 1.5 - 0.3, "the fO2 fell: FMQ " + fo2AtSulfide);
        assertTrue(PhaseModel.sulfateFraction(fo2AtSulfide) < sulfateBefore, "sulfate turned to sulfide");
        assertTrue(!(heldSulfide >= firstSulfide), "held at its fO2 it saturates later: " + heldSulfide + " against " + firstSulfide);
        assertTrue(closed.cuPpm < 0.8 * 100, "the sulfide took Cu: " + closed.cuPpm);
    }

    @Test
    void theFluidTakesMoreCopperWhenItCarriesMoreChlorine() {
        Segregation.Melt poor = arcAndesite(), rich = arcAndesite();
        poor.clWt = 0.02;
        rich.clWt = 0.3;
        MetalPhase a = Segregation.fluid(poor, 0.02), b = Segregation.fluid(rich, 0.02);
        assertTrue(b.cuKg > 3 * a.cuKg, "Cu " + a.cuKg + " against " + b.cuKg);
        assertEquals(100 - b.cuKg * 1e6, rich.cuPpm, 1e-9, "the melt lost what the fluid took");
        assertEquals(0.3 - b.clKg * 100, rich.clWt, 1e-12);
    }

    /** F partitions into the fluid far less than Cl (D below 1 against about 10): it stays in the melt, and its mass is kept. */
    @Test
    void theFluidTakesLittleFluorine() {
        Segregation.Melt m = arcAndesite();
        m.clWt = 0.1;
        m.fWt = 0.1;
        MetalPhase out = Segregation.fluid(m, 0.02);
        assertTrue(out.fKg > 0 && out.fKg < 0.1 * out.clKg, "F " + out.fKg + " against Cl " + out.clKg);
        assertEquals(0.1, m.fWt + out.fKg * 100, 1e-12, "the melt lost what the fluid took");
        assertEquals(0.1, m.clWt + out.clKg * 100, 1e-12);
    }

    // ---- a body ----

    private static PlumbingRig rig() {
        return new PlumbingRig().crust(-1500).observe(40).dynamics(0, 1e10);
    }

    private static Reservoir body(PlumbingRig rig) {
        rig.plumbing.intrude(Plumbing.Intrusion.SILL, 1.5e7, 300);
        for (int i = 0; i < 400 && rig.plumbing.reservoirs().isEmpty(); i++) rig.tick(60);
        assertFalse(rig.plumbing.reservoirs().isEmpty(), "a body formed");
        rig.run(3, 60);
        return rig.plumbing.reservoirs().get(0);
    }

    /** FeO, Ni, Cr, Cu, Au (as kept per cell) times volume, and Pt + Pd, Cl and F. */
    private static double[] perVolume(Magma.Metals m, double v) {
        return new double[] {m.feoWt() * v, m.niPpm() * v, m.crPpm() * v, m.cuPpm() * v, m.auPpb() * v, m.pgePpb() * v, m.clWt() * v, m.fWt() * v};
    }

    @Test
    void settlingPartitionsTheMetalsAndLosesNone() {
        PlumbingRig rig = rig();
        Reservoir r = body(rig);
        r.magma = r.magma.withTemperature(r.magma.temperatureC(), 0.2);
        double[] before = perVolume(r.magma.metals(), r.volumeM3);
        double volume = r.volumeM3;
        r.settledM3 = 0.4 * 0.25 * volume;
        rig.world.settle(r, 6);
        assertTrue(r.volumeM3 < volume, "cells became cumulate");
        double[] after = perVolume(r.magma.metals(), r.volumeM3);
        int[] at = new int[3];
        double cumulateNi = 0, cumulateCu = 0, cumulateV = 0;
        for (int c = 0; c < r.cells(); c++) {
            MagmaCells.Section sec = r.sections[c];
            int i = r.cells[c];
            if ((sec.flags[i] & MagmaCells.CUMULATE) == 0) continue;
            ReservoirFinder.position(r, c, at);
            double v = sec.m[i] * sec.domain.grid.volumeM3(at[1]);
            double[] cell = perVolume(sec.metals(i, Magma.Metals.BASALT), v);
            for (int k = 0; k < 5; k++) after[k] += cell[k];
            cumulateNi += cell[1];
            cumulateCu += cell[3];
            cumulateV += v;
        }
        for (int k = 0; k < 8; k++) assertEquals(before[k], after[k], 1e-6 * Math.abs(before[k]), "metal " + k + " is kept");
        assertTrue(cumulateNi / cumulateV > r.magma.metals().niPpm(), "olivine takes Ni into the cumulate");
        assertTrue(cumulateCu / cumulateV < r.magma.metals().cuPpm(), "Cu stays in the melt");
        assertEquals(before[5], r.magma.metals().pgePpb() * r.volumeM3, 1e-6 * before[5], "Pt + Pd go to a cumulate only through sulfide: the pool keeps them");
    }

    private static double[] kg(MetalPhase... phases) {
        double[] sum = new double[9];
        for (MetalPhase p : phases) {
            sum[0] += p.feKg;
            sum[1] += p.niKg;
            sum[2] += p.crKg;
            sum[3] += p.cuKg;
            sum[4] += p.auKg;
            sum[5] += p.pgeKg;
            sum[6] += p.sKg;
            sum[7] += p.clKg;
            sum[8] += p.fKg;
        }
        return sum;
    }

    private static double[] held(Reservoir r) {
        return kg(Segregation.contents(r.magma, (r.volumeM3 + r.excessM3) * r.magma.density()), r.sulfideSuspended, r.oxideSuspended, r.sulfide,
                r.oxide, r.fluid, r.erupted);
    }

    /** An oxidised andesite in a body: magnetite, then sulfide, separate and settle; part of it erupts. No metal is made or lost. */
    @Test
    void saturationSettlingAndEruptionKeepTheMetals() {
        PlumbingRig rig = rig();
        Reservoir r = body(rig);
        r.excessM3 = 0;
        Magma.Metals arc = new Magma.Metals(9, 3, 30, 50, 100, 2, 1, 0.1, 0.05, 1.5);
        r.magma = new Magma(60, 1000, 3, 0, 0.1, 0.2, arc);
        double[] before = held(r);
        for (int i = 0; i < 30; i++) Segregation.step(r, r.lithostaticPa, 86400, 1e6, 0.002);
        assertTrue(r.oxide.massKg > 0, "magnetite settled");
        assertTrue(r.sulfide.massKg > 0, "sulfide settled");
        assertTrue(r.fluid.cuKg > 0, "the fluid took Cu");
        // C_sul / C_melt = D R / (R + D), at least D / 2 where R ≥ D, as for this batch
        assertTrue(r.sulfide.cuKg / r.sulfide.massKg > 0.5 * Partition.SULFIDE_CU * r.magma.metals().cuPpm() * 1e-6, "the sulfide is rich in Cu");
        double[] mid = held(r);
        assertTrue(r.fluid.fKg > 0 && r.fluid.clKg > 0, "the fluid took Cl and F");
        for (int k = 0; k < 9; k++) assertEquals(before[k], mid[k], 1e-9 * Math.abs(before[k]), "element " + k + " through saturation");
        double out = 0.2 * r.volumeM3;
        r.excessM3 -= out;
        r.withdraw(out, null);
        assertTrue(r.erupted.cuKg > 0);
        double[] after = held(r);
        for (int k = 0; k < 9; k++) assertEquals(before[k], after[k], 1e-9 * Math.abs(before[k]), "element " + k + " through eruption");
    }

    /** Basalt below its SCSS and its magnetite product separates nothing, so nothing segregates and no floor is left. */
    @Test
    void barrenBasaltSegregatesNothing() {
        PlumbingRig rig = rig();
        Reservoir r = body(rig);
        rig.run(40, 600);
        r = rig.plumbing.reservoirs().get(0);
        Segregation.Melt melt = Segregation.Melt.of(r.magma, r.lithostaticPa);
        assertTrue(melt.sulfurWt < melt.saturationSWt(), "undersaturated: " + melt.sulfurWt + " < " + melt.saturationSWt());
        assertTrue(r.sulfide.empty() && r.sulfideSuspended.empty() && r.oxide.empty() && r.oxideSuspended.empty(), "nothing separated");
    }

    @Test
    void meltedWallRockBringsTheMetalsAndSulfurOfTheCrust() {
        PlumbingRig rig = rig();
        Reservoir r = body(rig);
        MagmaCells.Section sec = r.sections[0];
        int i = r.cells[0];
        double m = sec.m[i], cu = sec.cu[i], s = sec.sulfur[i], add = 0.25;
        double rockS = PlumbingWorld.assimilate(sec, i, m, add, Segregation.UPPER_CRUST_SILICA);
        assertEquals(0.0621, rockS, 1e-9, "upper crust S (Rudnick & Gao 2003)");
        assertEquals((cu * m + 28 * add) / (m + add), sec.cu[i], 1e-3, "upper crust Cu");
        assertEquals((s * m + rockS * add) / (m + add), sec.sulfur[i], 1e-6);
        assertEquals(8.57, Segregation.crust(45, 0).feoWt(), 1e-9, "rock of basalt's silica: the lower crust's, held at the end");
    }

    /**
     * Sill basalt that melts and takes up S-bearing felsic crust: the silica it gains and the FeO it
     * loses lower its SCSS, the S of the crust is added, and the heat that melting the rock took cools
     * it (to 1100 °C here, less than the full cost of heating and melting that much rock from cold).
     * Sulfide separates and settles to the floor. The same body without the crust does not saturate.
     */
    @Test
    void assimilatingSulfurBearingCrustMakesASulfideFloor() {
        PlumbingRig rig = rig(), control = rig();
        Reservoir r = body(rig), plain = body(control);
        double share = 0.6;
        for (int c = 0; c < r.cells(); c++) {
            MagmaCells.Section sec = r.sections[c];
            int i = r.cells[c];
            double m = sec.m[i], add = share * m;
            PlumbingWorld.assimilate(sec, i, m, add, Segregation.UPPER_CRUST_SILICA);
            sec.silica[i] = (float) ((sec.silica[i] * m + Segregation.UPPER_CRUST_SILICA * add) / (m + add));
            sec.flags[i] &= ~MagmaCells.POOLED;
            int[] at = new int[3];
            ReservoirFinder.position(r, c, at);
            var kind = rig.heat.material(at[0], at[1], at[2]);
            double t = rig.heat.temperatureC(at[0], at[1], at[2]);
            rig.heat.addJ(at[0], at[1], at[2], sec.domain.grid.volumeM3(at[1]) * (rig.heat.enthalpyJPerM3(kind, 1100) - rig.heat.enthalpyJPerM3(kind, t)));
        }
        r.stale = true;
        for (int k = 0; k < 40; k++) {
            rig.tick(3600);
            control.tick(3600);
        }
        r = rig.plumbing.reservoirs().get(0);
        plain = control.plumbing.reservoirs().get(0);
        assertTrue(r.sulfide.massKg > 0, "a sulfide floor: " + r.sulfide.massKg + " kg; pool " + r.magma);
        assertTrue(r.sulfide.cuKg > 0 && r.sulfide.niKg > 0 && r.sulfide.feKg > 0);
        assertTrue(plain.sulfide.empty() && plain.sulfideSuspended.empty(), "plain basalt stays undersaturated");
    }

    @Test
    void phasesSurviveTheJson() throws IOException {
        Reservoir r = new Reservoir(5);
        r.sulfide.massKg = 1e6;
        r.sulfide.cuKg = 3e4;
        r.oxideSuspended.feKg = 2e5;
        r.fluid.clKg = 4e3;
        r.fluid.fKg = 5e2;
        r.floorX = 3;
        r.floorY = -40;
        r.floorZ = -7;
        JsonObject o = r.toJson();
        Reservoir back = Reservoir.fromJson(o);
        assertEquals(r.sulfide.toJson(), back.sulfide.toJson());
        assertEquals(r.oxideSuspended.toJson(), back.oxideSuspended.toJson());
        assertEquals(5e2, back.fluid.fKg);
        assertEquals(-40, back.floorY);
    }

    /** Booked ore that a new body melts before it is written goes back into its melt: no metal is lost. */
    @Test
    void aRemeltedFloorReturnsItsMetals() {
        PlumbingRig rig = rig();
        Reservoir r = body(rig);
        r.excessM3 = 0;
        MetalPhase sulfide = new MetalPhase(), oxide = new MetalPhase();
        sulfide.massKg = 1e6;
        sulfide.sKg = 3.6e5;
        sulfide.feKg = 5.4e5;
        sulfide.cuKg = 1e5;
        sulfide.niKg = 0;
        // Ti-magnetite of u = 0.5: 2e6 kg is 2e6 / 227.56 formula units of 2.5 Fe and 1 Fe3+ each
        double units = 2e6 / (0.5 * Partition.MAGNETITE + 0.5 * Partition.ULVOSPINEL);
        oxide.massKg = 2e6;
        oxide.feKg = 2.5 * units * Partition.FE;
        double[] before = held(r), phases = kg(sulfide, oxide);
        double fo2 = r.magma.metals().fo2Dfmq();
        Segregation.redissolve(r, r.lithostaticPa, sulfide, oxide);
        double[] after = held(r);
        for (int k = 0; k < 7; k++) assertEquals(before[k] + phases[k], after[k], 1e-6 * Math.max(1, before[k] + phases[k]), "element " + k);
        assertTrue(r.magma.metals().fo2Dfmq() > fo2, "magnetite brings Fe3+");
        double[] f = Segregation.oxideFormula(oxide);
        assertEquals(units, f[0], 1e-6 * units);
        assertEquals(0.5, f[1], 1e-9, "the oxide brings back one Fe3+ per formula, not two");
    }
}
