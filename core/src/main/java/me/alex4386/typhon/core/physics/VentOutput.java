package me.alex4386.typhon.core.physics;

/** What comes out of the vent, as rates averaged over one step. All zero when nothing erupts. */
public final class VentOutput {
    /** All erupted magma (kg/s) = lava + bombs + ash + pdc. */
    public double massRateKgPerS;
    /**
     * Lava effused at the vent (kg/s): what the hosts feed there. Fountain clots that land hot and coalesce are not
     * in it; the launcher adds them where they land ({@link #fountainKgPerS}). Lava too stiff to run off piles up over
     * the vent as a dome in the lava field ({@code LavaField.pile}); it is not a product of its own.
     */
    public double lavaKgPerS;
    /**
     * Clasts thrown out (kg/s): the fountain, the column's fall-back and the bursts, hot or cold, all of which the
     * launcher lands ({@code BombField}); their number a second at {@link #bombDiameterM} each (the bursts' at the same
     * size), that median size and their mixed launch speed.
     */
    public double bombKgPerS, bombsPerS, bombDiameterM, bombSpeedMPerS;
    /**
     * The fountain (kg/s): the clasts too coarse for the jet, falling back around the vent; part of {@link #bombKgPerS}, with
     * the lava drained back into the opening that it throws again ({@link #recycledKgPerS}), which is not.
     * {@link #fountainHotShare} of it is estimated to land at magmatic temperature (the core of its cloud, and clots
     * that do not cool through in flight), {@link #fallHotShare} of the column's fall-back. Both shares only name and
     * forecast ({@link #hotFallKgPerS}); the launcher works out each clot's landing itself.
     */
    public double fountainKgPerS, fountainHotShare, fallHotShare;
    /** Part of the bombs thrown by bursting gas slugs (kg/s), and the number of bursts. */
    public double burstKgPerS, burstsPerS;
    /**
     * Speed of the gas jet at the vent (m/s; 0 where the magma did not fragment) and launch speed of
     * the clots of a bursting gas slug (m/s). {@link #bombSpeedMPerS} is the two mixed by mass.
     */
    public double jetSpeedMPerS, burstSpeedMPerS;
    /**
     * The fragments' log-normal size distribution: median diameter (m) and sorting σφ (φ = −log2 of
     * the size in mm); and the largest clast the jet carries (m; 0 where nothing fragmented). Without
     * fragmentation the median is the size of the fluid clots that bursts throw.
     */
    public double grainMedianM, grainSigmaPhi, carriedSizeM;
    /** Free gas leaving with the magma (mass fraction) and the temperature it leaves at (K). */
    public double exitGasFraction, exitTemperatureK;
    /**
     * Depth of the fragmentation level below the vent (m; 0 where none), and the gas volume fraction
     * of what leaves: the fragmentation porosity for clasts, the vesicles of lava otherwise.
     */
    public double fragmentationDepthM, porosity;
    /** Water still dissolved in the melt of the clasts or lava that leave (wt%). */
    public double residualWaterWt;
    /** Ash carried up by the buoyant column (kg/s) and its top H_t above the vent (m; the fountain's top where it all collapses). */
    public double ashKgPerS, plumeHeightM;
    /**
     * Pele's hair and tears (kg/s): the fluid (not brittle) fragments finer than {@link Conduit#GLASS_MAX_M} that the
     * buoyant column carries. A part of the ash's solids ({@link #ashSolidsKgPerS}), not added to it. {@link #hairKgPerS}
     * of it is hair, the share whose ligaments freeze before they break ({@link Filament}); the rest is tears.
     */
    public double glassKgPerS, hairKgPerS;
    /** The glass in what leaves the vent into the column (kg/s of solids), before the column splits it ({@link Conduit#column}). */
    public double columnGlassKgPerS;
    /** Of {@link #columnGlassKgPerS}, what is drawn out as hair (kg/s): each slot's glass where {@link Filament} says it freezes first. */
    public double columnHairKgPerS;
    /**
     * Lava of a pond over the vent that the jet takes in (kg/s), Wilson, Parfitt &amp; Head 1995's M_i ({@link FountainPond}):
     * carried up and falling back on the pond. Not erupted, not in the books.
     */
    public double pondKgPerS;
    /**
     * Degassed lava that fell back into the opening and mixed into the top of the column, thrown again with the fountain (kg/s;
     * Greenland, Okamura &amp; Stokes 1988). Part of {@link #fountainKgPerS}, not of {@link #bombKgPerS}: not erupted again, not
     * in the books.
     */
    public double recycledKgPerS;
    /** Where the umbrella spreads, H_b above the vent (m; 0 without a buoyant column). */
    public double neutralHeightM;
    /** Pyroclastic density currents: column collapse and dome collapse (kg/s). */
    public double pdcKgPerS;
    /** The part of {@link #pdcKgPerS} from a collapsing dome (kg/s); the rest is column collapse. */
    public double domeCollapseKgPerS;
    /**
     * What leaves the vent into the eruption column: magma (kg/s; split by {@link Column} into ash and
     * collapse), the free gas and the external water that go with it (kg/s), its exit speed (m/s) and
     * temperature (K). The external water is split as its expansion left it ({@link MagmaWater}): liquid in
     * {@code columnWaterKgPerS}, steam in {@link #columnSteamKgPerS}.
     */
    public double columnKgPerS, columnGasKgPerS, columnWaterKgPerS, columnSpeedMPerS, columnTemperatureK;
    /** The external water's steam that goes up the column (kg/s): the share that did not condense as it expanded. */
    public double columnSteamKgPerS;
    /** Clasts of the column's source the jet could not lift into the buoyant column (kg/s): part of {@link #bombKgPerS}. */
    public double columnFallKgPerS;
    /** Median clast of what goes up the column (m): the magma's fragments, finer where water fragmented part of it. */
    public double columnGrainMedianM;
    /** The column solved over the vent, or null (none, or not solved: {@link Conduit#flow}). */
    public Column.Result column;
    /** Gas released at the vent (kg/s): the sum of the six species below. */
    public double gasKgPerS;
    /** Water vapour, carbon dioxide, sulfur dioxide and hydrogen sulfide released at the vent (kg/s). */
    public double h2oKgPerS, co2KgPerS, so2KgPerS, h2sKgPerS;
    /** Hydrogen chloride and hydrogen fluoride released at the vent (kg/s): the Cl and F of the magma that left with the gas. */
    public double hclKgPerS, hfKgPerS;
    /** Magma fragmented by external water (kg/s) and the water/magma mass ratio. */
    public double wetKgPerS, waterMagmaRatio;
    /** Work the external water does on the magma it fragments (W): the magma's heat it converts ({@link MagmaWater}). */
    public double wetWorkW;
    /** Standing water running over the vent's rim into the conduit (kg/s); the rest of the water is the aquifer's. */
    public double rimWaterKgPerS;
    /**
     * Groundwater flowing into the conduit (kg/s): from {@link VentEnvironment#aquifer} at this flow's own pressure, else the
     * surroundings' {@link VentEnvironment#aquiferInflowKgPerS}. Worked out only with the water ({@link Conduit#flow}).
     */
    public double aquiferKgPerS;
    /** Pressure (Pa) and temperature (K) at which the water and that magma reach equilibrium; 0 on a dry vent. */
    public double steamPressurePa, steamTemperatureK;
    /**
     * Of {@link #wetKgPerS}, what the column's jet carried up through standing water into the air (kg/s); 0 on a dry vent. Only
     * names: a Surtseyan eruption ({@link EruptionClassifier}).
     */
    public double wetSurfacedKgPerS;
    /**
     * Under standing water ({@link SubmarineJet}): what of the column's magma mixed with the water at the vent (kg/s), and of
     * that what did not reach the surface, the submarine fountain (kg/s). The fountain falls back as density currents and is
     * part of {@link #pdcKgPerS}. All 0 on a dry vent.
     */
    public double submarineMixedKgPerS, submarineFountainKgPerS;
    /**
     * The mixed jet's rise over the vent h_f (m), the run-out of the fountain's density currents (m, about 2 h_f; 0 where it
     * passed the surface), and the mixed jet's temperature (K) and density (kg/m³). 0 on a dry vent.
     */
    public double submarineRiseM, submarineRunoutM, submarineTemperatureK, submarineDensityKgPerM3;
    /**
     * Gas that went into the water instead of the air (kg/s): the condensed water and the dissolved CO2, SO2, H2S, HCl and HF
     * of the jet's mixed share, and their sum. Not in {@link #gasKgPerS} or its species: what was released is those plus these.
     */
    public double dissolvedKgPerS, dissolvedH2oKgPerS, dissolvedCo2KgPerS, dissolvedSo2KgPerS, dissolvedH2sKgPerS, dissolvedHclKgPerS,
            dissolvedHfKgPerS;
    /** Height of the fountain or jet (m): for a fissure, that of the slots' mixed jet speed ({@link #jetSpeedMPerS}). */
    public double fountainHeightM;
    /**
     * A fissure's slots, in the order of its segments ({@code Fissure}): each slot's own jet speed (m/s; 0 where it did
     * not fragment), and its share of what is thrown or jetted (the bombs and what goes up the column; null where nothing
     * is). Null for a pipe. Each segment's fountain is its slot's ({@link #slotFountainHeightM}).
     */
    public double[] slotJetSpeedMPerS, slotThrownShare;
    /** Viscosity of the magma as it leaves the vent (Pa·s) and its bubble-free density (kg/m³). */
    public double exitViscosityPaS, magmaDensityKgPerM3;
    /**
     * Whether the column flows in the wet-fill state: its top stands under the water in the hole, which breaks up what rises
     * to it ({@code Conduit}, products wet-fill). False where the magma reaches the vent, or nothing flows.
     */
    public boolean wetFill;
    /** Rise speed in the conduit (m/s), the pressure driving it (Pa) and the volume leaving the chamber (m³/s). */
    public double ascentSpeedMPerS, drivingPressurePa, drainM3PerS;

