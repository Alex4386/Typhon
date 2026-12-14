package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.physics.Magma;

/**
 * The metals a site's supply carries: batch melting of the mantle source, then one closed Rayleigh
 * step that takes the primary melt to the supply's silica in the lower-crust "hot zone" (Annen et al.
 * 2006, J. Petrol. 47:505). Both run once per site, when its supply or setting changes, never per event.
 *
 * <p>Batch melting: C_melt = C_source / (D + F (1 − D)), with D the bulk residue/melt partition at
 * that F. Ni stays with olivine and Cr with spinel and pyroxene. Cu, Au and Pt + Pd follow the residual
 * sulfide: while sulfide is left the melt sits at sulfide saturation, and its share of the residue falls
 * as F rises. At F_exh = S_source / SCSS the sulfide is gone (Hamlyn &amp; Keays 1985; Lee et al. 2012,
 * Science 336:64), and above it the chalcophile metals are only diluted.
 *
 * <p>Partition values are literature ranges cited from memory (verify). The closure is a flagged
 * simplification: no sulfide saturates in the hot zone (that needs the SCSS of a later step), and fO2 is
 * carried unchanged.
 */
public final class MantleMelting {
    private MantleMelting() {}

    /**
     * Primitive mantle (McDonough &amp; Sun 1995, Chem. Geol. 120:223): FeO 8.05 wt%, MgO 37.8 wt%,
     * Ni 1960, Cr 2625, Cu 30 ppm, Au 1 ppb, Pt 7.1 + Pd 3.9 ppb, S 250 ppm.
     */
    public static final double SOURCE_FEO_WT = 8.05, SOURCE_MGO_WT = 37.8, SOURCE_NI_PPM = 1960, SOURCE_CR_PPM = 2625,
            SOURCE_CU_PPM = 30, SOURCE_AU_PPB = 1, SOURCE_PGE_PPB = 11, SOURCE_S_PPM = 250;

    /**
     * Sulfur content at sulfide saturation of a primary mantle melt (ppm): about 1000 near 1 GPa
     * (Mavrogenes &amp; O'Neill 1999, GCA 63:1173; verify). With 250 ppm S in the source it puts F_exh at
     * 0.25, inside the 0.18–0.25 of Lee et al. 2012. To be replaced by the SCSS function of the
     * saturation step.
     */
    public static final double PRIMARY_SCSS_PPM = 1000;
    /** S in the residual sulfide (mass fraction): stoichiometric FeS, 32.06 / 87.91. */
    static final double SULFIDE_S = 32.06 / 87.91;

    /** Sulfide/silicate-melt partition ({@link Partition}). */
    static final double D_SUL_CU = Partition.SULFIDE_CU, D_SUL_NI = Partition.SULFIDE_NI, D_SUL_AU = Partition.SULFIDE_AU, D_SUL_PGE = Partition.SULFIDE_PGE;
    /** Silicate residue/melt partition without sulfide (verify): Cu 0.05, Au 0.01, Pt + Pd 0.1, Cr 5 (spinel and pyroxene). */
    static final double D_SIL_CU = 0.05, D_SIL_AU = 0.01, D_SIL_PGE = 0.1, D_CR = 5;
    /**
     * FeO and MgO: bulk D 0.8 and 3.4, calibrated so a 10 % melt has the 9–10 wt% FeO and about
     * 12 wt% MgO of primary MORB (flagged calibration).
     */
    static final double D_FEO = 0.8, D_MGO = 3.4;
    /** Olivine in a spinel-lherzolite residue (mass fraction, about 0.6; verify); the other phases' Ni is left out, so melt Ni errs high. */
    static final double RESIDUE_OLIVINE = 0.6;

    /** Ni olivine/melt partition with the melt's MgO in wt% ({@link Partition#olivineNiD}). */
    public static double olivineNiD(double meltMgoWt) {
        return Partition.olivineNiD(meltMgoWt);
    }

