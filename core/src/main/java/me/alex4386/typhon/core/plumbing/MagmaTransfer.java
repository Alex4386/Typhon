package me.alex4386.typhon.core.plumbing;

/**
 * Magma moving through a molten dike between two bodies: the exact pairwise relaxation of the
 * hephaestus model, stable at any step.
 */
public final class MagmaTransfer {
    private MagmaTransfer() {}

    /** Conductance of a slot of opening w and breadth l over a length L (m³/s per Pa): w³ l / (12 η L). */
    public static double slotConductance(double openingM, double breadthM, double viscosityPaS, double lengthM) {
        return openingM * openingM * openingM * breadthM / (12 * viscosityPaS * Math.max(1, lengthM));
    }

    /**
     * Volume that flows from the higher to the lower pressure in {@code dtS} (m³, signed like the
     * pressure difference): |ΔP₀| (1 − exp(−C (1/S_f + 1/S_t) Δt)) / (1/S_f + 1/S_t), S = V β the
     * capacity of each side.
     */
    public static double moved(double pressureDifferencePa, double conductance, double capacityFrom, double capacityTo, double dtS) {
        double stiffness = 1 / capacityFrom + 1 / capacityTo;
        return pressureDifferencePa * -Math.expm1(-conductance * stiffness * dtS) / stiffness;
    }
}
