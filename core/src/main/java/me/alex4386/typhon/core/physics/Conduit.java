package me.alex4386.typhon.core.physics;

/**
 * Steady flow from the feed (a reservoir, the deep source, a solved feed) to the vent, and what it turns into at the surface. Lumped: one
 * pressure balance over the conduit instead of a profile; the profile the groundwater meets is built from that balance
 * ({@link ConduitPressure}). Nothing here knows about eruption styles.
 */
public final class Conduit {
    private Conduit() {}

    /** kg of HCl per kg of Cl, and of HF per kg of F (molar masses 36.46 / 35.45 and 20.01 / 19.00). */
    static final double HCL_MOLAR_MASS = 36.46, HF_MOLAR_MASS = 20.006, H2O_MOLAR_MASS = 18.015;
    static final double HCL_PER_CL = HCL_MOLAR_MASS / 35.45, HF_PER_F = HF_MOLAR_MASS / 18.998;
    /**
     * Coarsest Pele's hair (m): the 1–300 µm diameters Duffield, Gibson &amp; Heiken 1977 (read) give. The fluid
     * fragments finer than this are the glass ({@link VentOutput#glassKgPerS}); a fixed cut (flagged).
     */
    public static final double GLASS_MAX_M = 300e-6;
    /**
     * The drainback's mix and the fragmentation level it sets are repeated to this relative change of 1 + f, at most this many
     * times (numerics, not physics).
     */
    static final double DRAINBACK_TOLERANCE = 1e-3;
    static final int DRAINBACK_PASSES = 12;

    /**
     * The conduit's flow and what it turns into at the surface, the eruption column included
     * ({@link #column}): {@link #flow}, then the column under the vent's air.
     */
    public static VentOutput solve(ConduitInput in, Magma m, double overpressurePa, VentEnvironment env) {
        return column(flow(in, m, overpressurePa, env), env.air(), in.config());
    }

    /**
     * The conduit's flow and its products without the column: rates, sizes and speeds are those of
     * {@link #solve}; what goes up the column is in {@link VentOutput#columnKgPerS} and its split into ash
     * and collapse is not made ({@link VentOutput#ashKgPerS} holds all of it). For searches that need
     * only the flow (a pressure for a flux, where the flow stops).
     */
    public static VentOutput flow(ConduitInput in, Magma m, double overpressurePa, VentEnvironment env) {
        return flow(in, m, overpressurePa, env, true);
    }

    /**
     * The conduit's drain alone: {@link VentOutput#drainM3PerS}, {@link VentOutput#massRateKgPerS},
     * {@link VentOutput#ascentSpeedMPerS} and {@link VentOutput#drivingPressurePa} as {@link #flow} gives them, without what
     * external water does at the vent (its mix with the magma, the jet through standing water), which changes none of them. A
     * column in the wet-fill state ({@link #wetFill}) drains what its water breaks up: that is worked out here too.
     * The other rates are not {@link #flow}'s. For searches over the pressure that ask only whether and how much it drains.
     */
    public static VentOutput drain(ConduitInput in, Magma m, double overpressurePa, VentEnvironment env) {
        return flow(in, m, overpressurePa, env, false);
    }

    /**
     * The magma's pressure down the conduit under this overpressure ({@link ConduitPressure}): a fissure's that of its widest
     * slot. One drain solve.
     */
    public static ConduitPressure pressure(ConduitInput in, Magma m, double overpressurePa, VentEnvironment env) {
        ConduitPressure[] profile = new ConduitPressure[1];
        flow(in, m, overpressurePa, env, false, profile);
        return profile[0];
    }

    /**
     * The depth under the vent from which water stands in the conduit's hole (m; {@link ConduitHole#waterFromM}): a column whose
     * top stands deeper is in the wet-fill state ({@link #wetFill}). NaN where no water stands in it, none within the conduit, or
     * the hole is at rest.
     */
    public static double wetTopM(ConduitInput in, VentEnvironment env) {
        ConduitHole hole = env.hole();
        if (hole == null || !hole.wet() || !hole.drawn()) return Double.NaN;
        double top = hole.waterFromM();
        return top < in.lengthM() ? top : Double.NaN;
    }

    /**
     * The overpressure at which the conduit's column stands with its top {@code levelM} under the vent (Pa): the feed holds the
     * magma's weight under that depth, what stands in the hole over it, and the vent's pressure ({@link ConduitPressure#standing}).
     * A pipe's; a fissure's slots stand alike.
     */
    public static double standingOverpressurePa(ConduitInput in, Magma m, VentEnvironment env, double levelM) {
        double g = Magma.GRAVITY, length = in.lengthM();
        double ambient = env.air().pressurePa() + in.config().waterDensityKgPerM3 * g * Math.max(0, env.waterDepthM());
        return ConduitPressure.standingFeedPa(ambient, length, m.density(), env.hole(), levelM) - ambient - in.crustDensityKgPerM3() * g * length;
    }

    private static VentOutput flow(ConduitInput in, Magma m, double overpressurePa, VentEnvironment env, boolean withWater) {
        return flow(in, m, overpressurePa, env, withWater, null);
    }

    /** {@code profile}, where given, takes the magma's pressure down the conduit (a fissure's widest slot's). */
    private static VentOutput flow(ConduitInput in, Magma m, double overpressurePa, VentEnvironment env, boolean withWater,
                                   ConduitPressure[] profile) {
        // with the ground's samples the inflow is worked out at the flow's own pressure (NaN: not yet)
        double aquifer = env.aquifer() != null ? Double.NaN : Math.max(0, env.aquiferInflowKgPerS());
        if (!in.slotted())
            return through(in, Shape.pipe(in.radiusM()), m, overpressurePa, env, aquifer, 0, 1, env.pondDepthM(), env.drainbackKgPerS(), withWater,
                    profile);
        return slots(in, m, overpressurePa, env, aquifer, withWater, profile);
    }

    /**
     * The cross-section a conduit's flow is solved in. Wall friction on the mean speed u is (λ η / a²) u + f ρ u² / (4a):
     * λ = 8 for a pipe of radius a (Poiseuille), 3 for a slot of half width a (plane Poiseuille, 12 η / w²); the
     * turbulent term on a alike (Wilson &amp; Head 1981 eq. 11, A = 64 and 24 on Re over the full width).
     *
     * @param a a pipe's radius, a slot's half width (m)
     * @param laminar λ above
     * @param areaM2 the flowing cross-section
     * @param rimM the vent's rim, over which standing water runs in (m)
     * @param stiffer the slot's magma viscosity over the feed's (its own cooling; 1 for a pipe)
     * @param slotLengthM a slot's length along the strike (m), 0 for a pipe
     */
    private record Shape(double a, double laminar, double areaM2, double rimM, double stiffer, double slotLengthM) {
        static Shape pipe(double r) {
            return new Shape(r, 8, Math.PI * r * r, 2 * Math.PI * r, 1, 0);
        }

        static Shape slot(double lengthM, double widthM, double fluidity) {
            return new Shape(widthM / 2, 3, lengthM * widthM, 2 * (lengthM + widthM), 1 / Math.max(1e-12, fluidity), lengthM);
        }
    }

    /**
     * A fissure: each slot solved as a slot of its own width and length under the common pressure (Wilson &amp; Head
     * 1981: "it is the width rather than the length of an elongate fissure which controls the magma rise velocity"), and
     * the slots summed. Each slot's rise speed, gas loss, fragmentation and exit speed are its own; its fountain's cloud
     * is the whole fissure's, at the slot's own rate per metre of strike. The groundwater flowing into the conduit is
     * split by what each slot erupts. Rates add up; speeds, sizes and shares are the slots' mixed by what each carries
     * ({@link #merge}), and each slot's own jet speed and share of what is thrown are kept ({@link VentOutput#slotJetSpeedMPerS}).
     */
    private static VentOutput slots(ConduitInput in, Magma m, double overpressurePa, VentEnvironment env, double aquifer, boolean withWater,
                                    ConduitPressure[] profile) {
        Fissure f = in.fissure();
        int n = f.size();
        double[] widths = f.widthsAt(in.radiusM());
        double total = f.lengthM();
        VentOutput[] parts = new VentOutput[n];
        ConduitPressure[][] pressures = new ConduitPressure[n][1];
        int widest = 0;
        for (int i = 1; i < n; i++) if (widths[i] > widths[widest]) widest = i;
        // only the widest slot's pressure is read, and only for the caller's profile or the groundwater: the other slots'
        // are not made (performance, not physics). The widest is the first of its width, so it is solved itself.
        boolean wanted = profile != null || withWater && aquifer != aquifer;
        // an elliptical opening is symmetric: a slot like one solved already is that one's output
        int[] same = new int[n];
        for (int i = 0; i < n; i++) {
            same[i] = i;
            for (int j = 0; j < i; j++) {
                if (same[j] == j && f.lengthsM()[j] == f.lengthsM()[i] && widths[j] == widths[i] && f.fluidity()[j] == f.fluidity()[i]
                        && env.pondDepthM(j, n) == env.pondDepthM(i, n) && env.drainbackKgPerS(j, n) == env.drainbackKgPerS(i, n)) {
                    same[i] = j;
                    break;
                }
            }
            parts[i] = same[i] < i ? parts[same[i]] : through(in, Shape.slot(f.lengthsM()[i], widths[i], f.fluidity()[i]), m, overpressurePa, env,
                    0, total, total / Math.max(1e-9, f.lengthsM()[i]), env.pondDepthM(i, n), env.drainbackKgPerS(i, n), withWater,
                    wanted && i == widest ? pressures[i] : null);
            if (same[i] < i) pressures[i] = pressures[same[i]];
        }
        // the groundwater flows in at the widest slot's pressure, into the fissure's equivalent pipe as Hvorslev's
        // cylinder (flags in the thresholds table: one profile for the fissure, a pipe's shape factor for slots)
        if (profile != null) profile[0] = pressures[widest][0];
        boolean ground = aquifer != aquifer;
        if (ground) {
            Aquifer.Inflow q = withWater && pressures[widest][0] != null
                    ? env.aquifer().inflow(pressures[widest][0], in.radiusM(), env.air().pressurePa(), in.config().waterDensityKgPerM3)
                    : Aquifer.Inflow.NONE;
            aquifer = q.kgPerS();
            if (q.depthM() == q.depthM()) env = env.withAquiferDepth(q.depthM());
        }
        // the groundwater changes no slot's drain: without the water there is nothing to split
        if (aquifer > 0 && withWater) {
            double erupted = 0;
            for (VentOutput p : parts) erupted += p.massRateKgPerS;
            for (int i = 0; i < n; i++) {
                if (!(erupted > 0) || !(parts[i].massRateKgPerS > 0)) continue;
                parts[i] = same[i] < i ? parts[same[i]] : through(in, Shape.slot(f.lengthsM()[i], widths[i], f.fluidity()[i]), m, overpressurePa, env,
                        aquifer * parts[i].massRateKgPerS / erupted, total, total / Math.max(1e-9, f.lengthsM()[i]), env.pondDepthM(i, n),
                        env.drainbackKgPerS(i, n), true, null);
            }
        }
        VentOutput o = merge(parts, widest);
        if (ground && withWater) o.aquiferKgPerS = aquifer;
        return o;
    }