    /** The degree of melting at which the residual sulfide is used up: S_source / SCSS. */
    public static double exhaustionF(double sourceSPpm, double scssPpm) {
        return sourceSPpm / scssPpm;
    }

    /**
     * A primary melt of the mantle.
     *
     * @param metals what it carries
     * @param sulfurPpm its S: SCSS while sulfide is left, S_source / F after
     * @param residueSulfide mass fraction of sulfide left in the residue
     */
    public record Melt(Magma.Metals metals, double sulfurPpm, double residueSulfide) {}

    /** Batch melting of the primitive mantle to degree {@code f}, with the source's fO2, Cl and F and the melt's SCSS. */
    public static Melt batch(double f, double fo2Dfmq, double clPpm, double fPpm, double scssPpm) {
        f = Math.clamp(f, 1e-4, 1);
        double residueSulfide = Math.max(0, (SOURCE_S_PPM - f * scssPpm) / ((1 - f) * SULFIDE_S * 1e6));
        double sulfur = residueSulfide > 0 ? scssPpm : SOURCE_S_PPM / f;
        double mgo = batch(SOURCE_MGO_WT, D_MGO, f);
        double dNi = RESIDUE_OLIVINE * olivineNiD(mgo) * (1 - residueSulfide) + residueSulfide * D_SUL_NI;
        Magma.Metals m = new Magma.Metals(
                batch(SOURCE_FEO_WT, D_FEO, f), mgo,
                batch(SOURCE_NI_PPM, dNi, f),
                batch(SOURCE_CR_PPM, D_CR, f),
                batch(SOURCE_CU_PPM, sulfideD(residueSulfide, D_SUL_CU, D_SIL_CU), f),
                batch(SOURCE_AU_PPB, sulfideD(residueSulfide, D_SUL_AU, D_SIL_AU), f),
                batch(SOURCE_PGE_PPB, sulfideD(residueSulfide, D_SUL_PGE, D_SIL_PGE), f),
                clPpm / f / 1e4, fPpm / f / 1e4, fo2Dfmq);
        return new Melt(m, sulfur, residueSulfide);
    }

    private static double sulfideD(double sulfide, double dSulfide, double dSilicate) {
        return sulfide * dSulfide + (1 - sulfide) * dSilicate;
    }

    private static double batch(double source, double d, double f) {
        return source / (d + f * (1 - d));
    }

    /** SiO2 of a primary mantle melt near 1–2 GPa (wt%): about 48 (Hirose &amp; Kushiro 1993, EPSL 114:477; verify). */
    public static final double PRIMARY_SILICA_WT = 48;
    /** Olivine in the hot-zone cumulate (mass fraction; {@link Partition#CUMULATE_OLIVINE}). */
    static final double CUMULATE_OLIVINE = Partition.CUMULATE_OLIVINE;
    /**
     * Bulk silicate cumulate/melt partition in the hot zone ({@link Partition}): FeO 0.7 (oxides are a
     * phase of their own), MgO 2, Cr 5, Cu and Au 0.15, Pt + Pd 0 (they go to a cumulate only through
     * sulfide); the pyroxenes' Ni is left out.
     */
    static final double DC_FEO = Partition.CUMULATE_FEO, DC_MGO = Partition.CUMULATE_MGO, DC_CR = Partition.CUMULATE_CR,
            DC_CU = Partition.CUMULATE_CU, DC_AU = Partition.CUMULATE_AU, DC_PGE = Partition.CUMULATE_PGE;

    /**
     * How much poorer in silica the hot-zone crystals are than the melt, in effect (wt%): about 15.
     * Experiments on hydrous arc basalt reach andesite at about half crystallised and granite at about
     * a quarter melt left (Sisson et al. 2005, Contrib. Mineral. Petrol. 148:635; verify): 10 / ln 2 and
     * 22 / ln 4 both give about 15. It is larger than {@code plumbing.crystalSilicaDeficit} (6) because
     * magnetite and amphibole, which hold little or no silica, crystallise there too.
     */
    public static final double HOT_ZONE_DEFICIT_WT = 15;

