package me.alex4386.typhon.core.products.pdc;

/**
 * What a density current does at the ground (products plan P13a): the dynamic pressure, the load on an object and the ash
 * in the air at a height above the ground, from one cell's values. Pure: no world, no settings, no randomness.
 *
 * <p>The dense layer loads uniformly with ½ ρd u² up to its thickness h.
 *
 * <p>The surge is stratified, after Dellino et al. 2021 (Methods, read):
 * <ul>
 * <li>velocity by the rough-wall log law, U(y) = u* (ln(y / ks) / κ + 8.5) (eq. 3);</li>
 * <li>particle concentration by the Rouse profile, C(y) = C0 [(y0 / (H − y0)) ((H − y) / y)]^Pn (eq. 4), with
 *     Pn = w_t / (κ u*), w_t the suspension's mean terminal velocity at the surge's peak ({@link DiluteLayer#terminalSpeed});</li>
 * <li>mixture density ρmix = ρg + C (ρp − ρg) (eq. 7) and pressure Pdyn = ½ ρmix U² (eq. 10).</li>
 * </ul>
 * H is the surge's thickness hs; nothing of it reaches above hs. Below the reference height y0 (the basal lamina) the
 * profile keeps its values at y0.
 *
 * <p>The profile is fixed by the solver's depth averages (choices, flagged):
 * <ul>
 * <li>u* is the one that makes the log law's mean over 0..hs equal |v|: the log law is used as printed, and the same
 *     u* sets the Rouse number. At Pompeii this gives Pn 3.0 against the 2.5 Dellino et al. 2021 take at the onset of
 *     sedimentation (u* = w_t). The model's drag a2 is not read as a wall stress: √a2 |v| is about five times this u*.</li>
 * <li>C0 is set so that the mean of ρmix over 0..hs is ρs, but never above the basal lamina's concentration, 0.7
 *     (Dellino et al. 2021, C0 at y0). Where the cap holds, the profile carries less than the solver's mean (a surge too
 *     slow to hold its load up: the rest is settling, Pn above about 2.5).</li>
 * </ul>
 */
public final class Impact {
    private Impact() {}

    /** Von Kármán's constant κ (Dellino et al. 2021, Table 1). */
    public static final double KAPPA = 0.4;
    /** The rough-wall log law's constant (Dellino et al. 2021, eq. 3). */
    public static final double LOG_LAW_B = 8.5;
    /**
     * Ground roughness ks (m): 0.1, the value measured at Pompeii (Dellino et al. 2021). Flag: one roughness for every
     * ground; a forest or a town is rougher.
     */
    public static final double ROUGHNESS_M = 0.1;
    /**
     * Reference height y0 (m), the basal lamina's thickness: 1 cm. Flag: Dellino et al. 2021 take the lamina measured in
     * the deposit and do not print it. With ks 0.1 m the log law is positive above 3.3 mm.
     */
    public static final double LAMINA_M = 0.01;
    /**
     * Particle concentration at the reference height y0, the basal lamina's: 0.7 (Dellino et al. 2021, read). The most C0
     * can be.
     */
    public static final double LAMINA_CONCENTRATION = 0.7;

    /**
     * The shear velocity u* (m/s) whose log law U(y) = u* (ln(y / ks) / κ + 8.5) has the mean |v| over 0..hs (held at its
     * y0 value below the lamina y0); 0 where the law's mean is not positive.
     */
    public static double shearSpeed(double speed, double thicknessM) {
        double h = Math.max(0, thicknessM), y0 = Math.min(LAMINA_M, 0.5 * h);
        if (!(h > 0)) return 0;
        double mean = (y0 * logShape(y0) + (antiLog(h) - antiLog(y0)) / KAPPA + LOG_LAW_B * (h - y0)) / h;
        return mean > 0 ? Math.abs(speed) / mean : 0;
    }

    /** The log law's shape ln(y / ks) / κ + 8.5. */
    static double logShape(double y) {
        return Math.log(y / ROUGHNESS_M) / KAPPA + LOG_LAW_B;
    }

    /** ∫ ln(y / ks) dy = y ln(y / ks) − y. */
    static double antiLog(double y) {
        return y * Math.log(y / ROUGHNESS_M) - y;
    }

    /** The Rouse number Pn = w_t / (κ u*); infinite where u* is 0 and the grains settle, 0 where they do not. */
    public static double rouse(double settlingSpeed, double shearSpeed) {
        if (!(settlingSpeed > 0)) return 0;
        return shearSpeed > 0 ? settlingSpeed / (KAPPA * shearSpeed) : Double.POSITIVE_INFINITY;
    }

    /** A current's values over the height above the ground (y in m). */
    public interface Profile {
        /** Dynamic pressure at a height (Pa). */
        double pressurePa(double y);

        /** ∫ Pdyn dy over 0..z (N per m of width). */
        double forceNPerM(double z);

        /** ∫ Pdyn y dy over 0..z: the bending moment at the foot of an object of height z, per m of its width (N m / m). */
        double momentNmPerM(double z);