    /**
     * The slots' outputs as one: rates summed; the jet's and the column's speeds as the root mean square over what each
     * carries (their mean kinetic energy, so the mean fountain height); sizes as geometric means and the other shares as
     * means, each over the mass it describes. Under water the mixed jets' rise, temperature and density are means over what
     * mixed, the fountains' run-out over what fell back. The rise speed is the widest slot's (the one that freezes last, against
     * {@link ConduitInput#freezingSpeedMPerS}); the driving pressure is the mean over the volume drained.
     */
    private static VentOutput merge(VentOutput[] parts, int widest) {
        VentOutput o = new VentOutput();
        int n = parts.length;
        double[] jet = new double[n], thrown = new double[n];
        double mass = 0, jetMass = 0, jetE = 0, burst = 0, burstE = 0, bombs = 0, bombSpeed = 0, bombLog = 0, column = 0, columnE = 0,
                columnLog = 0, fountain = 0, fountainHot = 0, fallHot = 0, carried = 0, carriedLog = 0, fragDepth = 0,
                gas = 0, temp = 0, por = 0, residual = 0, grainLog = 0, sigma = 0, viscLog = 0, water = 0, drain = 0, drive = 0, sum = 0,
                wet = 0, steamP = 0, steamT = 0, sub = 0, subRise = 0, subRunout = 0, subT = 0, subRho = 0, subFountain = 0;
        for (int i = 0; i < n; i++) {
            VentOutput p = parts[i];
            o.add(p, 1);
            jet[i] = p.jetSpeedMPerS;
            double w = Math.max(0, p.massRateKgPerS), j = Math.max(0, p.fountainKgPerS) + Math.max(0, p.columnKgPerS);
            thrown[i] = Math.max(0, p.bombKgPerS) + Math.max(0, p.recycledKgPerS) + Math.max(0, p.columnKgPerS);
            sum += thrown[i];
            if (w > 0) {
                mass += w;
                gas += w * p.exitGasFraction;
                temp += w * p.exitTemperatureK;
                por += w * p.porosity;
                residual += w * p.residualWaterWt;
                grainLog += w * Math.log(p.grainMedianM);
                sigma += w * p.grainSigmaPhi;
                viscLog += w * Math.log(Math.max(1e-30, p.exitViscosityPaS));
                water += p.waterMagmaRatio * w;
            }
            if (j > 0 && p.jetSpeedMPerS > 0) {
                jetMass += j;
                jetE += j * p.jetSpeedMPerS * p.jetSpeedMPerS;
                fragDepth += j * p.fragmentationDepthM;
                if (p.carriedSizeM > 0) {
                    carried += j;
                    carriedLog += j * Math.log(p.carriedSizeM);
                }
            }
            if (p.burstKgPerS > 0) {
                burst += p.burstKgPerS;
                burstE += p.burstKgPerS * p.burstSpeedMPerS * p.burstSpeedMPerS;
            }
            if (p.bombKgPerS > 0) {
                bombs += p.bombKgPerS;
                bombSpeed += p.bombKgPerS * p.bombSpeedMPerS;
                bombLog += p.bombKgPerS * Math.log(p.bombDiameterM);
            }
            if (p.fountainKgPerS > 0) {
                fountain += p.fountainKgPerS;
                fountainHot += p.fountainKgPerS * p.fountainHotShare;
                fallHot += p.fountainKgPerS * p.fallHotShare;
            }
            if (p.columnKgPerS > 0) {
                column += p.columnKgPerS;
                columnE += p.columnKgPerS * p.columnSpeedMPerS * p.columnSpeedMPerS;
                columnLog += p.columnKgPerS * Math.log(p.columnGrainMedianM);
            }
            if (p.wetKgPerS > 0 && p.steamPressurePa > 0) {
                wet += p.wetKgPerS;
                steamP += p.wetKgPerS * p.steamPressurePa;
                steamT += p.wetKgPerS * p.steamTemperatureK;
            }
            if (p.submarineMixedKgPerS > 0) {
                sub += p.submarineMixedKgPerS;
                subRise += p.submarineMixedKgPerS * p.submarineRiseM;
                subT += p.submarineMixedKgPerS * p.submarineTemperatureK;
                subRho += p.submarineMixedKgPerS * p.submarineDensityKgPerM3;
            }
            if (p.submarineFountainKgPerS > 0) {
                subFountain += p.submarineFountainKgPerS;
                subRunout += p.submarineFountainKgPerS * p.submarineRunoutM;
            }
            if (p.drainM3PerS > 0) {
                drain += p.drainM3PerS;
                drive += p.drainM3PerS * p.drivingPressurePa;
            }
        }
        if (mass > 0) {
            o.exitGasFraction = gas / mass;
            o.exitTemperatureK = temp / mass;
            o.porosity = por / mass;
            o.residualWaterWt = residual / mass;
            o.grainMedianM = Math.exp(grainLog / mass);
            o.grainSigmaPhi = sigma / mass;
            o.exitViscosityPaS = Math.exp(viscLog / mass);
            o.waterMagmaRatio = water / mass;
        }
        o.steamPressurePa = wet > 0 ? steamP / wet : 0;
        o.steamTemperatureK = wet > 0 ? steamT / wet : 0;
        o.jetSpeedMPerS = jetMass > 0 ? Math.sqrt(jetE / jetMass) : 0;
        o.fragmentationDepthM = jetMass > 0 ? fragDepth / jetMass : 0;
        o.carriedSizeM = carried > 0 ? Math.exp(carriedLog / carried) : 0;
        if (burst > 0) o.burstSpeedMPerS = Math.sqrt(burstE / burst);
        o.bombSpeedMPerS = bombs > 0 ? bombSpeed / bombs : 0;
        if (bombs > 0) o.bombDiameterM = Math.exp(bombLog / bombs);
        if (fountain > 0) {
            o.fountainHotShare = fountainHot / fountain;
            o.fallHotShare = fallHot / fountain;
        }
        if (column > 0) {
            o.columnSpeedMPerS = Math.sqrt(columnE / column);
            o.columnGrainMedianM = Math.exp(columnLog / column);
        }
        if (sub > 0) {
            o.submarineRiseM = subRise / sub;
            o.submarineTemperatureK = subT / sub;
            o.submarineDensityKgPerM3 = subRho / sub;
        }
        o.submarineRunoutM = subFountain > 0 ? subRunout / subFountain : 0;
        o.fountainHeightM = o.jetSpeedMPerS * o.jetSpeedMPerS / (2 * Magma.GRAVITY);
        o.ascentSpeedMPerS = parts[widest].ascentSpeedMPerS;
        o.wetFill = parts[widest].wetFill;
        o.drivingPressurePa = drain > 0 ? drive / drain : parts[widest].drivingPressurePa;
        o.slotJetSpeedMPerS = jet;
        if (sum > 0) {
            for (int i = 0; i < n; i++) thrown[i] /= sum;
            o.slotThrownShare = thrown;
        }
        return o;
    }

