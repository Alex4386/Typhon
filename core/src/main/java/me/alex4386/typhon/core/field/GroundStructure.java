package me.alex4386.typhon.core.field;

import me.alex4386.typhon.core.platform.BlockKind;

/**
 * The permeability structure of one column of ground, as the groundwater, the hydrothermal operator
 * and the gas read it: what replaces the rock's own conductivity over a depth range, what fractures add
 * to it, and what seals it. {@code K = (K_rock + K_fracture) × (1 − seal)} at each elevation, with
 * {@code K_rock} the kind of rock and the crust's depth curve unless a deposit replaces it there. This
 * is {@code K_rock × (1 + damage) × (1 − seal)} with {@code damage = K_fracture / K_rock}.
 *
 * <p>Directions: 0 along x, 1 along z, 2 vertical. Elevations in m above the datum; NaN where a range
 * is absent. Conductivities in m/s of cold water, not scaled by any speed.
 */
public final class GroundStructure {
    public static final int X = 0, Z = 1, UP = 2;

    /**
     * Rubble of a lava flow (the clinker at its top and base, the breccia of its front): the scoria
     * row. Aa clinker is scoriaceous rubble; Freeze &amp; Cherry (1979) table 2.2 put permeable basalt
     * at 1e-7 to 1e-2 m/s (verify).
     */
    public static final double LAVA_RUBBLE_K = RockTable.hydraulicConductivity(BlockKind.SCORIA);
    /**
     * The dense rock of a flow's interior: holocrystalline like a medium-grained intrusion, so the
     * dolerite row (the medium-grained rows are all 1e-9 m/s). Freeze &amp; Cherry (1979) table 2.2:
     * unfractured igneous rock 1e-14 to 1e-10 m/s; Saar &amp; Manga (1999) measured the matrix of
     * vesicular basalts at 1e-14 to 1e-11 m² (verify).
     */
    public static final double LAVA_MASSIVE_K = RockTable.hydraulicConductivity(BlockKind.DOLERITE);
    /**
     * What the cooling joints of a flow's interior add: the bottom of Freeze &amp; Cherry's (1979, table
     * 2.2) range for fractured igneous rock, 1e-8 m/s (calibration, flag): columnar joints are tight
     * and often filled, so the low end.
     */
    public static final double LAVA_JOINT_K = 1e-8;
    /** The interior of a flow: its rock and its cooling joints side by side. */
    public static final double LAVA_INTERIOR_K = LAVA_MASSIVE_K + LAVA_JOINT_K;
    /**
     * Share of a flow's thickness that is rubble, top and base together, half each (calibration, flag):
     * aa flows carry a clinker top and base of about a third of their thickness (Macdonald 1953, verify).
     * Every flow is taken as aa; pahoehoe has little rubble.
     */
    public static final double LAVA_RUBBLE_SHARE = 1.0 / 3;
    /**
     * Horizontal and vertical conductivity of a whole flow away from its edges: its layers (top
     * rubble, interior, base rubble) side by side, and in series. The column itself is read layer by
     * layer ({@link #replaced}); these are what that sums to.
     */
    public static final double LAVA_H_K = LAVA_RUBBLE_SHARE * LAVA_RUBBLE_K + (1 - LAVA_RUBBLE_SHARE) * LAVA_INTERIOR_K,
            LAVA_V_K = 1 / (LAVA_RUBBLE_SHARE / LAVA_RUBBLE_K + (1 - LAVA_RUBBLE_SHARE) / LAVA_INTERIOR_K);
    /**
     * Breccia of a volcanic conduit, frozen or not: rock broken to blocks by the eruption and its wall
     * collapse. The top of Freeze &amp; Cherry's (1979, table 2.2) range for fractured igneous rock,
     * 1e-4 m/s (verify).
     */
    public static final double BRECCIA_K = 1e-4;
    /**
     * Deepest a conduit's breccia reaches below its vent (m): the root zones of maar-diatremes, the
     * deepest volcanic breccia pipes, end at about 2 km (Lorenz 1986; White &amp; Ross 2011, verify).
     * Below it a closed conduit is a plug of its own rock, and the crust's curve holds (flag).
     */
    public static final double BRECCIA_DEPTH_M = 2000;
    /**
     * Dilation angle of a slipping rough fracture: Barton &amp; Choubey (1977), ½ JRC log10(JCS / σn′),
     * for JRC 10, JCS 100 MPa and σn′ 10 MPa: 5° (flag, verify). A slip opens the fracture by slip × tan.
     */
    public static final double DILATION_RAD = Math.toRadians(5);