    /** Fountain height over slot {@code i} of a fissure (m): u²/2g of its own jet; the mixed {@link #fountainHeightM} where none is known. */
    public double slotFountainHeightM(int i) {
        if (slotJetSpeedMPerS == null || i < 0 || i >= slotJetSpeedMPerS.length) return fountainHeightM;
        return slotJetSpeedMPerS[i] * slotJetSpeedMPerS[i] / (2 * Magma.GRAVITY);
    }

    public double lavaM3PerS() {
        return magmaDensityKgPerM3 > 0 ? lavaKgPerS / magmaDensityKgPerM3 : 0;
    }

    /**
     * The part of the bombs estimated to land hot and coalesce into lava (kg/s): for naming and forecasts, not for the books. The
     * drained lava the fountain throws again ({@link #recycledKgPerS}) is left out: it was erupted once already and is not in
     * {@link #bombKgPerS} or {@link #massRateKgPerS}.
     */
    public double hotFallKgPerS() {
        double erupted = Math.max(0, Math.max(0, fountainKgPerS) - Math.max(0, recycledKgPerS));
        return erupted * fountainHotShare + Math.max(0, columnFallKgPerS) * fallHotShare;
    }

    /** Lava as a forecast or a name counts it (m³/s): the effused lava and the fall-back estimated to land hot. */
    public double lavaAndHotFallM3PerS() {
        return magmaDensityKgPerM3 > 0 ? (lavaKgPerS + hotFallKgPerS()) / magmaDensityKgPerM3 : 0;
    }