    /**
     * The flow through one cross-section and its products.
     *
     * @param aquifer the groundwater flowing into this cross-section (kg/s)
     * @param cloudLengthM the length of the fissure whose fountain's cloud this one's clots fly in (m), 0 for a pipe
     * @param cloudScale the fissure's length over this slot's: its fountain over the whole fissure at its own rate per metre
     * @param pondDepthM lava standing over this cross-section (m), which its jet goes through
     * @param drainbackKgPerS degassed lava falling back into this cross-section's opening (kg/s), mixed into the top of its column
     * @param withWater whether what external water does at the vent is worked out (false: the drain alone, {@link #drain})
     * @param profile where given, takes the magma's pressure down the conduit
     */
    private static VentOutput through(ConduitInput in, Shape shape, Magma m, double overpressurePa, VentEnvironment env, double aquifer,
                                      double cloudLengthM, double cloudScale, double pondDepthM, double drainbackKgPerS, boolean withWater,
                                      ConduitPressure[] profile) {
        VentOutput o = new VentOutput();
        ConduitConfig c = in.config();
        double crust = in.crustDensityKgPerM3();
        double g = Magma.GRAVITY, r = shape.a(), length = in.lengthM(), area = shape.areaM2();
        if (!(r > 0 && length > 0)) return o;
        double waterDepth = Math.max(0, env.waterDepthM());
        double ambient = env.air().pressurePa() + c.waterDensityKgPerM3 * g * waterDepth;
        double chamber = ambient + crust * g * length + overpressurePa;
        double rho = m.density(), rt = Magma.WATER_GAS_CONSTANT * m.temperatureK();
        double eta = m.viscosity(Math.min(m.waterWt(), Magma.waterSolubilityWt(chamber))) * shape.stiffer();
        double light = (1 - c.fragmentationPorosity) * rho;
        // Lava standing over the opening weighs on its exit (Huppert et al. 1982 sec. 5d, read in full): the conduit flows
        // against ambient + ρ g h, so its driving pressure falls as the dome or pond rises and the flow stops where ρ g h is
        // all of it. The chamber does not feel it: the pile stands on the vent, not on the crust over the chamber (flag). A
        // fragmented jet meets that same pressure at the pond's base and goes up through the pond from there (FountainPond).
        double load = env.pondLoadPa(pondDepthM, rho), exit = ambient + load;
        double pondDensity = load > 0 ? load / (g * pondDepthM) : 0;

        // Bubbles merge into slugs in fluid melt (coalescence closure); the slugs outrun slow magma (below).
        double bubbleRise = rho * g * c.bubbleDiameterM * c.bubbleDiameterM / (18 * eta);
        double coalesced = 1 / (1 + eta / c.coalescenceViscosityPaS);
        double slug = slugMPerS(shape, eta, rho);

        // Coherent magma all the way up: chamber overpressure plus buoyancy, its bubbles weighed, against wall friction and the
        // load on the exit; the profile hangs from the exit's pressure.
        double coherentBase = overpressurePa + (crust - rho) * g * length - load;
        double speed = riseSpeed(c, shape, eta, rho, coherentBase, length, exit, m.waterWt(), rt, slug, bubbleRise, coalesced);
        if (speed <= 0) return wetFill(in, shape, m, env, aquifer, ambient, chamber, cloudScale, withWater, profile);
        double coherentDrive = friction(c, shape, eta, rho, speed) * length, drive = coherentDrive;

        // Gas leaks out of slowly rising magma through its bubble network (Darcy flow under the
        // magma's own weight; first-order loss over the permeable path gives e^(-w/u)).
        double dissolvedAtVent = Math.min(m.waterWt(), Magma.waterSolubilityWt(exit));
        double darcySpeed = c.permeabilityM2 / c.gasViscosityPaS * rho * g;
        // Coalesced gas rises as slugs at the slug's speed over the melt's: the share u_s / (u_s + u) of it outruns the magma
        // and leaves it as slugs that burst at the vent (drift flux, Ishii 1977; the slug speed of ConduitPressure). It is
        // a share of every parcel's gas: the magma keeps the rest, which is what fragments it and drives its jet (flags: the
        // share at the coherent column's speed, as the Darcy loss; taken from all the gas the magma exsolves on the way up).
        double separated = slug / (slug + speed) * coalesced;
        double gasFraction = (m.waterWt() - dissolvedAtVent) / 100;
        double retainedWt = dissolvedAtVent + (m.waterWt() - dissolvedAtVent) * (1 - separated) * Math.exp(-darcySpeed / speed);
        // a bursting slug throws the magma over it: that share does not go up the jet
        double burstShare = Math.min(1, separated * gasFraction * c.slugEjectaMassRatio);
        // Degassed lava falling back into the opening mixes into the top of the column (Greenland, Okamura & Stokes 1988, eqs.
        // 8-9, read in full): f kg of it a kg of new magma dilutes the gas the mix holds by 1 + f, so the mix reaches the
        // fragmentation porosity at a lower pressure, nearer the vent, and the jet has less gas to drive it. f is the drainback over
        // what the new magma erupts, which the fragmentation level sets in turn: solved by repeating the two to a fixed point
        // (flags: mixed completely, as their eqs. 8-9; the drained lava holds no gas; the extra flux's friction left out).
        double coherentSpeed = speed, dilution = 1, fragmentationPressure = 0, fragmentationDepth = 0;
        boolean fragmented = false;
        for (int pass = 0; ; pass++) {
            fragmentationPressure = fragmentationPressure(c, retainedWt, rho, rt, exit, chamber, dilution);
            fragmented = fragmentationPressure > exit;
            fragmentationDepth = 0;
            drive = coherentDrive;
            speed = coherentSpeed;
            if (fragmented) {
                // Above the fragmentation level the gas carries the clasts: light and nearly frictionless. Below it the
                // coherent magma's bubbles are weighed as above, the profile hung from the fragmentation level.
                fragmentationDepth = Math.min(length - r, (fragmentationPressure - exit) / (light * g));
                double viscousLength = length - fragmentationDepth;
                double base = overpressurePa + (crust - rho) * g * viscousLength
                        + (crust - light) * g * fragmentationDepth - load;
                speed = riseSpeed(c, shape, eta, rho, base, viscousLength, fragmentationPressure, m.waterWt(), rt, slug, bubbleRise, coalesced);
                if (speed <= 0) return wetFill(in, shape, m, env, aquifer, ambient, chamber, cloudScale, withWater, profile);
                drive = friction(c, shape, eta, rho, speed) * viscousLength;
            }
            if (!(drainbackKgPerS > 0) || !fragmented || pass >= DRAINBACK_PASSES) break;
            double erupting = rho * area * speed * (1 - burstShare);
            double next = 1 + drainbackKgPerS / Math.max(erupting, 1e-9);
            if (Math.abs(next - dilution) <= DRAINBACK_TOLERANCE * next) break;
            dilution = next;
        }
        // a mix that no longer fragments is the dense plug they describe: no fountain, and the drained lava stays in the conduit
        if (!fragmented) dilution = 1;
        // the magma's pressure down the conduit, from this balance: the coherent part's wall friction is the driving
        // pressure over its length; its gas is all the water exsolved, moving through the melt by drift flux
        // read only by the caller's profile, the groundwater's inflow and the water's conditions at the vent (below): a drain
        // alone (the searches over the pressure) and a dry vent leave it unmade (performance, not physics)
        ConduitPressure magmaPressure = profile != null || withWater && (aquifer != aquifer || waterDepth > 0 || aquifer > 0)
                ? ConduitPressure.flowing(exit, chamber, length, fragmentationDepth, fragmented ? fragmentationPressure : exit,
                        drive / (length - fragmentationDepth), rho, m.waterWt(), rt, c.fragmentationPorosity,
                        gas(c, shape, eta, rho, speed, bubbleRise, coalesced), env.hole())
                : null;
        if (profile != null) profile[0] = magmaPressure;

        double rising = rho * area * speed; // kg/s
        double slugGas = rising * separated * gasFraction;
        double burst = rising * burstShare;
        double main = rising - burst;
        double carriedGas = (retainedWt - dissolvedAtVent) / 100;
        // all the drained lava is thrown again (the fixed point's last f is within its tolerance of it)
        double recycled = dilution > 1 ? drainbackKgPerS : 0;

        double lava = 0, bombs = 0, fountain = 0, column = 0, pdc = 0, jetSpeed = 0, bombSize = c.fluidClastMedianM, glass = 0;
        o.grainMedianM = c.fluidClastMedianM;
        o.grainSigmaPhi = c.clastSigmaPhi;
        o.exitGasFraction = carriedGas;
        o.exitTemperatureK = m.temperatureK(); // lumped: no cooling by gas expansion in the conduit
        o.fragmentationDepthM = fragmentationDepth;
        if (!fragmented) {
            o.exitViscosityPaS = m.viscosity(dissolvedAtVent);
            o.porosity = porosity(carriedGas, rho, rt, exit);
            o.residualWaterWt = dissolvedAtVent;
            // All of an unfragmented exit is lava: whether it runs off or piles up over the vent as a dome is the lava
            // field's to show (products P16e), not a share set here.
            // Shortcut kept until P17's dome stability (flagged): a stiff exit loses a share to collapses, weighed by its
            // viscosity against conduit.domeViscosity and by its remaining gas porosity against the fragmentation porosity.
            double stiff = o.exitViscosityPaS / (o.exitViscosityPaS + c.domeViscosityPaS);
            double collapsing = o.porosity / c.fragmentationPorosity;
            pdc = main * stiff * collapsing;
            lava = main - pdc;
        } else {
            // the melt quenches into clasts at the fragmentation level with the water it holds there
            o.residualWaterWt = Math.min(retainedWt, Magma.waterSolubilityWt(fragmentationPressure));
            o.porosity = c.fragmentationPorosity;
            double meltViscosity = m.meltViscosity(o.residualWaterWt);
            o.exitViscosityPaS = m.viscosity(o.residualWaterWt);
            // the mix leaves the fragmentation level with its gas shared with the drained lava, which fell in at rest and takes a
            // share of the new magma's momentum (as Wilson, Parfitt & Head's eq. 7 shares the jet's; flag)
            double exitSpeed = speed / (1 - c.fragmentationPorosity) / dilution, jetGas = carriedGas / dilution;
            // up to the vent the gas's expansion drives the mix against its weight and the wall (Wilson & Head 1981 eq. 1): a
            // fissure's narrow jet at a low rate per metre loses much of it to the wall (FragmentedRise); under a pond the vent is
            // the pond's base, at the pond's pressure
            jetSpeed = FragmentedRise.ventSpeedMPerS(exitSpeed, main + recycled, jetGas, rt, rho, fragmentationPressure, exit,
                    crust, shape.slotLengthM(), c.gasViscosityPaS);
            // Papale (1999): melt strained faster than it can relax breaks into ash; fluid melt tears into clots.
            double brittleness = meltViscosity * jetSpeed / r / c.brittleStressPa;
            double brittle = brittleness / (1 + brittleness);
            double median = Math.exp((1 - brittle) * Math.log(c.fluidClastMedianM)
                    + brittle * Math.log(c.ashMedianM / (1 + 20 * carriedGas)));
            // Lava standing over the vent: the jet takes some in at its edge and leaves it slower (Wilson, Parfitt & Head 1995;
            // FountainPond). The clasts' sizes are set above, at fragmentation; what the jet carries and throws, below. The
            // pond lava it takes in falls back on the pond: it is not moved (flag).
            // The jet's speed at the pond's base is FragmentedRise's at the load; its speed with no pond, u_a, follows from it by
            // their eq. 5 (one load: the pond's weight is not taken again).
            double surfaceJet = load > 0 ? FountainPond.surfaceSpeedMPerS(jetSpeed, jetGas, rt, rho, ambient, pondDepthM, pondDensity) : jetSpeed;
            jetSpeed = FountainPond.speedMPerS(surfaceJet, main + recycled, jetGas, rt, rho, ambient, pondDepthM, shape.slotLengthM(), pondDensity);
            o.pondKgPerS = FountainPond.entrainedKgPerS(main + recycled, surfaceJet, jetSpeed);
            // The jet carries clasts whose terminal velocity is below its speed; the rest fall back.
            double carriedSize = Math.min(c.bombSizeM, 3 * c.clastDragCoefficient * (ambient / rt) * jetSpeed * jetSpeed
                    / (4 * c.clastDensityKgPerM3 * g));
            double carried = finerThan(c, carriedSize, median);
            o.grainMedianM = median;
            o.carriedSizeM = carriedSize;
            // Pele's hair and tears: the fluid (not brittle) share of the fragments, of it the clots finer than the coarsest
            // hair, carried up the column with the rest (Duffield et al. 1977). The fluid clots are sized as the fluid
            // population, about their own median with the fragments' sorting: the mixed median above would lend them the
            // brittle ash's fine sizes. Flag: none of the glass is drawn from the fountain's clots in the air above the vent.
            glass = main * (1 - brittle) * finerThan(c, Math.min(GLASS_MAX_M, carriedSize), c.fluidClastMedianM) * (1 - carriedGas);
            // what the jet carries goes up the column; the column decides what of it collapses (Column)
            column = main * carried;
            // the rest falls back as the fountain: all of it goes to the launcher (BombField), which lands each clot
            fountain = main - column;
            bombs = fountain;
            bombSize = Math.max(median, carriedSize);
            // The share landing hot, for naming and forecasts only: clots deeper in the fountain's cloud than its
            // obscuring depth land at magmatic temperature (Wilson & Head 1981); the rest land hot where they have not
            // frozen through in flight, as the launcher has them: by conduction, a clot of d freezes through in d²/16κ
            // (flags: the conduction limit, the launcher's surface loss h left out; every clot flies the jet's 2u/g).
            double flightTime = 2 * jetSpeed / g;
            double frozen = 4 * Math.sqrt(c.thermalDiffusivityM2PerS * flightTime);
            double thrown = 1 - carried;
            double alone = thrown > 1e-12 ? (1 - finerThan(c, Math.max(frozen, carriedSize), median)) / thrown : 0;
            double range = FountainShield.rangeM(jetSpeed);
            double core = FountainShield.coreShare(FountainShield.obscuringDepthM((fountain + recycled) * cloudScale, cloudLengthM, bombSize,
                    c.clastDensityKgPerM3, range), range, cloudLengthM);
            o.fountainHotShare = core + (1 - core) * alone;
            o.fallHotShare = alone;
        }

        // A bursting slug's gas expands from its pressure to the air's, isothermally (the clots keep it hot), and shares its
        // work with the clots it throws. Of that work, p0 ΔV goes into pushing the air aside: the clots and the gas get only
        // ∫(p − p0) dV = R T [ln(p/p0) − 1 + p0/p] a kilogram of gas, a closed volume's available work (exergy). The steady
        // jet's ln(p/p0) (FragmentedRise) is a flowing gas's, whose flow work is its own.
        double slugPressure = ambient + rho * g * c.slugLengthRadii * r;
        double burstSpeed = Math.sqrt(2 * rt / (1 + c.slugEjectaMassRatio) * burstWork(slugPressure / ambient));
        o.jetSpeedMPerS = jetSpeed;
        o.burstSpeedMPerS = burstSpeed;
        o.bombSpeedMPerS = bombs + burst > 0 ? (bombs * jetSpeed + burst * burstSpeed) / (bombs + burst) : 0;
        o.burstsPerS = slugGas * rt / slugPressure / (area * c.slugLengthRadii * r);
        bombs += burst;

        double erupted = main + burst;
        double columnGas = column > 0 ? main * carriedGas : 0, columnWater = 0, columnSteam = 0, columnMedian = o.grainMedianM;
        double columnTemperature = m.temperatureK();
        double[] air = new double[5];
        env.air().at(0, air);
        if (withWater && aquifer != aquifer) {
            // the groundwater flows in where its pressure is over the magma's (Aquifer)
            Aquifer.Inflow ground = env.aquifer().inflow(magmaPressure, r, env.air().pressurePa(), c.waterDensityKgPerM3);
            aquifer = ground.kgPerS();
            if (ground.depthM() == ground.depthM()) env = env.withAquiferDepth(ground.depthM());
        }
        if (!(aquifer == aquifer)) aquifer = 0;
        if (withWater) o.aquiferKgPerS = aquifer;
        if (withWater && (waterDepth > 0 || aquifer > 0)) {
            // The water is what flows over the vent's rim (weir) plus what the ground lets into the conduit (the aquifer).
            // What it does is Wohletz's: mixed with the magma to equilibrium, then expanded (MagmaWater). The wet share is
            // the magma it fragments. Below the peak ratio R* the water is the limit: it meets W/R* of the magma at the
            // optimum. Past it all the magma meets the water and fragments as the work allows, η(R)/η(R*). Both are
            // closures (flag). Under standing water the jet mixes with it over h_m = 6 W (SubmarineJet): the share d / h_m of
            // it mixes, evenly over the height, so its steam expands only to the water's pressure where it mixes, at the
            // mean height of that mixing, min(d, h_m) / 2 over the vent (flag), and condenses there. The rest goes up unmixed
            // and expands to the air at the water's surface. The share the water fragments falls with the work it can do:
            // each expansion's share is scaled by its peak work over that of the same water let out at the air (flag; the
            // old e^(-h/L) suppression is gone).
            double weir = weirKgPerS(c, shape.rimM(), Math.max(0, env.weirHeadM()));
            double waterFlux = weir + aquifer;
            double ratio = waterFlux / erupted;
            o.rimWaterKgPerS = weir;
            double width = 2 * r, mixing = SubmarineJet.mixedShare(width, waterDepth);
            Wet[] parts = new Wet[mixing > 0 ? 2 : 1];
            parts[0] = Wet.of(ratio, waterConditions(in, m, env, ambient, weir, aquifer, env.air().pressurePa(), magmaPressure).quantised(), 1 - mixing, null);
            if (mixing > 0) {
                double mixedAtM = Math.min(waterDepth, SubmarineJet.mixingHeightM(width)) / 2;
                double mixedPa = env.air().pressurePa() + c.waterDensityKgPerM3 * g * (waterDepth - mixedAtM);
                parts[1] = Wet.of(ratio, waterConditions(in, m, env, ambient, weir, aquifer, mixedPa, magmaPressure).quantised(), mixing, parts[0].peak());
            }
            double wet = parts[0].share();
            if (mixing > 0) wet = parts[0].weight() * parts[0].share() + parts[1].weight() * parts[1].share();
            double dry = 1 - wet;
            lava *= dry;
            bombs *= dry;
            fountain *= dry;
            burst *= dry;
            column *= dry;
            glass *= dry; // water fragments melt brittly: no glass of its own
            columnGas *= dry;
            pdc *= dry;
            // the magma the water fragmented goes up the column with that water and its own gas; the
            // column's heat balance decides whether it rises or collapses (Koyaguchi & Woods 1996)
            // water fragments melt brittly, by thermal shock, into fine ash (Wohletz 1983; flagged: the brittle ash median stands
            // in for it); the column's median is the mass-weighted geometric mean of the two (a lumped mixture)
            double magmatic = column, magmaticGas = columnGas, wetKg = erupted * wet;
            column += wetKg;
            if (column > 0) columnMedian = Math.exp((magmatic * Math.log(columnMedian) + wetKg * Math.log(c.ashMedianM)) / column);
            columnGas += wetKg * carriedGas;
            o.wetKgPerS = wetKg;
            o.waterMagmaRatio = ratio;
            if (wetKg > 0) {
                // the water leaves its expansion part condensed (liquid) and part steam, at the expanded temperature; the
                // fragments it left stay at the equilibrium temperature, their gas with them (lumped)
                double fragmentsHeat = 0, gasHeat = 0, steamHeat = 0, work = 0, pressure = 0, temperature = 0, weighed = 0;
                for (Wet part : parts) {
                    if (part.mix() == null) continue;
                    double kg = parts.length == 1 ? wetKg : erupted * part.weight() * part.share();
                    if (!(kg > 0)) continue;
                    MagmaWater.Mix mix = part.mix();
                    MagmaWater.Conditions at = part.at();
                    double water = kg * part.engaged(), liquid = water * mix.condensedShare(), steam = water - liquid;
                    columnWater += liquid;
                    columnSteam += steam;
                    fragmentsHeat += kg * (1 - carriedGas) * mix.temperatureK();
                    gasHeat += kg * carriedGas * mix.temperatureK();
                    steamHeat += steam * mix.expandedK();
                    work += kg * part.peak().conversion() * at.magmaHeatCapacity() * (at.magmaK() - at.waterK());
                    pressure += kg * mix.pressurePa();
                    temperature += kg * mix.temperatureK();
                    weighed += kg;
                }
                if (weighed > 0) {
                    double cs = c.clastHeatCapacityJPerKgK, cv = Column.C_VAPOUR;
                    double heat = cs * (magmatic * (1 - carriedGas) * m.temperatureK() + fragmentsHeat)
                            + cv * (magmaticGas * m.temperatureK() + gasHeat + steamHeat);
                    double capacity = cs * column * (1 - carriedGas) + cv * (columnGas + columnSteam);
                    if (capacity > 0) columnTemperature = heat / capacity;
                    o.wetWorkW = work;
                    // one part: its own equilibrium as it is; two: their mean by the magma each fragments
                    o.steamPressurePa = parts.length == 1 ? parts[0].mix().pressurePa() : pressure / weighed;
                    o.steamTemperatureK = parts.length == 1 ? parts[0].mix().temperatureK() : temperature / weighed;
                }
            }
        }
        o.columnKgPerS = column;
        o.columnGlassKgPerS = glass;
        // The glass is hair where its ligaments freeze before they break, else tears (Villermaux 2012, {@link Filament}): the
        // clots blown by the air at the jet's speed, cooled by that air (flags: the whole jet speed as the clots' slip
        // against the air, as at the jet's edge; the glass transition as where they are solid; one surface tension).
        if (glass > 0) {
            double airC = air[0] - 273.15;
            double ratio = Filament.freezeOverBreak(jetSpeed, air[2], rho, o.exitViscosityPaS, c.thermalDiffusivityM2PerS,
                    Filament.SURFACE_TENSION_N_PER_M, m.temperatureC(), Magma.glassTransitionC(m.silicaWt(), o.residualWaterWt), airC);
            o.columnHairKgPerS = ratio < 1 ? glass : 0;
        }
        o.columnGrainMedianM = columnMedian;
        o.columnGasKgPerS = columnGas;
        o.columnWaterKgPerS = columnWater;
        o.columnSteamKgPerS = columnSteam;
        o.columnTemperatureK = columnTemperature;
        // a magmatic jet leaves at its own speed; a steam-blast mixture at its sound speed √(n R T), choked at the
        // vent (Woods & Bower 1995; flagged: the vent's real geometry is not modelled)
        double mixtureGas = column > 0 ? (columnGas + columnSteam) / (column + columnSteam + columnWater) : 0;
        o.columnSpeedMPerS = jetSpeed > 0 ? jetSpeed : Math.sqrt(mixtureGas * Magma.WATER_GAS_CONSTANT * columnTemperature);

        o.massRateKgPerS = erupted;
        o.lavaKgPerS = lava;
        o.bombKgPerS = bombs;
        // the drained lava is thrown again with the fountain, all of it as clots (flag: none of it goes up the column)
        o.fountainKgPerS = fountain + recycled;
        o.recycledKgPerS = recycled;
        o.burstKgPerS = burst;
        o.bombDiameterM = bombSize;
        o.bombsPerS = bombs / (c.clastDensityKgPerM3 * Math.PI / 6 * bombSize * bombSize * bombSize);
        o.ashKgPerS = column;
        o.pdcKgPerS = pdc;
        o.domeCollapseKgPerS = pdc;
        o.fountainHeightM = jetSpeed * jetSpeed / (2 * g);
        o.h2oKgPerS = rising * gasFraction;
        species(o, m, erupted, ambient);
        o.magmaDensityKgPerM3 = rho;
        o.ascentSpeedMPerS = speed;
        o.drivingPressurePa = drive;
        o.drainM3PerS = erupted / rho;
        // under standing water the column's jet first goes through the water (Head & Wilson 2003): the vent's width is the
        // pipe's diameter or the slot's width, the water at the air's temperature over it (flag, as for the magma's water)
        if (withWater && waterDepth > 0) submerge(o, c, 2 * r, waterDepth, ambient, air[0], rho);
        return o;
    }