    /** Kinematic viscosity of water (m²/s), at 20 °C as {@link RockTable#CONDUCTIVITY_PER_PERMEABILITY} takes it. */
    static final double WATER_KINEMATIC_VISCOSITY = 1.0e-6;
    /**
     * Reynolds number of fracture flow, w × velocity / ν, above which the cubic law overstates the flow:
     * about 10 (Zimmerman, Al-Yaarubi, Pain &amp; Grattoni 2004; verify).
     */
    static final double CUBIC_LAW_REYNOLDS = 10;
    /**
     * The widest aperture (m) the cubic law is taken for: where the laminar flow it gives under a unit
     * gradient, w² g / (12 ν), reaches that Reynolds number, w = (12 ν² Re / g)^(1/3) = 0.23 mm. A unit
     * gradient is the steepest flow in the ground meets: fluid rising or draining under its own weight,
     * the flow the fractures carry to the surface features. A wider crack carries as one of this width
     * (flag: turbulent flow is not linear in the gradient, so a Darcy model cannot carry more of it).
     */
    public static final double LAMINAR_APERTURE_M = Math.cbrt(12 * WATER_KINEMATIC_VISCOSITY * WATER_KINEMATIC_VISCOSITY * CUBIC_LAW_REYNOLDS / 9.81);

    public double surfaceM;
    /** Lava rock of a flow between these elevations; at its edge the rubble of its front runs through. */
    public double lavaTopM = Double.NaN, lavaBaseM = Double.NaN;
    public boolean lavaEdge;
    /** Breccia of a conduit. */
    public double brecciaTopM = Double.NaN, brecciaBottomM = Double.NaN;
    /** Fractures between these elevations, and the conductivity they add along x, z and up. */
    public double fractureTopM = Double.NaN, fractureBottomM = Double.NaN;
    public final double[] fractureK = new double[3];
    public double seal;
    /**
     * Frozen dikes crossing the faces towards +x and +z: their summed thickness over their
     * conductivity (s), up to the highest tip among them (m). The face carries water across them in
     * series with the rock.
     */
    public final double[] damS = new double[2], damTopM = {Double.NaN, Double.NaN};

    public GroundStructure clear() {
        lavaTopM = lavaBaseM = brecciaTopM = brecciaBottomM = fractureTopM = fractureBottomM = Double.NaN;
        lavaEdge = false;
        fractureK[0] = fractureK[1] = fractureK[2] = 0;
        seal = 0;
        damS[0] = damS[1] = 0;
        damTopM[0] = damTopM[1] = Double.NaN;
        return this;
    }

    /** Whether anything here changes the conductivity of the column itself (dams act on faces only). */
    public boolean any() {
        return lavaTopM == lavaTopM || brecciaTopM == brecciaTopM || fractureTopM == fractureTopM || seal > 0;
    }

    private static boolean in(double e, double top, double bottom) {
        return e <= top && e >= bottom; // false for NaN
    }

    /**
     * The conductivity of a deposit that replaces the rock's at an elevation, NaN where the rock's own
     * holds. A flow is three layers: its top and base rubble (half of {@link #LAVA_RUBBLE_SHARE} of its
     * thickness each) and its interior between; at its edge the rubble of its front runs through. So
     * the ground over a flow takes in rain through its clinker.
     */
    public double replaced(double elevationM, int dir) {
        if (in(elevationM, brecciaTopM, brecciaBottomM)) return BRECCIA_K;
        if (in(elevationM, lavaTopM, lavaBaseM)) {
            if (lavaEdge) return LAVA_RUBBLE_K;
            double rubble = rubbleM();
            return elevationM > lavaTopM - rubble || elevationM < lavaBaseM + rubble ? LAVA_RUBBLE_K : LAVA_INTERIOR_K;
        }
        return Double.NaN;
    }

