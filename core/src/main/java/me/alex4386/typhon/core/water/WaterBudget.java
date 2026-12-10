package me.alex4386.typhon.core.water;

/**
 * Where the groundwater of one patch came from and went, in kilograms, kept in double. Storage is
 * counted as ρ × specific yield × area × head over the cells whose head is free; a cell held at a
 * level (surface water, a flooded cave, a column nobody has seen) stores nothing and is a boundary.
 * {@link #expectedKg} against {@code Groundwater.storedKg} closes to the precision of double.
 */
public final class WaterBudget {
    /** What a withdrawal is booked as. */
    public enum Use { BOILING, CONDUIT, POOL }

    /** Storage that came or went without a flow: the first heads of a patch, a cell that became free or fixed, a specific yield that an observation changed. */
    public double seatedKg;
    /** Recharge from precipitation. */
    public double rainKg;
    /** Net inflow from cells held at a water level: surface water and flooded caves. */
    public double fixedKg;
    /** Net inflow from ground the simulation does not hold: columns never observed, and what lies beyond a patch without a neighbour. */
    public double edgeKg;
    /** Net inflow across the faces to neighbouring patches. */
    public double faceKg;
    /** Left the ground as steam. */
    public double boiledKg;
    /** Flowed into a volcanic conduit. */
    public double conduitKg;
    /** Seeped out where the head reached the ground surface. */
    public double springKg;
    /** Taken for the water blocks of hot springs and geysers. */
    public double poolsKg;

    /** What the free cells of the patch should store. */
    public double expectedKg() {
        return seatedKg + rainKg + fixedKg + edgeKg + faceKg - boiledKg - conduitKg - springKg - poolsKg;
    }

    /** Everything that ever flowed, without sign: what an imbalance is measured against. */
    public double flowsKg() {
        return Math.abs(seatedKg) + Math.abs(rainKg) + Math.abs(fixedKg) + Math.abs(edgeKg) + Math.abs(faceKg) + boiledKg + conduitKg
                + springKg + poolsKg;
    }

    void add(WaterBudget other) {
        seatedKg += other.seatedKg;
        rainKg += other.rainKg;
        fixedKg += other.fixedKg;
        edgeKg += other.edgeKg;
        faceKg += other.faceKg;
        boiledKg += other.boiledKg;
        conduitKg += other.conduitKg;
        springKg += other.springKg;
        poolsKg += other.poolsKg;
    }

    void write(java.io.DataOutput out) throws java.io.IOException {
        for (double v : new double[] {seatedKg, rainKg, fixedKg, edgeKg, faceKg, boiledKg, conduitKg, springKg, poolsKg}) out.writeDouble(v);
    }

    void read(java.io.DataInput in) throws java.io.IOException {
        seatedKg = in.readDouble();
        rainKg = in.readDouble();
        fixedKg = in.readDouble();
        edgeKg = in.readDouble();
        faceKg = in.readDouble();
        boiledKg = in.readDouble();
        conduitKg = in.readDouble();
        springKg = in.readDouble();
        poolsKg = in.readDouble();
        for (double v : new double[] {seatedKg, rainKg, fixedKg, edgeKg, faceKg, boiledKg, conduitKg, springKg, poolsKg})
            if (!Double.isFinite(v)) throw new java.io.IOException("a water budget that is not a number");
    }
}