    /**
     * A conduit whose feed does not lift its column to the vent (products wet-fill). Its column stands on the feed with its top at
     * the level the head balance puts it ({@link ConduitPressure#standing}), under what stands in the hole over it
     * ({@link ConduitHole}). Where that top is dry, or the conduit has no hole, or no flow runs through the hole (at rest: its water
     * at the table's head, none let in), nothing erupts, as before.
     *
     * <p>Where the top stands under the water table, in the flooded hole or the saturated diatreme fill, the water there breaks up
     * the magma that rises to it (fuel–coolant interaction at the level; Valentine et al. 2017, read: magma intrudes the wet fill
     * and explodes there; White &amp; Ross 2011, read: intra-diatreme fragmentation zones fed by a dike from below). The mix is
     * carried up through the hole: the outlet is the level, not the vent.
     * <ul>
     * <li>The water is what the ground lets into the hole over the level ({@link Aquifer}): the hole drawn to the vent's
     * pressure, the mix carrying its water up as fast as it comes ({@link ConduitPressure#drawn}; flag).</li>
     * <li>It mixes at the level, confined by all that stands in the hole over it ({@link ConduitPressure#confinementPa}), as
     * {@link MagmaWater} has it, and expands to the air.</li>
     * <li>The water breaks up W / R* of magma at the peak ratio R* (the share {@link Wet} gives below the peak). That is what
     * flows: the magma rises to the level as fast as the water there takes it up, all of it broken up. With more magma than
     * that, its top would rise out of the water and the magma reach the vent (White &amp; Ross 2011, Valentine et al. 2017:
     * a high supply overwhelms the water and the eruption turns magmatic); with less, the water would take its top down.</li>
     * <li>Flags: the head the flow itself needs over the static level is left out (its wall friction; for basalt at these
     * rates millimetres); the standing water over the vent does not take part (its weir would run into an empty hole, not
     * onto a magma under water); a fissure's slot takes the ground's water by its share of the strike.</li>
     * </ul>
     */
    private static VentOutput wetFill(ConduitInput in, Shape shape, Magma m, VentEnvironment env, double aquifer, double ambient, double chamber,
                                      double cloudScale, boolean withWater, ConduitPressure[] profile) {
        VentOutput o = new VentOutput();
        ConduitConfig c = in.config();
        double length = in.lengthM(), rho = m.density(), g = Magma.GRAVITY;
        ConduitHole hole = env.hole();
        ConduitPressure stand = ConduitPressure.standing(ambient, chamber, length, rho, hole);
        double level = stand.levelM(), top = hole != null && hole.wet() && hole.drawn() ? hole.waterFromM() : Double.POSITIVE_INFINITY;
        if (!(level > top) || !(level < length)) {
            if (profile != null) profile[0] = stand;
            return o;
        }
        ConduitPressure drawn = stand.drawn();
        if (profile != null) profile[0] = drawn;
        double air = env.air().pressurePa(), water;
        if (env.aquifer() != null) water = env.aquifer().inflow(drawn, in.radiusM(), air, c.waterDensityKgPerM3).kgPerS() / Math.max(1, cloudScale);
        else water = aquifer == aquifer ? Math.max(0, aquifer) : 0;
        if (!(water > 0)) return o;
        MagmaWater.Conditions at = waterConditions(in, m, env.withAquiferDepth(level), ambient, 0, water, air, drawn).quantised();
        MagmaWater.Peak peak = MagmaWater.peak(at);
        if (!(peak.conversion() > 0) || !(peak.ratio() > 0)) return o;
        double erupted = water / peak.ratio();
        o.wetFill = true;
        o.massRateKgPerS = erupted;
        o.drainM3PerS = erupted / rho;
        o.magmaDensityKgPerM3 = rho;
        o.ascentSpeedMPerS = erupted / (rho * shape.areaM2());
        // what the feed lacks to lift the level to the water's top, where the state ends (flag: the pressure scale its
        // relaxation is stepped on; the flow's own friction is left out)
        o.drivingPressurePa = Math.max(1, rho * g * (level - top) - (hole.loadPa(level) - hole.loadPa(top)));
        o.fragmentationDepthM = level;
        o.waterMagmaRatio = peak.ratio();
        o.aquiferKgPerS = withWater ? water : 0;
        double dissolved = Math.min(m.waterWt(), Magma.waterSolubilityWt(ambient)), gas = (m.waterWt() - dissolved) / 100;
        o.residualWaterWt = dissolved;
        o.exitViscosityPaS = m.viscosity(dissolved);
        o.exitTemperatureK = m.temperatureK();
        o.exitGasFraction = gas;
        o.porosity = 0;
        o.grainMedianM = c.ashMedianM;
        o.grainSigmaPhi = c.clastSigmaPhi;
        o.bombDiameterM = c.fluidClastMedianM;
        // all of it broken up by the water, carried up the hole with that water and its own gas (flag: the magma's gas all let
        // out by the vent's pressure, as the flowing conduit's carried gas)
        MagmaWater.Mix mix = peak.mix();
        double liquid = water * mix.condensedShare(), steam = water - liquid, columnGas = erupted * gas;
        o.wetKgPerS = erupted;
        o.wetWorkW = erupted * peak.conversion() * at.magmaHeatCapacity() * (at.magmaK() - at.waterK());
        o.steamPressurePa = mix.pressurePa();
        o.steamTemperatureK = mix.temperatureK();
        o.columnKgPerS = o.ashKgPerS = erupted;
        o.columnGasKgPerS = columnGas;
        o.columnWaterKgPerS = liquid;
        o.columnSteamKgPerS = steam;
        o.columnGrainMedianM = c.ashMedianM;
        double cs = c.clastHeatCapacityJPerKgK, cv = Column.C_VAPOUR;
        double heat = cs * erupted * (1 - gas) * mix.temperatureK() + cv * (columnGas * mix.temperatureK() + steam * mix.expandedK());
        double capacity = cs * erupted * (1 - gas) + cv * (columnGas + steam);
        o.columnTemperatureK = capacity > 0 ? heat / capacity : m.temperatureK();
        // a steam-blast mixture leaves at its sound speed, choked at the vent, as the flowing conduit's wet column
        double mixtureGas = (columnGas + steam) / (erupted + steam + liquid);
        o.columnSpeedMPerS = Math.sqrt(mixtureGas * Magma.WATER_GAS_CONSTANT * o.columnTemperatureK);
        o.h2oKgPerS = erupted * gas;
        species(o, m, erupted, ambient);
        double waterDepth = Math.max(0, env.waterDepthM());
        if (withWater && waterDepth > 0) {
            double[] airAt = new double[5];
            env.air().at(0, airAt);
            submerge(o, c, 2 * shape.a(), waterDepth, ambient, airAt[0], rho);
        }
        return o;
    }

