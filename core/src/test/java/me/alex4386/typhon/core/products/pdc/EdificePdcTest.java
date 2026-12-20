package me.alex4386.typhon.core.products.pdc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.deposit.DepositGround;
import me.alex4386.typhon.core.physics.Column;
import me.alex4386.typhon.core.physics.EruptionClassifier;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.plumbing.AgedProducts;
import me.alex4386.typhon.core.plumbing.Plumbing;
import me.alex4386.typhon.core.products.AshGround;
import me.alex4386.typhon.core.products.Edifice;
import me.alex4386.typhon.core.products.Tephra;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

/**
 * The collapse of an eruption that ran inside a sprint (products P11c): the edifice hands its record's density currents to
 * the dense-layer phases, which run them over the cone as phases of {@link Tephra#PHASE_S} and book PDC deposits. The
 * edifice's and the currents' books close, and runs repeat bit for bit whatever the workers.
 */
class EdificePdcTest {
    static final long UID = PdcApplyTest.UID;
    /** The record's collapse (kg of solids) over half an hour: three phases. */
    static final double PDC_KG = 2e8, DURATION_S = 1800;

    static final class Run {
        final PdcApplyTest.Rig rig;
        final Edifice edifice;

        Run(Executor workers) {
            rig = new PdcApplyTest.Rig(workers);
            edifice = new Edifice(new AshGround(null), null, null, new Edifice.World() {
                @Override
                public double clockS() {
                    return rig.clock;
                }

                @Override
                public Column.Air air(int x, int ventY, int z) {
                    return Column.Air.standard(PdcApplyTest.SCALE.elevationM(ventY + 1));
                }

                @Override
                public double airC(int x, int z) {
                    return 15;
                }

                @Override
                public double sinSlope(int x, int z) {
                    return 0;
                }
            });
            edifice.pdc(rig.pdc);
            rig.clock = 50_000;
        }

        /** Hands a record over, then runs the clock on until it is all booked. */
        void build() {
            build(() -> {});
        }

        /** {@link #build}, with something done before each step (a stalled worker released). */
        void build(Runnable beforeStep) {
            double[] perKg = new double[Pdc.WEIGHTS];
            perKg[Pdc.W_HEIGHT] = 300;
            perKg[Pdc.W_TEMP] = 800;
            perKg[Pdc.W_DENSITY] = 1500;
            perKg[Pdc.W_HEAT] = 1200;
            perKg[Pdc.W_SILICA] = 62;
            perKg[Pdc.W_LAPILLI] = 0.3;
            Plumbing.AgedEruption e = new Plumbing.AgedEruption(1e9, PDC_KG / 2400, EruptionClassifier.Style.PELEAN, "main", 0, 100, 0, 62, 0, 0, 0, 0,
                    PDC_KG, 0, 0, 300, DURATION_S, true);
            assertTrue(edifice.ready(UID));
            edifice.build(UID, new AgedProducts(e, 10, 900, 2400, new VentOutput(), Double.NaN, Double.NaN, null, perKg), PdcApplyTest.SCALE, null);
            assertFalse(edifice.ready(UID), "the next record waits for this one's currents");
            for (int i = 0; i < 100_000 && !edifice.ready(UID); i++) {
                rig.clock += 30;
                beforeStep.run();
                rig.step();
            }
        }

        /** The PDC layers the ledger lists around the vent: per column, each layer's kind, thickness, temperature and time. */
        List<String> layers() {
            List<String> out = new ArrayList<>();
            for (int x = -160; x < 160; x++) {
                for (int z = -160; z < 160; z++) {
                    DepositGround.Column g = rig.ledger.stored(x, (int) Math.floor(rig.surfaceY(x, z)) - 1, z);
                    if (g == null) continue;
                    StringBuilder b = new StringBuilder(x + "," + z);
                    for (int l = 0; l < g.layers(); l++) {
                        b.append('|').append(g.source(l)).append(' ').append(g.kind(l)).append(' ').append(Float.floatToIntBits(g.thicknessM(l))).append(' ')
                                .append(Float.floatToIntBits(g.depositedC(l))).append(' ').append(Double.doubleToLongBits(g.depositedAtS(l)));
                    }
                    out.add(b.toString());
                }
            }
            return out;
        }
    }