        /** Mass of particles per volume of the current at a height (kg/m³). */
        double ashKgPerM3(double y);

        /** Density of the mixture at a height (kg/m³). */
        double densityKgPerM3(double y);

        /** Speed at a height (m/s). */
        double speedMPerS(double y);

        /** Height of the current's top (m); nothing above it. */
        double topM();

        /** The mean pressure on a face spanning heights y0..y1 (Pa); the pressure at y0 where the face has no height. */
        default double loadPa(double y0, double y1) {
            double lo = Math.min(y0, y1), hi = Math.max(y0, y1);
            if (!(hi > lo)) return pressurePa(lo);
            return (forceNPerM(hi) - forceNPerM(lo)) / (hi - lo);
        }
    }

    /** The dense layer: ½ ρd u² up to its thickness h, its density and speed uniform. */
    public static Profile dense(double density, double speed, double thicknessM) {
        return new Dense(Math.max(0, density), Math.abs(speed), Math.max(0, thicknessM));
    }

    /**
     * The surge's stratified profile.
     *
     * @param density ρs, the solver's depth-averaged density (kg/m³)
     * @param speed |v| (m/s)
     * @param thicknessM hs (m)
     * @param settlingSpeed w_t (m/s)
     * @param gasDensity ρg (kg/m³)
     * @param particleDensity ρp (kg/m³)
     */
    public static Surge surge(double density, double speed, double thicknessM, double settlingSpeed, double gasDensity, double particleDensity) {
        return new Surge(density, Math.abs(speed), thicknessM, settlingSpeed, gasDensity, particleDensity);
    }

    private record Dense(double density, double speed, double h) implements Profile {
        double p() {
            return 0.5 * density * speed * speed;
        }

        @Override
        public double pressurePa(double y) {
            return y >= 0 && y < h ? p() : 0;
        }

        @Override
        public double forceNPerM(double z) {
            return p() * Math.clamp(z, 0, h);
        }

        @Override
        public double momentNmPerM(double z) {
            double top = Math.clamp(z, 0, h);
            return p() * top * top / 2;
        }

        @Override
        public double ashKgPerM3(double y) {
            // the bulk: the gas between the clasts weighs next to nothing (flag)
            return y >= 0 && y < h ? density : 0;
        }

        @Override
        public double densityKgPerM3(double y) {
            return y >= 0 && y < h ? density : 0;
        }

        @Override
        public double speedMPerS(double y) {
            return y >= 0 && y < h ? speed : 0;
        }

        @Override
        public double topM() {
            return h;
        }
    }

    /** Gauss–Legendre nodes and weights on [−1, 1], 8 points. */
    private static final double[] GL_X = {-0.9602898564975363, -0.7966664774136267, -0.5255324099163290, -0.1834346424956498,
            0.1834346424956498, 0.5255324099163290, 0.7966664774136267, 0.9602898564975363};
    private static final double[] GL_W = {0.1012285362903763, 0.2223810344533745, 0.3137066458778873, 0.3626837833783620,
            0.3626837833783620, 0.3137066458778873, 0.2223810344533745, 0.1012285362903763};
    /** Panels of the integrals over the profile, in u = ln(y / (H − y)). Numerical. */
    private static final int PANELS = 64;
    /** How far past max(u0, 0) the integrals run: the integrands fall as e^−u there. Numerical. */
    private static final double U_SPAN = 40;

    /**
     * The surge's profile. Integrals over y0..H are taken in u = ln(y / (H − y)), where the Rouse factor is e^{Pn (u0 − u)}
     * and dy = y (H − y) / H du: the integrands are smooth and fall off at both ends.
     */
    public static final class Surge implements Profile {
        /** Inputs. */
        public final double density, speed, thicknessM, settlingSpeed, gasDensity, particleDensity;
        /** u* (m/s), Pn, the reference height y0 (m), C0. U = u* (ln(y/ks)/κ + 8.5). */
        public final double shearSpeed, rouse, y0, c0;
        /** The mean over 0..hs of the Rouse factor (C / C0). */
        public final double meanFactor;
        /** The mean density the profile holds (kg/m³): ρs, less where C0 is at its cap. */
        public final double heldDensity;
        private final double u0, du;
        /** ∫ P dy and ∫ P y dy from 0 to the start of each panel, and past the last. */
        private final double[] force = new double[PANELS + 1], moment = new double[PANELS + 1];

