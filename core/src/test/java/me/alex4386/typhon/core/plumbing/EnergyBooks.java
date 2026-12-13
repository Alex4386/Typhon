package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.heat.HeatBudget;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The energy books of a plumbing rig, which the {@code PlumbingEnergy*Test} classes hold to close,
 * exact and coarse: the enthalpy that came in (supplied, from 0 °C) equals what the source and the
 * sheets hold, what left (erupted, breached, removed), and the heat the field
 * gained from the plumbing, with the rock that intruded magma pushed aside ({@code displaced}) and
 * that closed in where magma left ({@code refilled}). The field's side is read from its own books.
 */
final class EnergyBooks {
    private EnergyBooks() {
    }

    /**
     * Share of what came in that the books may miss. They close to about 1e-9 here; what is left is the
     * bisection of a pool's mean temperature (1e-6 K) and changes of a pool's composition between two
     * refreshes, which move the enthalpy its elastic excess is held at.
     */
    static final double TOLERANCE = 1e-5;

    /** In, out, held, field and the rock rows of one rig (J). */
    record Books(double in, double out, double held, double field, double rock) {
        double gap() {
            return in - out - held - field - rock;
        }
    }

    static Books books(PlumbingRig rig) {
        Plumbing p = rig.plumbing;
        MagmaBudget b = p.budget();
        int h = MagmaBudget.ENTHALPY;
        double in = b.get(MagmaBudget.SUPPLIED, h) + b.get(MagmaBudget.MANUAL_IN, h) + b.get(MagmaBudget.HELD_IN, h);
        double out = b.get(MagmaBudget.ERUPTED, h) + b.get(MagmaBudget.HELD_OUT, h) + b.get(MagmaBudget.BREACHED, h) + b.get(MagmaBudget.REMOVED, h);
        double held = p.source().storedM3 * rig.world.cells.enthalpyJPerM3(p.site().supply);
        for (Dike d : p.dikes()) held += d.enthalpyJ;
        for (Sill s : p.sills()) held += s.enthalpyJ;
        for (CavityFlow f : p.flows()) held += f.enthalpyJ;
        for (Sheet s : p.handingOver()) held += s.enthalpyJ;
        for (Reservoir r : rig.world.finder.reservoirs) {
            if (r.ownerUid != p.uid) continue;
            held += r.excessM3 * rig.world.cells.enthalpyJPerM3(r.magma) + r.pendingJ;
        }
        if (p.coarseExcessM3 != 0) held += p.coarseExcessM3 * rig.world.cells.enthalpyJPerM3(p.coarseExcessMagma);
        HeatBudget heat = rig.heat.budget;
        // what the plumbing gave the field and took from it; a cell that takes the magma's law changes what the
        // field holds by materialJ, which is the field's own relabel and not a flow of the plumbing
        double field = heat.sourceJ + heat.rejectedJ - heat.takenJ;
        double rock = b.get(MagmaBudget.DISPLACED, h) - b.get(MagmaBudget.REFILLED, h);
        return new Books(in, out, held, field, rock);
    }

    static void closes(PlumbingRig rig, String when, double tolerance) {
        Books k = books(rig);
        System.out.printf("%s: in %.6e out %.6e held %.6e field %.6e rock %.6e gap %.3e%n", when, k.in(), k.out(), k.held(), k.field(), k.rock(), k.gap() / k.in());
        assertTrue(k.in() > 0, when + ": nothing came in");
        assertEquals(0, k.gap() / k.in(), tolerance, when + ": the energy does not close");
    }
}