    /**
     * The solid part of {@link #ashKgPerS} (kg/s). The rates here are of magma with the free gas it carries; the ash's
     * share of that gas, {@link #exitGasFraction} of what rose, leaves as gas ({@link #h2oKgPerS}), not as tephra.
     * Of what went up the column, the buoyant share 1 − collapse rose, and only solids fell back:
     * ash = up (1 − c) − falling, its solids up (1 − x)(1 − c) − falling, so the solids are ash − up x (1 − c).
     */
    public double ashSolidsKgPerS() {
        if (!(ashKgPerS > 0)) return 0;
        double collapse = column != null ? column.collapseShare() : 0;
        return Math.max(0, ashKgPerS - Math.max(0, columnKgPerS) * Math.clamp(exitGasFraction, 0, 1) * (1 - collapse));
    }

    /**
     * The solid part of {@link #pdcKgPerS} (kg/s): the column's collapse without its free gas ({@link #exitGasFraction},
     * which stays in the air), and the dome's collapse, which is all solid.
     */
    public double pdcSolidsKgPerS() {
        double dome = Math.max(0, domeCollapseKgPerS), column = Math.max(0, pdcKgPerS - dome);
        return column * (1 - Math.clamp(exitGasFraction, 0, 1)) + dome;
    }

    /**
     * The submarine fountain's solids (kg/s): part of {@link #pdcSolidsKgPerS}, its gas gone into the water. The launcher lays
     * them on the floor around the vent ({@code BombField}, products P15b), not the density currents.
     */
    public double submarineFountainSolidsKgPerS() {
        return Math.max(0, submarineFountainKgPerS) * (1 - Math.clamp(exitGasFraction, 0, 1));
    }