    /**
     * The gases other than the water the magma's flow drives ({@link VentOutput#h2oKgPerS} set before): what {@code eruptedKgPerS}
     * of magma lets out at the vent's pressure, and the total.
     */
    private static void species(VentOutput o, Magma m, double eruptedKgPerS, double ambientPa) {
        // CO2 is all but insoluble at the vent; sulfur leaves by its gas/melt partition into the gas that left.
        // Flagged: only water drives the conduit dynamics above; the other species ride along.
        double[] gasWt = new double[3];
        m.exsolved(ambientPa, gasWt);
        o.co2KgPerS = eruptedKgPerS * gasWt[1] / 100;
        double sulfur = eruptedKgPerS * gasWt[2] / 100;
        // above 400 °C the sulfur in the gas is SO2 (the share (T − 100)/300 of the fumarole fit)
        double so2Share = Math.clamp((m.temperatureC() - 100) / 300, 0, 1);
        o.so2KgPerS = sulfur * so2Share * 64.07 / 32.065;
        o.h2sKgPerS = sulfur * (1 - so2Share) * 34.08 / 32.065;
        // Cl and F leave the same way, by their fluid/melt partitions; at magmatic temperature they are HCl and HF
        double[] halogenWt = new double[2];
        m.exsolvedHalogens(ambientPa, halogenWt);
        o.hclKgPerS = eruptedKgPerS * halogenWt[0] / 100 * HCL_PER_CL;
        o.hfKgPerS = eruptedKgPerS * halogenWt[1] / 100 * HF_PER_F;
        // Their hydrogen comes from the water that left: half a molecule of H2O per HCl or HF. The oxygen of that water
        // stays in the melt, where it oxidises iron (flag), so the gas is lighter than the volatiles by that oxygen alone.
        double hydrogenKmolPerS = o.hclKgPerS / HCL_MOLAR_MASS + o.hfKgPerS / HF_MOLAR_MASS;
        o.h2oKgPerS = Math.max(0, o.h2oKgPerS - hydrogenKmolPerS / 2 * H2O_MOLAR_MASS);
        o.gasKgPerS = o.h2oKgPerS + o.co2KgPerS + o.so2KgPerS + o.h2sKgPerS + o.hclKgPerS + o.hfKgPerS;
    }