    /**
     * The remaining melt fraction at which crystallisation has taken a melt from {@code fromSilica} to
     * {@code toSilica}, if the crystals are {@code deficitWt} poorer in silica than the melt:
     * dS / d ln f = −Δ, so f = exp(−(S − S0) / Δ).
     */
    public static double remainingMelt(double fromSilica, double toSilica, double deficitWt) {
        if (!(toSilica > fromSilica) || !(deficitWt > 0)) return 1;
        return Math.exp(-(toSilica - fromSilica) / deficitWt);
    }

    /**
     * Rayleigh fractionation of a primary melt to {@code silicaWt}: C = C0 f^(D − 1), stepped in f so
     * Ni's olivine D follows the melt's falling MgO. Silicate crystals only: the supply's closure is
     * {@link #fractionate(Magma.Metals, double, double, double, double)}.
     */
    public static Magma.Metals fractionate(Magma.Metals primary, double silicaWt, double deficitWt) {
        double fEnd = remainingMelt(PRIMARY_SILICA_WT, silicaWt, deficitWt);
        if (fEnd >= 1) return primary;
        int steps = 200;
        double feo = primary.feoWt(), mgo = primary.mgoWt(), ni = primary.niPpm(), cr = primary.crPpm(), cu = primary.cuPpm(),
                au = primary.auPpb(), pge = primary.pgePpb(), cl = primary.clWt(), fl = primary.fWt();
        double f = 1;
        for (int i = 1; i <= steps; i++) {
            double next = Math.pow(fEnd, (double) i / steps), r = next / f;
            double dNi = CUMULATE_OLIVINE * olivineNiD(mgo);
            feo *= Math.pow(r, DC_FEO - 1);
            ni *= Math.pow(r, dNi - 1);
            mgo *= Math.pow(r, DC_MGO - 1);
            cr *= Math.pow(r, DC_CR - 1);
            cu *= Math.pow(r, DC_CU - 1);
            au *= Math.pow(r, DC_AU - 1);
            pge *= Math.pow(r, DC_PGE - 1);
            cl /= r;
            fl /= r;
            f = next;
        }
        return new Magma.Metals(feo, mgo, ni, cr, cu, au, pge, cl, fl, primary.fo2Dfmq());
    }

    /**
     * Pressure of the hot zone (Pa): about 25 km down, 0.7 GPa, inside the 20–30 km of the emplacement
     * depths Annen et al. 2006 model (flagged). Only the SCSS reads it.
     */
    public static final double HOT_ZONE_PA = 7e8;