    /** Thickness of the top rubble of the flow, and of its base rubble (m). */
    private double rubbleM() {
        return LAVA_RUBBLE_SHARE / 2 * (lavaTopM - lavaBaseM);
    }

    /** What fractures add at an elevation (m/s). */
    public double fracture(double elevationM, int dir) {
        return in(elevationM, fractureTopM, fractureBottomM) ? fractureK[dir] : 0;
    }

    /** Conductivity at an elevation in a direction, given the rock's own there (m/s). */
    public double k(double elevationM, int dir, double rockK) {
        double r = replaced(elevationM, dir);
        return ((r == r ? r : rockK) + fracture(elevationM, dir)) * (1 - seal);
    }

    /** The elevations where the structure changes, highest first, that lie strictly between two elevations; at most eight. */
    public int breaks(double topM, double bottomM, double[] out) {
        int n = 0;
        double rubble = lavaEdge ? Double.NaN : rubbleM();
        double[] all = {lavaTopM, lavaTopM - rubble, lavaBaseM + rubble, lavaBaseM, brecciaTopM, brecciaBottomM, fractureTopM, fractureBottomM};
        for (double e : all) if (e < topM && e > bottomM) out[n++] = e;
        java.util.Arrays.sort(out, 0, n);
        for (int i = 0, j = n - 1; i < j; i++, j--) {
            double t = out[i];
            out[i] = out[j];
            out[j] = t;
        }
        return n;
    }

    /**
     * The factor a dam puts on a face's transmissivity where the face carries {@code kH} (m/s) at the
     * table: the slab of dike rock in series with a cell's width of ground, dx / (dx + R K).
     */
    public static double damFactor(double damS, double kH, double dxM) {
        return damS > 0 ? 1 / (1 + damS * kH / dxM) : 1;
    }

    /**
     * Conductivity (m/s) that one fracture per cell adds, by the cubic law k = w³ / (12 s) (Snow 1969),
     * with the spacing s the cell's width along the fracture's normal; as a tensor k (I − n nᵀ), so
     * nothing along the normal. Adds it to {@code out} (x, z, up) weighted by {@code weight}.
     *
     * @param strikeRad from +x towards +z; the plane dips {@code dipRad} from the horizontal
     */
    public static void fractureK(double apertureM, double strikeRad, double dipRad, double dxM, double dyM, double weight, double[] out) {
        if (!(apertureM > 0)) return;
        apertureM = Math.min(apertureM, LAMINAR_APERTURE_M);
        double sd = Math.sin(dipRad), nx = sd * Math.sin(strikeRad), nz = sd * Math.cos(strikeRad), nu = Math.cos(dipRad);
        double spacing = (Math.abs(nx) + Math.abs(nz)) * dxM + Math.abs(nu) * dyM;
        double k = apertureM * apertureM * apertureM / (12 * spacing) * RockTable.CONDUCTIVITY_PER_PERMEABILITY * weight;
        out[X] += k * (1 - nx * nx);
        out[Z] += k * (1 - nz * nz);
        out[UP] += k * (1 - nu * nu);
    }

    /**
     * Aperture (m) a failed cell leaves: its shear slip times the dilation, which the mismatch of its
     * walls props open (flagged: no closure under normal stress), and its tensile opening while the
     * plane is held in tension. Closed again an opening crack is mated, and the few tens of µm it keeps
     * add less than the rock already carries (50 µm per 40 m cell: about 3e-9 m/s against 1e-8 of
     * stone), so nothing of it. The two are kept apart, whatever the cell's last failure was.
     */
    public static double apertureM(double shearSlipM, double openingM, boolean open) {
        return Math.max(0, shearSlipM) * Math.tan(DILATION_RAD) + (open ? Math.max(0, openingM) : 0);
    }
}