    /**
     * The column's jet through the water standing {@code depthM} over the vent ({@link SubmarineJet}). Of what leaves the vent
     * for the column, the share d / h_m mixes with the water: its steam condenses and its CO2, sulfur gases and halogens
     * dissolve (flag: all of them, as Head &amp; Wilson have it for CO2); they go into the water, not the air, and are booked
     * there ({@link VentOutput#dissolvedKgPerS}). The rest goes up as it left the vent. The mixed share rises to h_f: past
     * the surface it goes on into the air from there at √(u² − 2 g d), wet and at the mixed temperature; short of it, it is
     * the submarine fountain, whose mass falls back as density currents (booked with {@link VentOutput#pdcKgPerS}). The
     * column then starts at the surface with what passed it: its speed the passing shares' root mean square by mass, its
     * temperature theirs by heat capacity (flags). The steam's density at the vent is an ideal gas's.
     */
    private static void submerge(VentOutput o, ConduitConfig c, double widthM, double depthM, double ambientPa, double waterK, double rockDensity) {
        double up = o.columnKgPerS;
        if (!(up > 0)) return;
        double x = Math.clamp(o.exitGasFraction, 0, 1);
        double solids = up * (1 - x), gas = Math.max(0, o.columnGasKgPerS), steam = Math.max(0, o.columnSteamKgPerS),
                liquid = Math.max(0, o.columnWaterKgPerS);
        double vapour = gas + steam, total = solids + vapour + liquid, t = o.columnTemperatureK, uv = o.columnSpeedMPerS;
        double volume = solids / rockDensity + vapour * Magma.WATER_GAS_CONSTANT * t / ambientPa + liquid / c.waterDensityKgPerM3;
        if (!(total > 0 && volume > 0)) return;
        SubmarineJet.Mixed jet = SubmarineJet.mix(total / volume, uv, t, vapour / total, 0, liquid / total, rockDensity,
                c.clastHeatCapacityJPerKgK, ambientPa, c.waterDensityKgPerM3, waterK);
        double mixing = SubmarineJet.mixedShare(widthM, depthM), keep = 1 - mixing;
        double surface = jet.surfaceSpeedMPerS(depthM);
        boolean passes = surface > 0;
        o.submarineMixedKgPerS = mixing * up;
        o.submarineRiseM = jet.riseM();
        o.submarineTemperatureK = jet.temperatureK();
        o.submarineDensityKgPerM3 = jet.densityKgPerM3();

        // the mixed share's gas goes into the water: of each species the share the column's gas carries (as the buoyant share
        // reads it, VentOutput.buoyantGasShare), times the share that mixed
        double carried = o.h2oKgPerS > 0 ? Math.clamp(gas / o.h2oKgPerS, 0, 1) : 0, f = mixing * carried;
        o.dissolvedH2oKgPerS = o.h2oKgPerS * f;
        o.dissolvedCo2KgPerS = o.co2KgPerS * f;
        o.dissolvedSo2KgPerS = o.so2KgPerS * f;
        o.dissolvedH2sKgPerS = o.h2sKgPerS * f;
        o.dissolvedHclKgPerS = o.hclKgPerS * f;
        o.dissolvedHfKgPerS = o.hfKgPerS * f;
        o.h2oKgPerS -= o.dissolvedH2oKgPerS;
        o.co2KgPerS -= o.dissolvedCo2KgPerS;
        o.so2KgPerS -= o.dissolvedSo2KgPerS;
        o.h2sKgPerS -= o.dissolvedH2sKgPerS;
        o.hclKgPerS -= o.dissolvedHclKgPerS;
        o.hfKgPerS -= o.dissolvedHfKgPerS;
        o.dissolvedKgPerS = o.dissolvedH2oKgPerS + o.dissolvedCo2KgPerS + o.dissolvedSo2KgPerS + o.dissolvedH2sKgPerS + o.dissolvedHclKgPerS
                + o.dissolvedHfKgPerS;
        o.gasKgPerS = o.h2oKgPerS + o.co2KgPerS + o.so2KgPerS + o.h2sKgPerS + o.hclKgPerS + o.hfKgPerS;

        // what goes on up from the surface: the unmixed share as it was, and the mixed share where it passes
        double mixedKg = mixing * total * (1 + jet.entrainedKgPerKg());
        double column = keep * up + (passes ? mixing * up : 0);
        double water = keep * liquid + (passes ? mixedKg - mixing * solids : 0);
        double unmixedKg = keep * total, passedKg = passes ? mixedKg : 0;
        double cs = c.clastHeatCapacityJPerKgK, cv = Column.C_VAPOUR, cw = Column.C_WATER;
        double hot = keep * (cs * solids + cv * vapour + cw * liquid), cold = passes ? cs * mixing * solids + cw * (water - keep * liquid) : 0;
        if (hot + cold > 0) o.columnTemperatureK = (hot * t + cold * jet.temperatureK()) / (hot + cold);
        o.columnSpeedMPerS = unmixedKg + passedKg > 0 ? Math.sqrt((unmixedKg * uv * uv + passedKg * surface * surface) / (unmixedKg + passedKg)) : 0;
        o.columnGasKgPerS = keep * gas;
        o.columnSteamKgPerS = keep * steam;
        o.columnWaterKgPerS = water;
        double passing = column / up;
        o.columnGlassKgPerS *= passing;
        o.columnHairKgPerS *= passing;
        o.wetSurfacedKgPerS = o.wetKgPerS * passing;
        o.columnKgPerS = column;
        o.ashKgPerS = column;
        if (!passes && mixing > 0) {
            o.submarineFountainKgPerS = mixing * up;
            o.submarineRunoutM = jet.runoutM();
            o.pdcKgPerS += o.submarineFountainKgPerS;
        }
    }

    /**
     * Solves the eruption column of an output under the air over its vent ({@link Column}) and splits
     * what went up into ash (the buoyant column) and collapse (pyroclastic density currents). Sets the
     * column's top and neutral heights. Call again after {@link VentOutput#scaleRates}.
     */
    public static VentOutput column(VentOutput o, Column.Air air, ConduitConfig c) {
        // what an earlier split let fall back is taken out again, so that the split can be made again
        fall(o, -o.columnFallKgPerS, c);
        double up = o.columnKgPerS;
        o.column = null;
        o.plumeHeightM = o.neutralHeightM = 0;
        o.pdcKgPerS = o.domeCollapseKgPerS + o.submarineFountainKgPerS;
        o.ashKgPerS = o.glassKgPerS = o.hairKgPerS = 0;
        if (!(up > Column.MIN_SOURCE_KG_PER_S)) {
            o.pdcKgPerS += Math.max(0, up); // a trace too small to rise: it settles with the flows
            return o;
        }
        double solids = up * (1 - Math.clamp(o.exitGasFraction, 0, 1));
        Column.Result r = Column.solve(new Column.Source(solids, o.columnGasKgPerS + o.columnSteamKgPerS, o.columnWaterKgPerS, o.columnSpeedMPerS, o.columnTemperatureK,
                c.clastHeatCapacityJPerKgK, c.clastDensityKgPerM3, c.columnWindEntrainment, o.columnGrainMedianM,
                o.grainSigmaPhi, o.carriedSizeM > 0 ? o.carriedSizeM : Double.POSITIVE_INFINITY, c.clastDragCoefficient), air);
        if (r == null) {
            // nothing drives it up: it slumps from the vent as a density current
            o.pdcKgPerS += up;
            return o;
        }
        o.column = r;
        double falling = solids * r.fallShare();
        fall(o, falling, c);
        o.pdcKgPerS += up * r.collapseShare();
        o.ashKgPerS = Math.max(0, up * (1 - r.collapseShare()) - falling);
        // the glass is among the finest of the column: it goes up in the buoyant share, and the fall-back (the coarsest) takes none
        o.glassKgPerS = Math.min(o.ashSolidsKgPerS(), Math.max(0, o.columnGlassKgPerS) * (1 - r.collapseShare()));
        o.hairKgPerS = o.columnGlassKgPerS > 0 ? o.glassKgPerS * Math.clamp(o.columnHairKgPerS / o.columnGlassKgPerS, 0, 1) : 0;
        o.plumeHeightM = r.topM();
        o.neutralHeightM = r.neutralM();
        return o;
    }

    /** Books clasts falling back from the column (kg/s; negative takes them out) as bombs: the launcher lands them all. */
    private static void fall(VentOutput o, double kgPerS, ConduitConfig c) {
        if (kgPerS == 0) return;
        double d = o.bombDiameterM;
        o.bombKgPerS += kgPerS;
        if (d > 0) o.bombsPerS += kgPerS / (c.clastDensityKgPerM3 * Math.PI / 6 * d * d * d);
        o.columnFallKgPerS += kgPerS;
        // they leave with the jet: the bombs' launch speed is the jet's and the bursts' by mass, as before
        double jet = o.bombKgPerS - o.burstKgPerS;
        o.bombSpeedMPerS = o.bombKgPerS > 0 ? (jet * o.jetSpeedMPerS + o.burstKgPerS * o.burstSpeedMPerS) / o.bombKgPerS : 0;
    }

    /**
     * (2/3)^{3/2}: critical flow over a broad-crested weir, Q = (2/3)^{3/2} √g b H^{3/2} (USBR Water Measurement Manual 2001,
     * eq. 2-38, read, after Bos 1989; Henderson 1966 **verify**). The theoretical discharge: the manual's discharge and
     * velocity coefficients C_d and C_v are left out (flag).
     */
    static final double WEIR = Math.pow(2.0 / 3.0, 1.5);