    /**
     * Rayleigh fractionation of a primary melt to {@code silicaWt} with sulfide and magnetite
     * saturating on the way ({@link Segregation}); what separates stays in the hot-zone cumulate. S
     * and H2O are incompatible; the melt is at its liquidus (water lowers it). The fO2 is held at the
     * primary melt's: the hot zone is open for the 10⁵–10⁶ years it lives, fed from the mantle and
     * degassing (flagged). Closed, its fall of about 350 °C along the liquidus would drive the redox
     * budget of {@link Segregation} to FMQ − 4 and below, since the silicate D of FeO stays at 0.7 here
     * where amphibole and pyroxene would take more.
     *
     * @param sulfurWt S of the primary melt (wt%)
     * @param waterWt H2O of the melt at {@code silicaWt} (wt%); the primary melt had the share that is left of it
     */
    public static Magma.Metals fractionate(Magma.Metals primary, double sulfurWt, double waterWt, double silicaWt, double deficitWt) {
        double fEnd = remainingMelt(PRIMARY_SILICA_WT, silicaWt, deficitWt);
        if (fEnd >= 1) return primary;
        int steps = 200;
        Segregation.Melt m = new Segregation.Melt();
        m.feoWt = primary.feoWt();
        m.mgoWt = primary.mgoWt();
        m.niPpm = primary.niPpm();
        m.crPpm = primary.crPpm();
        m.cuPpm = primary.cuPpm();
        m.auPpb = primary.auPpb();
        m.pgePpb = primary.pgePpb();
        m.clWt = primary.clWt();
        m.fWt = primary.fWt();
        m.sulfurWt = sulfurWt;
        m.fo2Dfmq = primary.fo2Dfmq();
        m.pressurePa = HOT_ZONE_PA;
        double f = 1;
        for (int i = 1; i <= steps; i++) {
            double next = Math.pow(fEnd, (double) i / steps), r = next / f;
            double dNi = CUMULATE_OLIVINE * olivineNiD(m.mgoWt);
            m.feoWt *= Math.pow(r, DC_FEO - 1);
            m.niPpm *= Math.pow(r, dNi - 1);
            m.mgoWt *= Math.pow(r, DC_MGO - 1);
            m.crPpm *= Math.pow(r, DC_CR - 1);
            m.cuPpm *= Math.pow(r, DC_CU - 1);
            m.auPpb *= Math.pow(r, DC_AU - 1);
            m.pgePpb *= Math.pow(r, DC_PGE - 1);
            m.clWt /= r;
            m.fWt /= r;
            m.sulfurWt /= r;
            f = next;
            m.silicaWt = PRIMARY_SILICA_WT - deficitWt * Math.log(f);
            m.waterWt = waterWt * fEnd / f;
            m.temperatureC = me.alex4386.typhon.core.field.PhaseModel.liquidusC(m.silicaWt, m.waterWt);
            Segregation.magnetite(m, 0, true);
            Segregation.sulfide(m, true);
        }
        return new Magma.Metals(m.feoWt, m.mgoWt, m.niPpm, m.crPpm, m.cuPpm, m.auPpb, m.pgePpb, m.clWt, m.fWt, m.fo2Dfmq);
    }

    /**
     * What the supply of a site in {@code setting} carries at its silica and water: the primary melt,
     * fractionated to it in the hot zone with sulfide and magnetite saturating on the way.
     */
    public static Magma.Metals supply(TectonicSetting setting, double silicaWt, double waterWt) {
        return supply(setting, silicaWt, waterWt, false);
    }

    /**
     * Source fO2 of a fertile source (log units relative to FMQ): that of the oxidised arc magmas
     * that make porphyry copper, FMQ +1 to +2 (Mungall 2002, Geology 30:915; Richards 2015, verify).
     * Used only by the reward layer.
     */
    public static final double FERTILE_FO2_DFMQ = 1.5;

    /**
     * As {@link #supply(TectonicSetting, double, double)}; with {@code fertile} (the reward layer
     * {@code reward.ores}, not physics) the source melts at least to sulfide exhaustion, so all its
     * Cu, Au and Pt + Pd enter the melt, and at least at {@link #FERTILE_FO2_DFMQ}, so sulfate keeps
     * its S from saturating in the hot zone and the metals reach the crust.
     */
    public static Magma.Metals supply(TectonicSetting setting, double silicaWt, double waterWt, boolean fertile) {
        double f = setting.meltFraction, fo2 = setting.fo2Dfmq;
        if (fertile) {
            f = Math.max(f, exhaustionF(SOURCE_S_PPM, PRIMARY_SCSS_PPM));
            fo2 = Math.max(fo2, FERTILE_FO2_DFMQ);
        }
        Melt melt = batch(f, fo2, setting.clPpm, setting.fPpm, PRIMARY_SCSS_PPM);
        return fractionate(melt.metals(), melt.sulfurPpm() / 1e4, waterWt, silicaWt, HOT_ZONE_DEFICIT_WT);
    }
}