        Surge(double density, double speed, double thicknessM, double settlingSpeed, double gasDensity, double particleDensity) {
            this.density = density;
            this.speed = speed;
            this.thicknessM = Math.max(0, thicknessM);
            this.settlingSpeed = Math.max(0, settlingSpeed);
            this.gasDensity = Math.max(0, gasDensity);
            this.particleDensity = particleDensity;
            double h = this.thicknessM;
            this.shearSpeed = Impact.shearSpeed(speed, h);
            this.rouse = Impact.rouse(this.settlingSpeed, shearSpeed);
            // a surge no thicker than the lamina is all lamina: uniform
            this.y0 = Math.min(LAMINA_M, 0.5 * h);
            if (!(h > 0)) {
                u0 = 0;
                du = 0;
                meanFactor = 1;
                c0 = 0;
                heldDensity = this.gasDensity;
                return;
            }
            u0 = Math.log(y0 / (h - y0));
            du = (Math.max(u0, 0) + U_SPAN - u0) / PANELS;
            // the Rouse factor's integral over y0..H
            double rouseIntegral = 0;
            if (Double.isFinite(rouse)) {
                for (int k = 0; k < PANELS; k++) {
                    double a = u0 + k * du;
                    for (int g = 0; g < GL_X.length; g++) {
                        double u = a + 0.5 * du * (GL_X[g] + 1);
                        rouseIntegral += 0.5 * du * GL_W[g] * factorU(u) * dyDu(u);
                    }
                }
            }
            meanFactor = (y0 + rouseIntegral) / h;
            double excess = density - this.gasDensity, room = particleDensity - this.gasDensity;
            c0 = excess > 0 && room > 0 && meanFactor > 0 ? Math.min(LAMINA_CONCENTRATION, excess / (room * meanFactor)) : 0;
            heldDensity = this.gasDensity + c0 * meanFactor * Math.max(0, room);
            // the loads, panel by panel
            double p0 = pressureAbove(y0);
            force[0] = p0 * y0;
            moment[0] = p0 * y0 * y0 / 2;
            for (int k = 0; k < PANELS; k++) {
                double a = u0 + k * du, f = 0, m = 0;
                for (int g = 0; g < GL_X.length; g++) {
                    double u = a + 0.5 * du * (GL_X[g] + 1), y = yOf(u), w = 0.5 * du * GL_W[g] * dyDu(u), p = pressureAbove(y);
                    f += w * p;
                    m += w * p * y;
                }
                force[k + 1] = force[k] + f;
                moment[k + 1] = moment[k] + m;
            }
        }

        /** y at u = ln(y / (H − y)). */
        private double yOf(double u) {
            return u >= 0 ? thicknessM / (1 + Math.exp(-u)) : thicknessM * Math.exp(u) / (1 + Math.exp(u));
        }

        /** dy/du = y (H − y) / H = H e^u / (1 + e^u)². */
        private double dyDu(double u) {
            double e = Math.exp(-Math.abs(u));
            return thicknessM * e / ((1 + e) * (1 + e));
        }

        /** The Rouse factor C / C0 at u: e^{Pn (u0 − u)}. */
        private double factorU(double u) {
            if (rouse == 0) return 1;
            return Math.exp(rouse * (u0 - u));
        }

        /** The Rouse factor C / C0 at a height: 1 up to y0, 0 from H. */
        public double factor(double y) {
            if (!(y < thicknessM)) return 0;
            if (y <= y0) return 1;
            if (!Double.isFinite(rouse)) return 0;
            return factorU(Math.log(y / (thicknessM - y)));
        }

        private double pressureAbove(double y) {
            double rho = densityKgPerM3(y), u = speedMPerS(y);
            return 0.5 * rho * u * u;
        }

        @Override
        public double pressurePa(double y) {
            return y >= 0 && y < thicknessM ? pressureAbove(y) : 0;
        }

        @Override
        public double densityKgPerM3(double y) {
            if (!(y < thicknessM) || y < 0) return 0;
            return gasDensity + c0 * factor(y) * (particleDensity - gasDensity);
        }

        @Override
        public double ashKgPerM3(double y) {
            if (!(y < thicknessM) || y < 0) return 0;
            return c0 * factor(y) * particleDensity;
        }

        @Override
        public double speedMPerS(double y) {
            if (!(y < thicknessM) || y < 0) return 0;
            return Math.max(0, shearSpeed * logShape(Math.max(y, y0)));
        }

        @Override
        public double topM() {
            return thicknessM;
        }

        /** Particle volume concentration at a height. */
        public double concentration(double y) {
            return y >= 0 && y < thicknessM ? c0 * factor(y) : 0;
        }

        @Override
        public double forceNPerM(double z) {
            return integral(z, false);
        }

        @Override
        public double momentNmPerM(double z) {
            return integral(z, true);
        }

        private double integral(double z, boolean moment) {
            if (!(z > 0) || !(thicknessM > 0)) return 0;
            if (z <= y0) {
                double p = pressureAbove(y0);
                return moment ? p * z * z / 2 : p * z;
            }
            double[] table = moment ? this.moment : this.force;
            if (z >= thicknessM) return table[PANELS];
            double uz = Math.log(z / (thicknessM - z));
            int k = (int) Math.floor((uz - u0) / du);
            if (k >= PANELS) return table[PANELS];
            k = Math.max(k, 0);
            double a = u0 + k * du, span = uz - a, sum = 0;
            for (int g = 0; g < GL_X.length; g++) {
                double u = a + 0.5 * span * (GL_X[g] + 1), y = yOf(u), w = 0.5 * span * GL_W[g] * dyDu(u), p = pressureAbove(y);
                sum += moment ? w * p * y : w * p;
            }
            return table[k] + sum;
        }
    }
}