    /**
     * Standing water running over a submerged vent's rim into the conduit (kg/s): critical flow over a broad-crested weir of
     * the rim's length b under the water's head h (flag: the water's speed of approach and the rim's shape are left out). The
     * head is {@link VentEnvironment#weirHeadM}: the water's surface over the spill level of the depression the vent lies in,
     * else the depth over the vent (products P15b). The confining pressure stays the depth over the vent.
     */
    static double weirKgPerS(ConduitConfig c, double rimM, double depthM) {
        if (!(depthM > 0) || !(rimM > 0)) return 0;
        return c.waterDensityKgPerM3 * WEIR * Math.sqrt(Magma.GRAVITY) * rimM * depthM * Math.sqrt(depthM);
    }

    /**
     * The water's work under one expansion: its conditions, their peak and mix at the present ratio, and the share of the
     * magma it fragments (0 where it does no work). {@code weight} is the share of the jet it stands for; {@code air} the peak
     * of the same water let out at the air, against which the share is scaled (null: this is that one).
     */
    private record Wet(MagmaWater.Conditions at, MagmaWater.Peak peak, MagmaWater.Mix mix, double share, double engaged, double weight) {
        static Wet of(double ratio, MagmaWater.Conditions at, double weight, MagmaWater.Peak air) {
            MagmaWater.Peak peak = MagmaWater.peak(at);
            if (!(peak.conversion() > 0)) return new Wet(at, peak, null, 0, 0, weight);
            double mixed = Math.max(ratio, peak.ratio());
            // below the peak ratio the water mixes at the peak: the peak's own mix, solved once with it
            MagmaWater.Mix mix = mixed == peak.ratio() ? peak.mix() : MagmaWater.mix(mixed, at);
            double share = Math.min(1, ratio < peak.ratio() ? ratio / peak.ratio() : mix.conversion() / peak.conversion());
            if (air != null) share *= air.conversion() > 0 ? Math.min(1, peak.conversion() / air.conversion()) : 0;
            return new Wet(at, peak, mix, share, mixed, weight); // engaged: kg of water per kg of the wet magma
        }
    }

    /**
     * What the external water meets the magma at ({@link MagmaWater}). The standing water mixes at the hydrostatic pressure
     * over the vent, and the weight of the debris over it ({@link ConduitHole}); the groundwater at what confines it where it
     * meets the magma ({@code magma}, {@link ConduitPressure#confinementPa}): the magma's own pressure where it enters, or at the
     * magma's level all that stands in the hole over it. At the mean depth of its inflow ({@link VentEnvironment#aquiferDepthM},
     * else the middle of the conduit). With both, the pressure is their mean by mass (flag). Without a profile (no conduit to
     * flow through) the vent's.
     * The water is at the air's temperature over the vent (flag: the ground's own temperature is left out); the magma's
     * heat capacity is the clasts'. The water expands to {@code expandPa}: the air's, or for the share of the magma that
     * mixes with standing water, the water's pressure at the mean height of that mixing, min(d, h_m) / 2 over the vent
     * ({@link SubmarineJet#mixingHeightM}).
     */
    static MagmaWater.Conditions waterConditions(ConduitInput in, Magma m, VentEnvironment env, double ambientPa, double weirKgPerS,
                                                 double aquiferKgPerS, double expandPa, ConduitPressure magma) {
        ConduitConfig c = in.config();
        double depth = env.aquiferDepthM();
        if (!(depth == depth)) depth = in.lengthM() / 2;
        double ground = magma != null ? magma.confinementPa(Math.clamp(depth, 0, in.lengthM())) : ambientPa;
        double over = magma != null ? magma.confinementPa(0) - magma.pressurePa(0) + ambientPa : ambientPa;
        double total = weirKgPerS + aquiferKgPerS;
        double pressure = total > 0 ? (weirKgPerS * over + aquiferKgPerS * ground) / total : env.waterDepthM() > 0 ? over : ground;
        double[] air = new double[5];
        env.air().at(0, air);
        return new MagmaWater.Conditions(m.temperatureK(), c.clastHeatCapacityJPerKgK, air[0], pressure, expandPa);
    }

    /**
     * The water/magma mass ratio of most work for this conduit's magma in these surroundings ({@link MagmaWater#peak}): the
     * groundwater's where none stands over the vent, else the standing water's and the groundwater's by their present inflow;
     * expanded to the air (a scale for {@link StyleSolver#holds}). The groundwater meets the magma at the conduit's pressure
     * under this overpressure ({@link #pressure}, one drain solve).
     */
    public static double optimalWaterRatio(ConduitInput in, Magma m, double overpressurePa, VentEnvironment env) {
        double depth = Math.max(0, env.waterDepthM());
        double ambient = env.air().pressurePa() + in.config().waterDensityKgPerM3 * Magma.GRAVITY * depth;
        double rim = 2 * Math.PI * in.radiusM();
        if (in.slotted()) {
            double[] widths = in.fissure().widthsAt(in.radiusM());
            rim = 0;
            for (int i = 0; i < widths.length; i++) rim += Shape.slot(in.fissure().lengthsM()[i], widths[i], 1).rimM();
        }
        double weir = weirKgPerS(in.config(), rim, Math.max(0, env.weirHeadM()));
        return MagmaWater.peak(waterConditions(in, m, env, ambient, weir, Math.max(0, env.aquiferInflowKgPerS()), env.air().pressurePa(),
                pressure(in, m, overpressurePa, env)).quantised()).ratio();
    }

    /**
     * The melt's peak speed over its mean in laminar flow: 2 in a pipe (Poiseuille; Ishii 1977, C∞ for laminar flow), 1.5 in a
     * slot (plane Poiseuille). Nicklin et al. 1962 (as Abubakar &amp; Matar 2021 cite them): a slug's C1 is this ratio.
     */
    static final double PEAK_LAMINAR_PIPE = 2, PEAK_LAMINAR_SLOT = 1.5;
    /** C∞ for turbulent flow: 1.2 in a round tube, 1.35 in a rectangular channel (Ishii 1977 eq. 68, read). */
    static final double PEAK_TURBULENT_PIPE = 1.2, PEAK_TURBULENT_SLOT = 1.35;

    /**
     * How the gas moves through the coherent magma ({@link ConduitPressure.Gas}). C∞ is the laminar and the turbulent value
     * by the laminar share of the wall friction at the flow's speed (flag). A slug rises at Fr √(g D), Fr Viana et al.'s at
     * large Eötvös number (Abubakar &amp; Matar 2021 eq. 3.1), D the pipe's diameter or the slot's width (flag).
     */
    private static ConduitPressure.Gas gas(ConduitConfig c, Shape shape, double eta, double rho, double speed, double bubbleRise, double coalesced) {
        return new ConduitPressure.Gas(speed, peakOverMean(c, shape, eta, rho, speed), slugMPerS(shape, eta, rho), bubbleRise, coalesced);
    }

    /** C∞ at the melt's mean speed {@code speed}: the laminar and the turbulent value by the laminar share of the wall friction (flag). */
    private static double peakOverMean(ConduitConfig c, Shape shape, double eta, double rho, double speed) {
        double a = shape.a(), laminar = shape.laminar() * eta * speed / (a * a), turbulent = c.frictionFactor * rho * speed * speed / (4 * a);
        double share = laminar + turbulent > 0 ? laminar / (laminar + turbulent) : 1;
        boolean slot = shape.slotLengthM() > 0;
        return share * (slot ? PEAK_LAMINAR_SLOT : PEAK_LAMINAR_PIPE) + (1 - share) * (slot ? PEAK_TURBULENT_SLOT : PEAK_TURBULENT_PIPE);
    }

    /**
     * The work a kilogram of gas at pressure ratio {@code ratio} over the air does on what it throws as it expands isothermally
     * to the air's pressure, over R T: ln(p/p0) − 1 + p0/p, the expansion work less the work done on the air, p0 ΔV.
     */
    static double burstWork(double ratio) {
        if (!(ratio > 1)) return 0;
        // near 1 the two terms cancel: the series (x − 1)²/2 − (x − 1)³·2/3 + … keeps the precision
        double x = ratio - 1;
        return x < 1e-3 ? x * x / 2 - 2 * x * x * x / 3 : Math.log(ratio) - 1 + 1 / ratio;
    }

    /** A slug's rise speed through still melt, Fr √(g D) (m/s; {@link #gas}). */
    private static double slugMPerS(Shape shape, double eta, double rho) {
        double diameter = 2 * shape.a();
        return slugFroude(rho * Math.sqrt(Magma.GRAVITY * diameter * diameter * diameter) / eta) * Math.sqrt(Magma.GRAVITY * diameter);
    }

    /** The wall friction per metre on the mean speed u (Pa/m): (λ η / a²) u + f ρ u² / (4a) ({@link Shape}); {@link #speed}'s inverse. */
    private static double friction(ConduitConfig c, Shape shape, double eta, double rho, double u) {
        double a = shape.a();
        return shape.laminar() * eta * u / (a * a) + c.frictionFactor * rho * u * u / (4 * a);
    }

    /**
     * The rise speed's root is found to this share of it, or R to this share of the wall friction (numerical), in at most this
     * many conduit profiles.
     */
    static final double RISE_TOLERANCE = 1e-8;
    static final int RISE_PASSES = 60;