    @Test
    void anAgedRecordsCollapseLaysDensityCurrentDepositsAndTheBooksClose() {
        Run run = new Run(Runnable::run);
        run.build();
        Edifice e = run.edifice;
        Pdc p = run.rig.pdc;
        assertTrue(run.edifice.ready(UID) && !p.busy(), "all of it was released, solved and booked");
        // the edifice: handed = bombs + ash + lava + density currents + ash without a column, nothing left unbuilt
        assertEquals(PDC_KG, e.handedKg, 1e-9 * PDC_KG);
        assertEquals(e.handedKg, e.bombKg + e.ashKg + e.lavaKg + e.pdcKg + e.noColumnKg, 1e-9 * PDC_KG, "handed = by product");
        assertEquals(PDC_KG, e.pdcKg, 1e-9 * PDC_KG, "the record's collapse went to the density currents");
        assertEquals(0, e.noColumnKg);
        // the currents took it all, in phases of PHASE_S, and every kilogram is accounted for
        assertEquals(PDC_KG, p.agedKg, 1e-9 * PDC_KG);
        assertEquals(PDC_KG, p.collapsedKg, 1e-9 * PDC_KG);
        assertEquals((long) Math.ceil(DURATION_S / Tephra.PHASE_S), p.phases, "phases of PHASE_S");
        assertEquals(0, p.phasesMerged, "released one at a time: none waits to merge");
        assertEquals(p.phases, p.flows);
        run.rig.assertBooksClose();
        assertEquals(0, p.inFlightKg(), 1e-9 * PDC_KG, "nothing left in flight");
        // on the ground: the dense layer's own and what settled from the surge it made (products P12b split the book)
        assertTrue(p.bookedKg + p.surgeBookedKg > 0.5 * PDC_KG, "most of it rests on the cone and around it: " + p.bookedKg + " dense, "
                + p.surgeBookedKg + " from the surge");
        // the ledger lists the deposit as PDC, booked within the eruption's time
        List<String> layers = run.layers();
        assertFalse(layers.isEmpty(), "deposit columns around the vent");
        int pdcLayers = 0;
        double first = Double.POSITIVE_INFINITY, last = Double.NEGATIVE_INFINITY;
        for (int x = -160; x < 160; x++) {
            for (int z = -160; z < 160; z++) {
                DepositGround.Column g = run.rig.ledger.stored(x, (int) Math.floor(run.rig.surfaceY(x, z)) - 1, z);
                if (g == null) continue;
                for (int l = 0; l < g.layers(); l++) {
                    assertEquals(DepositGround.Source.PDC, g.source(l));
                    first = Math.min(first, g.depositedAtS(l));
                    last = Math.max(last, g.depositedAtS(l));
                    pdcLayers++;
                }
            }
        }
        assertTrue(pdcLayers > 0);
        double handedAt = 50_000;
        // a layer keeps the time of its latest part: none before the eruption began, the last phase's after it began
        assertTrue(first >= handedAt - DURATION_S, "nothing before the eruption: " + first);
        assertTrue(last > handedAt - DURATION_S + 2 * Tephra.PHASE_S && last <= handedAt + Pdc.MAX_FLOW_S, "the last phase's deposit: " + last);
        System.out.printf("aged collapse %.4g kg in %d phases: booked %.4g, left %.4g, unsettled %.4g; %d cells, %d columns, %d layers; %.3g J%n", p.collapsedKg,
                p.phases, p.bookedKg, p.leftKg, p.unsettledKg, p.cellsBooked, layers.size(), pdcLayers, p.heatJ);
    }

    @Test
    void twoRunsBookTheSameLayersWhateverTheWorkers() {
        Run a = new Run(Runnable::run);
        a.build();
        // a worker released only at the start of each step: every result comes back a step after it was asked for
        PdcApplyTest.Stalled stalled = new PdcApplyTest.Stalled();
        Run b = new Run(stalled);
        b.build(stalled::release);
        assertTrue(b.rig.pdc.flows == a.rig.pdc.flows && a.rig.pdc.flows > 1);
        assertEquals(a.layers(), b.layers(), "the ledger's PDC layers bit for bit");
        assertEquals(a.rig.pdc.bookedKg, b.rig.pdc.bookedKg, 0);
        assertEquals(a.rig.pdc.surgeBookedKg, b.rig.pdc.surgeBookedKg, 0);
        assertEquals(a.rig.pdc.heatJ, b.rig.pdc.heatJ, 0);
        Run c = new Run(Runnable::run);
        c.build();
        assertEquals(a.layers(), c.layers(), "and again");
    }
}