    /** What of {@link #pdcSolidsKgPerS} runs as density currents (kg/s): all but the submarine fountain's. */
    public double currentSolidsKgPerS() {
        return Math.max(0, pdcSolidsKgPerS() - submarineFountainSolidsKgPerS());
    }

    /**
     * Share of each gas species released at the vent that the buoyant column carries up (0 to 1). The column's gas
     * ({@link #columnGasKgPerS}) is water only, the exsolved water of the magma that went up it; the other species ride
     * along with the water (lumped, as in {@link Conduit}), so each goes up in the share the water does.
     */
    public double buoyantGasShare() {
        if (column == null || !(h2oKgPerS > 0)) return 0;
        return Math.clamp(columnGasKgPerS * (1 - column.collapseShare()) / h2oKgPerS, 0, 1);
    }

    /** Share of the erupted mass that left as fragments landing cold (0 = pure effusion, 1 = pure explosion). */
    public double explosivity() {
        return massRateKgPerS > 0 ? (bombKgPerS - hotFallKgPerS() + ashKgPerS + pdcKgPerS) / massRateKgPerS : 0;
    }

    /** Multiplies every rate (not the heights, speeds or sizes) by {@code factor}. */
    public VentOutput scaleRates(double factor) {
        massRateKgPerS *= factor;
        lavaKgPerS *= factor;
        bombKgPerS *= factor;
        bombsPerS *= factor;
        fountainKgPerS *= factor;
        burstKgPerS *= factor;
        burstsPerS *= factor;
        ashKgPerS *= factor;
        glassKgPerS *= factor;
        hairKgPerS *= factor;
        columnGlassKgPerS *= factor;
        columnHairKgPerS *= factor;
        pondKgPerS *= factor;
        recycledKgPerS *= factor;
        pdcKgPerS *= factor;
        domeCollapseKgPerS *= factor;
        columnKgPerS *= factor;
        columnGasKgPerS *= factor;
        columnWaterKgPerS *= factor;
        columnSteamKgPerS *= factor;
        columnFallKgPerS *= factor;
        gasKgPerS *= factor;
        h2oKgPerS *= factor;
        co2KgPerS *= factor;
        so2KgPerS *= factor;
        h2sKgPerS *= factor;
        hclKgPerS *= factor;
        hfKgPerS *= factor;
        wetKgPerS *= factor;
        wetWorkW *= factor;
        rimWaterKgPerS *= factor;
        aquiferKgPerS *= factor;
        wetSurfacedKgPerS *= factor;
        submarineMixedKgPerS *= factor;
        submarineFountainKgPerS *= factor;
        dissolvedKgPerS *= factor;
        dissolvedH2oKgPerS *= factor;
        dissolvedCo2KgPerS *= factor;
        dissolvedSo2KgPerS *= factor;
        dissolvedH2sKgPerS *= factor;
        dissolvedHclKgPerS *= factor;
        dissolvedHfKgPerS *= factor;
        drainM3PerS *= factor;
        return this;
    }

    /**
     * Adds {@code weight} × every rate of {@code o}; heights, speeds and sizes are those of the first part added. The wet-fill
     * state is the last flowing part's: the state the conduit is in at the end.
     */
    public VentOutput add(VentOutput o, double weight) {
        if (o.massRateKgPerS > 0) wetFill = o.wetFill;
        if (massRateKgPerS == 0) shape(o);
        return rates(o, weight);
    }

    /**
     * Adds {@code weight} × every rate of {@code o}, and takes its heights, speeds and sizes as if it had been added first: the
     * part that leads what the vent shows, as a Vulcanian explosion over the lava of its step (products plan P17b).
     */
    public VentOutput lead(VentOutput o, double weight) {
        shape(o);
        return rates(o, weight);
    }