    /**
     * The melt's mean rise speed through the coherent magma (m/s), its bubbles weighed (owner decision of step 5g-tail): the
     * largest root of R(u) = B + W(u) − F(u) L_c = 0.
     * <ul>
     * <li>B ({@code basePa}) is what drives the column with its coherent magma taken bubble-free: the overpressure and the
     * buoyancy, the fragmented part's included.</li>
     * <li>W(u) is what the bubbles take off the coherent column's weight at that speed
     * ({@link ConduitPressure#bubbleWeightPa}), the drift-flux profile hung from the coherent magma's top at {@code topPa}. The
     * gas's share grows with the speed: slow magma lets its gas rise through it, fast magma carries it.</li>
     * <li>F(u) L_c is the wall friction over the coherent length ({@link #friction}).</li>
     * </ul>
     * R(0) = B. W ≥ 0 grows with u to a bound, and F L_c grows without one, so R falls with u past its peak (taken concave).
     * <ul>
     * <li>B &gt; 0: one root. R = W ≥ 0 at the bubble-free speed F(u) L_c = B: a start from below. One step of the fixed point
     * u = F⁻¹((B + W(u)) / L_c), then the secant up.</li>
     * <li>B ≤ 0 (the feed under the pressure that holds a bubble-free column to the vent): none, or the largest of two, the
     * gassy branch. W is at most φ / (1 − φ) of the pressure span over which the gas exsolves, so R &lt; 0 at F(u) L_c = B + that
     * bound: a start from above, then the secant down (the chord of a concave R never passes the root). Where R turns to rise
     * with u before a root, no root lies above its peak: the branch has ended and nothing flows (0).</li>
     * <li>Where a step passes the root, Illinois' regula falsi closes on it.</li>
     * </ul>
     * Where the melt's gas is all dissolved at {@code topPa}, W is 0 and this is {@link #speed} under B / L_c, as before the bubbles
     * were weighed.
     */
    private static double riseSpeed(ConduitConfig c, Shape shape, double eta, double rho, double basePa, double coherentM, double topPa, double waterWt,
                                     double rt, double slug, double bubbleRise, double coalesced) {
        double saturation = Magma.waterSaturationPa(waterWt);
        if (!(saturation > topPa) || !(coherentM > 0)) return speed(c, shape, eta, rho, basePa / coherentM);
        double lo, rLo, hi, rHi;
        int pass;
        if (basePa > 0) {
            // R(u₀) = W(u₀) ≥ 0 at the bubble-free speed; the root lies above. The fixed point u = F⁻¹((B + W(u)) / L_c) once,
            // then the secant up from those two (it rises from below while R falls with u)
            lo = speed(c, shape, eta, rho, basePa / coherentM);
            rLo = residualPa(c, shape, eta, rho, basePa, coherentM, topPa, waterWt, rt, slug, bubbleRise, coalesced, lo);
            if (!(rLo > 0)) return lo;
            double u = speed(c, shape, eta, rho, rLo / coherentM + friction(c, shape, eta, rho, lo));
            double r = residualPa(c, shape, eta, rho, basePa, coherentM, topPa, waterWt, rt, slug, bubbleRise, coalesced, u);
            for (pass = 2; r > 0; pass++) {
                if (pass >= RISE_PASSES || close(c, shape, eta, rho, coherentM, u, r)) return u;
                double slope = (r - rLo) / (u - lo);
                // where R still rises with u, the fixed point's step (W(u) = r − B + F(u) L_c)
                double next = slope < 0 ? u - r / slope : speed(c, shape, eta, rho, r / coherentM + friction(c, shape, eta, rho, u));
                if (!(next > u)) return u;
                if (next - u <= RISE_TOLERANCE * u) return next;
                lo = u;
                rLo = r;
                u = next;
                r = residualPa(c, shape, eta, rho, basePa, coherentM, topPa, waterWt, rt, slug, bubbleRise, coalesced, u);
            }
            if (close(c, shape, eta, rho, coherentM, u, r)) return u;
            hi = u;
            rHi = r;
        } else {
            // from above: W is at most φ / (1 − φ) of the pressure span over which the gas exsolves, so R < 0 where
            // F(u) L_c = B + that bound; one fixed-point pass, then the secant down
            double cap = c.fragmentationPorosity / (1 - c.fragmentationPorosity) * (saturation - topPa);
            hi = speed(c, shape, eta, rho, (basePa + cap) / coherentM);
            if (!(hi > 0)) return 0;
            rHi = residualPa(c, shape, eta, rho, basePa, coherentM, topPa, waterWt, rt, slug, bubbleRise, coalesced, hi);
            if (rHi >= 0) return hi;
            double u = speed(c, shape, eta, rho, rHi / coherentM + friction(c, shape, eta, rho, hi));
            if (!(u > 0)) return 0;
            double r = residualPa(c, shape, eta, rho, basePa, coherentM, topPa, waterWt, rt, slug, bubbleRise, coalesced, u);
            for (pass = 2; r < 0; pass++) {
                if (close(c, shape, eta, rho, coherentM, u, r)) return u;
                double slope = (rHi - r) / (hi - u);
                if (!(slope < 0)) return 0; // R rises with u here: past its peak, and no root above it
                if (pass >= RISE_PASSES) return u;
                double next = u - r / slope;
                if (!(next > 0)) next = 0.5 * u;
                if (Math.abs(u - next) <= RISE_TOLERANCE * u) return next;
                hi = u;
                rHi = r;
                u = next;
                r = residualPa(c, shape, eta, rho, basePa, coherentM, topPa, waterWt, rt, slug, bubbleRise, coalesced, u);
            }
            lo = u;
            rLo = r;
        }
        // the root lies between lo (R ≥ 0) and hi (R < 0): Illinois' regula falsi
        int side = 0;
        for (; pass < RISE_PASSES && hi - lo > RISE_TOLERANCE * hi; pass++) {
            double x = (lo * rHi - hi * rLo) / (rHi - rLo);
            if (!(x > lo && x < hi)) x = 0.5 * (lo + hi);
            double rx = residualPa(c, shape, eta, rho, basePa, coherentM, topPa, waterWt, rt, slug, bubbleRise, coalesced, x);
            if (close(c, shape, eta, rho, coherentM, x, rx)) return x;
            if (rx >= 0) {
                lo = x;
                rLo = rx;
                if (side == 1) rHi *= 0.5;
                side = 1;
            } else {
                hi = x;
                rHi = rx;
                if (side == -1) rLo *= 0.5;
                side = -1;
            }
        }
        return lo;
    }

    /** Whether R(u) = {@code r} is within {@link #RISE_TOLERANCE} of the wall friction over the coherent length. */
    private static boolean close(ConduitConfig c, Shape shape, double eta, double rho, double coherentM, double u, double r) {
        return Math.abs(r) <= RISE_TOLERANCE * friction(c, shape, eta, rho, u) * coherentM;
    }

    /** R(u) of {@link #riseSpeed} (Pa). */
    private static double residualPa(ConduitConfig c, Shape shape, double eta, double rho, double basePa, double coherentM, double topPa, double waterWt,
                                     double rt, double slug, double bubbleRise, double coalesced, double u) {
        return basePa + weightPa(c, shape, eta, rho, coherentM, topPa, waterWt, rt, slug, bubbleRise, coalesced, u)
                - friction(c, shape, eta, rho, u) * coherentM;
    }

    /** W(u) of {@link #riseSpeed} (Pa). */
    private static double weightPa(ConduitConfig c, Shape shape, double eta, double rho, double coherentM, double topPa, double waterWt, double rt,
                                   double slug, double bubbleRise, double coalesced, double u) {
        return ConduitPressure.bubbleWeightPa(topPa, coherentM, friction(c, shape, eta, rho, u), rho, waterWt, rt, c.fragmentationPorosity, u,
                peakOverMean(c, shape, eta, rho, u), slug, bubbleRise, coalesced);
    }

    /**
     * A long bubble's Froude number U / √(g D) rising through still liquid, by Viana et al. 2003's correlation at large Eötvös
     * number (as Abubakar &amp; Matar 2021 eq. 3.1 print it, read): 0.34 / (1 + (31.08 / Nf)^1.45)^(1.0295 / 1.45),
     * Nf = ρ √(g D³) / η. Past Nf ≈ 300 it is Dumitrescu's inviscid 0.34; in very viscous liquid it falls as Nf.
     * Magma's surface tension is under 0.4 N/m, so Eo = ρ g D² / σ is past 1e3 for any conduit over 0.2 m (flag).
     */
    static double slugFroude(double nf) {
        if (!(nf > 0)) return 0;
        return 0.34 / Math.pow(1 + Math.pow(31.08 / nf, 1.45), 1.0295 / 1.45);
    }

    /** Mean speed (m/s) under a pressure gradient (Pa/m): laminar (Poiseuille) plus turbulent wall friction ({@link Shape}). */
    private static double speed(ConduitConfig c, Shape shape, double viscosity, double density, double gradient) {
        if (gradient <= 0) return 0;
        double a = shape.a();
        double laminar = shape.laminar() * viscosity / (a * a);
        double turbulent = c.frictionFactor * density / (4 * a);
        return 2 * gradient / (laminar + Math.sqrt(laminar * laminar + 4 * turbulent * gradient));
    }

    /** Gas volume fraction of magma carrying {@code gasFraction} (mass) of free gas at a pressure. */
    public static double porosity(double gasFraction, double density, double rt, double pressure) {
        double gas = gasFraction * rt / pressure, melt = (1 - gasFraction) / density;
        return gas / (gas + melt);
    }

    /** Pressure at which the rising foam reaches the fragmentation porosity; {@code ambient} if it never does. */
    private static double fragmentationPressure(
            ConduitConfig c, double waterWt, double density, double rt, double ambient, double chamber, double dilution) {
        double lo = ambient, hi = chamber;
        if (foam(c, waterWt, density, rt, lo, dilution) <= 0) return ambient;
        if (foam(c, waterWt, density, rt, hi, dilution) >= 0) return chamber;
        for (int i = 0; i < 40; i++) {
            double mid = 0.5 * (lo + hi);
            if (foam(c, waterWt, density, rt, mid, dilution) > 0) lo = mid;
            else hi = mid;
        }
        return 0.5 * (lo + hi);
    }

    /**
     * The foam's porosity over the fragmentation porosity. {@code dilution} is 1 + f, f the degassed melt mixed into a kg of
     * the magma: its gas is shared with the mix (Greenland, Okamura &amp; Stokes 1988 eq. 8).
     */
    private static double foam(ConduitConfig c, double waterWt, double density, double rt, double pressure, double dilution) {
        double gas = Math.max(0, waterWt - Magma.waterSolubilityWt(pressure)) / 100 / dilution;
        return porosity(gas, density, rt, pressure) - c.fragmentationPorosity;
    }

    /** Mass share of log-normal clasts (median {@code median}) finer than {@code size}. */
    private static double finerThan(ConduitConfig c, double size, double median) {
        double z = Math.log(size / median) / Math.log(2) / c.clastSigmaPhi;
        return 0.5 * (1 + erf(z / Math.sqrt(2)));
    }

    /** Abramowitz & Stegun 7.1.26, |error| < 1.5e-7. */
    private static double erf(double x) {
        double t = 1 / (1 + 0.3275911 * Math.abs(x));
        double y = 1 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592)
                * t * Math.exp(-x * x);
        return x >= 0 ? y : -y;
    }
}