    /** Takes the heights, speeds and sizes of {@code o}. */
    private void shape(VentOutput o) {
        bombDiameterM = o.bombDiameterM;
        bombSpeedMPerS = o.bombSpeedMPerS;
        jetSpeedMPerS = o.jetSpeedMPerS;
        burstSpeedMPerS = o.burstSpeedMPerS;
        grainMedianM = o.grainMedianM;
        grainSigmaPhi = o.grainSigmaPhi;
        carriedSizeM = o.carriedSizeM;
        exitGasFraction = o.exitGasFraction;
        exitTemperatureK = o.exitTemperatureK;
        fragmentationDepthM = o.fragmentationDepthM;
        porosity = o.porosity;
        residualWaterWt = o.residualWaterWt;
        plumeHeightM = o.plumeHeightM;
        neutralHeightM = o.neutralHeightM;
        column = o.column;
        columnSpeedMPerS = o.columnSpeedMPerS;
        columnTemperatureK = o.columnTemperatureK;
        fountainHotShare = o.fountainHotShare;
        fallHotShare = o.fallHotShare;
        columnGrainMedianM = o.columnGrainMedianM;
        waterMagmaRatio = o.waterMagmaRatio;
        steamPressurePa = o.steamPressurePa;
        steamTemperatureK = o.steamTemperatureK;
        fountainHeightM = o.fountainHeightM;
        slotJetSpeedMPerS = o.slotJetSpeedMPerS;
        slotThrownShare = o.slotThrownShare;
        exitViscosityPaS = o.exitViscosityPaS;
        magmaDensityKgPerM3 = o.magmaDensityKgPerM3;
        ascentSpeedMPerS = o.ascentSpeedMPerS;
        drivingPressurePa = o.drivingPressurePa;
        submarineRiseM = o.submarineRiseM;
        submarineRunoutM = o.submarineRunoutM;
        submarineTemperatureK = o.submarineTemperatureK;
        submarineDensityKgPerM3 = o.submarineDensityKgPerM3;
    }

    /** Adds {@code weight} × every rate of {@code o}. */
    private VentOutput rates(VentOutput o, double weight) {
        massRateKgPerS += weight * o.massRateKgPerS;
        lavaKgPerS += weight * o.lavaKgPerS;
        bombKgPerS += weight * o.bombKgPerS;
        bombsPerS += weight * o.bombsPerS;
        fountainKgPerS += weight * o.fountainKgPerS;
        burstKgPerS += weight * o.burstKgPerS;
        burstsPerS += weight * o.burstsPerS;
        ashKgPerS += weight * o.ashKgPerS;
        glassKgPerS += weight * o.glassKgPerS;
        hairKgPerS += weight * o.hairKgPerS;
        columnGlassKgPerS += weight * o.columnGlassKgPerS;
        columnHairKgPerS += weight * o.columnHairKgPerS;
        pondKgPerS += weight * o.pondKgPerS;
        recycledKgPerS += weight * o.recycledKgPerS;
        pdcKgPerS += weight * o.pdcKgPerS;
        domeCollapseKgPerS += weight * o.domeCollapseKgPerS;
        columnKgPerS += weight * o.columnKgPerS;
        columnGasKgPerS += weight * o.columnGasKgPerS;
        columnWaterKgPerS += weight * o.columnWaterKgPerS;
        columnSteamKgPerS += weight * o.columnSteamKgPerS;
        columnFallKgPerS += weight * o.columnFallKgPerS;
        gasKgPerS += weight * o.gasKgPerS;
        h2oKgPerS += weight * o.h2oKgPerS;
        co2KgPerS += weight * o.co2KgPerS;
        so2KgPerS += weight * o.so2KgPerS;
        h2sKgPerS += weight * o.h2sKgPerS;
        hclKgPerS += weight * o.hclKgPerS;
        hfKgPerS += weight * o.hfKgPerS;
        wetKgPerS += weight * o.wetKgPerS;
        wetWorkW += weight * o.wetWorkW;
        rimWaterKgPerS += weight * o.rimWaterKgPerS;
        aquiferKgPerS += weight * o.aquiferKgPerS;
        wetSurfacedKgPerS += weight * o.wetSurfacedKgPerS;
        submarineMixedKgPerS += weight * o.submarineMixedKgPerS;
        submarineFountainKgPerS += weight * o.submarineFountainKgPerS;
        dissolvedKgPerS += weight * o.dissolvedKgPerS;
        dissolvedH2oKgPerS += weight * o.dissolvedH2oKgPerS;
        dissolvedCo2KgPerS += weight * o.dissolvedCo2KgPerS;
        dissolvedSo2KgPerS += weight * o.dissolvedSo2KgPerS;
        dissolvedH2sKgPerS += weight * o.dissolvedH2sKgPerS;
        dissolvedHclKgPerS += weight * o.dissolvedHclKgPerS;
        dissolvedHfKgPerS += weight * o.dissolvedHfKgPerS;
        drainM3PerS += weight * o.drainM3PerS;
        return this;
    }
}
