package me.alex4386.typhon.core.gas;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import me.alex4386.typhon.core.engine.Engine;
import me.alex4386.typhon.core.engine.EngineStats;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.field.Domains;
import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.field.RockTable;
import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.field.SurfaceModel;
import me.alex4386.typhon.core.heat.HeatField;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.store.Json;
import me.alex4386.typhon.core.store.LayerStore;
import me.alex4386.typhon.core.store.WorldStore;
import me.alex4386.typhon.core.water.Groundwater;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;

/**
 * Volcanic gas in one world, in two places.
 *
 * <p>Underground: gas put in at a depth ({@link #injectSubsurface}) is held per column as mass in
 * transit and leaves at the speed a buoyant gas crosses the rock over it, k (ρ_w − ρ_g) g / μ_g
 * times {@code speed.gasDiffusion}; where steam leaves the ground the gas is carried out with it at
 * once. On the way groundwater below its boiling point scrubs SO2, m (1 − exp(−L / gas.scrubLength)),
 * and the sulfur stays in the ground; what leaves is split between SO2 and H2S by the temperature
 * of its path.
 *
 * <p>At the surface: one layer of air of height {@code gas.layerHeight} per column of cells,
 *
 * <pre>∂C/∂t = D ∇²C − ∇·(C u) + sources − C w_e / H</pre>
 *
 * with u the downhill drift of a gas denser than air, so that CO2 fills hollows by flowing into
 * them. The layer is air and runs in real physical time whatever the speed settings are. Exchanges
 * are between two cells and bounded, so mass is conserved exactly and nothing goes negative.
 *
 * <p>Used under the world lock.
 */
public final class GasField implements Engine, SurfaceModel.Listener {
    static final double GRAVITY = 9.81, AIR_DENSITY = 1.225, WATER_DENSITY = 1000;
    /** Viscosity of volcanic gas in the ground (Pa·s) and its density there against water's (kg/m³): CO2 near 100 °C. */
    static final double GAS_VISCOSITY = 1.8e-5, GAS_DENSITY = 2;
    /** The slope at which dense gas drifts at its full speed. */
    public static final double FULL_DRIFT_SLOPE = 0.05;
    /** A layer whose every species is below this (ppm) and that nothing feeds is given to the air. */
    public static final double CLEAR_PPM = 1;
    /** A cell below this (ppm of every species) does not spread the layer further. */
    static final double SPREAD_PPM = 1e-3;
    /**
     * Gas in transit is looked at when a column could have let out this share of what it holds, and
     * at least every 2^12 s: the cadence at which the groundwater notices that a column started to steam.
     */
    static final double RISE_SHARE = 1.0 / 64, MAX_RISE_STEP_S = 4096;
    /** Physical time (s) the surface layer may be behind the clock before the rest is given up and counted. */
    public double maxLagS = 600;
    static final double KEEP_AWAKE_S = 86_400;
    private static final int[] DX = {-1, 1, 0, 0}, DZ = {0, 0, -1, 1};
    private static final int N = GasPatch.N;

    private final SurfaceModel surface;
    /** The ground the dense gas drifts down: the world's terrain model, set by the runtime; until then one over the surface model alone. */
    private me.alex4386.typhon.core.terrain.Terrain terrain;
    private final Domains domains;
    private final HeatField.DomainAt domainAt;
    private final SettingsLayer settings;
    private final Groundwater water;
    private final HeatField heat;
    private final LayerStore<GasPatch> layer;
    private FieldView view;

    private final Long2ObjectOpenHashMap<GasPatch> patches = new Long2ObjectOpenHashMap<>();
    private final LongOpenHashSet known = new LongOpenHashSet();
    private final LongArrayFIFOQueue toLoad = new LongArrayFIFOQueue();
    private final ArrayList<GasPatch> active = new ArrayList<>();
    private final Long2ObjectOpenHashMap<GasBudget> budgets = new Long2ObjectOpenHashMap<>();
    private long lastKey = Long.MIN_VALUE;
    private GasPatch lastPatch;
    private double clockS, layerS = Double.NaN, skippedS, lagS;
    private long steps, cellSteps, sweeps;
    private double heightM = 10, diffusivity = 5, entrainment = 0.01, scrubM = 100;

    /**
     * @param water the groundwater gas rises through; null: dry ground everywhere
     * @param heat the heat field the path temperature is read from; null: the gas leaves as it was put in
     * @param settings the world layer
     * @param store null keeps the field in memory
     */
    public GasField(SurfaceModel surface, Domains domains, HeatField.DomainAt domainAt, SettingsLayer settings, Groundwater water,
                    HeatField heat, WorldStore store) {
        this.surface = surface;
        this.terrain = new me.alex4386.typhon.core.terrain.Terrain(surface);
        this.domains = domains;
        this.domainAt = domainAt;
        this.settings = settings;
        this.water = water;
        this.heat = heat;
        GasLayer gasLayer = new GasLayer(this, domains);
        if (store == null) {
            layer = LayerStore.inMemory(gasLayer);
        } else {
            layer = store.layer(gasLayer);
            // every region on disk is known and read when asked for; only those active at the last save are read now
            for (long key : layer.stored()) known.add(key);
            for (long key : layer.activeStored()) if (known.contains(key)) toLoad.enqueue(key);
        }
        surface.listen(this);
    }

    public void view(FieldView view) {
        this.view = view;
    }

    @Override
    public String id() {
        return "gas";
    }

    // ---- patches ----

    private static long key(int x, int z) {
        return Keys.region(x >> Keys.REGION_SHIFT, 0, z >> Keys.REGION_SHIFT);
    }

    private GasPatch patch(long key) {
        if (key == lastKey) return lastPatch;
        GasPatch p = patches.get(key);
        if (p == null && !known.isEmpty() && known.contains(key)) p = load(key);
        else if (p != null) layer.touch(key); // read through this map: not idle to the store
        lastKey = key;
        lastPatch = p;
        return p;
    }

    private GasPatch load(long key) {
        GasPatch p = layer.region(key);
        if (!p.allocated()) {
            known.remove(key);
            return null;
        }
        patches.put(key, p);
        lastKey = Long.MIN_VALUE;
        link(p);
        if (!p.layerEmpty() || !p.rising.isEmpty()) activate(p);
        return p;
    }

    private GasPatch claim(int x, int z) {
        long key = key(x, z);
        GasPatch p = patch(key);
        if (p != null) return p;
        ScaleDomain domain = domainAt.at((x >> 8 << 8) + 128, (z >> 8 << 8) + 128);
        if (domain == null) return null;
        p = layer.region(key);
        p.allocate(domain);
        domains.retain(domain);
        p.transitS = clockS;
        patches.put(key, p);
        known.add(key);
        lastKey = Long.MIN_VALUE;
        link(p);
        return p;
    }

    private void link(GasPatch p) {
        for (int d = 0; d < 4; d++) {
            GasPatch nb = patches.get(Keys.region(p.px + DX[d], 0, p.pz + DZ[d]));
            p.link[d] = nb;
            if (nb != null) nb.link[d ^ 1] = p;
        }
    }

    private void unlink(GasPatch p) {
        for (int d = 0; d < 4; d++) {
            if (p.link[d] != null) p.link[d].link[d ^ 1] = null;
            p.link[d] = null;
        }
        patches.remove(p.key);
        active.remove(p);
        p.active = false;
        lastKey = Long.MIN_VALUE;
    }

    private void activate(GasPatch p) {
        p.dirty = true;
        if (p.active) return;
        p.active = true;
        active.add(p);
    }

    public int patchCount() {
        return patches.size();
    }

    /** The budget of a volcano (by uid), or of uid 0: gas of no volcano, and what the air took of everybody's. */
    public GasBudget budget(long volcanoUid) {
        GasBudget b = budgets.get(volcanoUid);
        if (b == null) budgets.put(volcanoUid, b = new GasBudget());
        return b;
    }

    /** Every budget added up. */
    public GasBudget totalBudget() {
        GasBudget sum = new GasBudget();
        for (GasBudget b : budgets.values()) sum.add(b);
        return sum;
    }

    /** Mass of a species the field holds (kg): in transit underground and in the surface layer, in memory. */
    public double heldKg(GasSpecies species) {
        int s = species.ordinal() - 1;
        if (s < 0) return 0;
        double sum = 0;
        for (GasPatch p : patches.values()) {
            if (p.transit != null) for (int i = 0; i < p.rising.size(); i++) sum += p.transit[s][p.rising.getInt(i)];
            if (p.layer != null && !p.layerEmpty()) {
                double inLayer = 0;
                for (double v : p.layer[s]) inLayer += v;
                sum += inLayer * p.areaM2 * heightM;
            }
        }
        return sum;
    }

    /** Sulfur left in the ground by scrubbing (kg of S), in memory. */
    public double sulfurKg() {
        double sum = 0;
        for (GasPatch p : patches.values()) {
            if (p.sulfur == null) continue;
            double inPatch = 0;
            for (float v : p.sulfur) inPatch += v;
            sum += inPatch * p.areaM2;
        }
        return sum;
    }

    // ---- sources ----

    /**
     * Gas set free at a block underground: it rises through the column over it. Water vapour is
     * only counted (what is seen of it is steam, which the groundwater makes).
     */
    public void injectSubsurface(int x, int y, int z, GasSpecies species, double kg, long volcanoUid) {
        if (!(kg > 0)) return;
        GasBudget budget = budget(volcanoUid);
        budget.injectedSubsurfaceKg[species.ordinal()] += kg;
        int s = species.ordinal() - 1;
        if (s < 0) {
            budget.releasedKg[species.ordinal()] += kg;
            budget(0).ventilatedKg[species.ordinal()] += kg;
            return;
        }
        GasPatch p = claim(x, z);
        double depth = p == null ? 0 : p.domain.scale.elevationM(surface.topY(x, z, p.domain.scale.datumY()) + 1) - p.domain.scale.elevationM(y + 0.5);
        if (p == null || !(depth > 0)) {
            // no ground over it: it is in the air already
            budget.releasedKg[species.ordinal()] += kg;
            toLayer(p, x, z, s, kg);
            return;
        }
        int c = p.cell(x, z);
        double[][] transit = p.transit();
        double held = transit[0][c] + transit[1][c] + transit[2][c];
        if (p.rising.isEmpty()) p.transitS = clockS; // the wait starts now, not when gas last rose here
        if (held == 0) p.rising.add(c);
        p.riseStepS = 0; // looked at with the next step
        p.transitDepth[c] = (float) ((held * p.transitDepth[c] + kg * depth) / (held + kg));
        p.transitUid[c] = volcanoUid;
        transit[s][c] += kg;
        activate(p);
    }

    /** Gas let out at the surface of a column (a vent, a lava flow): into the layer of air on the ground. */
    public void injectSurface(int x, int z, GasSpecies species, double kg, long volcanoUid) {
        if (!(kg > 0)) return;
        GasBudget budget = budget(volcanoUid);
        budget.injectedSurfaceKg[species.ordinal()] += kg;
        int s = species.ordinal() - 1;
        if (s < 0) {
            budget(0).ventilatedKg[species.ordinal()] += kg;
            return;
        }
        toLayer(claim(x, z), x, z, s, kg);
    }

    /** Mixes gas into the layer over a column; where the world has no geometry the air takes it. */
    private void toLayer(GasPatch p, int x, int z, int s, double kg) {
        if (p == null) {
            budget(0).ventilatedKg[s + 1] += kg;
            return;
        }
        int c = p.cell(x, z);
        p.layer()[s][c] += kg / (p.areaM2 * heightM);
        p.densest = Math.max(p.densest, excess(p.layer[0][c], p.layer[1][c], p.layer[2][c]));
        p.include(c % p.n, c / p.n);
        p.fed = true;
        activate(p);
    }

    // ---- reading ----

    /**
     * Concentration of a species at a block (ppm by volume): the layer's value within its height of
     * the floor, falling off as exp(−height / H) above; under the floor, what the gas leaving the
     * ground there would be diluted to by the same entrainment (coarse: a cave is not resolved).
     */
    public double ppm(GasSpecies species, int x, int y, int z) {
        int s = species.ordinal() - 1;
        if (s < 0 || patches.isEmpty() && known.isEmpty()) return 0;
        GasPatch p = patch(key(x, z));
        if (p == null) return 0;
        int c = p.cell(x, z), floor = surface.topY(x, z, p.domain.scale.datumY());
        if (y <= floor) {
            if (p.flux == null || !(entrainment > 0)) return 0;
            return species.ppm(p.flux[s][c] / entrainment);
        }
        if (p.layer == null || p.layerEmpty()) return 0;
        double above = p.domain.scale.elevationM(y) - p.domain.scale.elevationM(floor + 1);
        double value = species.ppm(p.layer[s][c]);
        return above <= heightM ? value : value * Math.exp(-(above - heightM) / heightM);
    }

    /**
     * The patches whose surface layer may hold gas, each as its key and the rectangle of cells that
     * may: {@code (key, shift, x0, z0, w, h)}, cells counted from the patch's lowest corner. For readers
     * that pick what is near a player (the visual feed).
     */
    public void layers(LayerRect to) {
        for (GasPatch p : patches.values()) {
            if (p.domain == null || p.layer == null || p.minX > p.maxX) continue;
            to.rect(p.key, p.shift, p.minX, p.minZ, p.maxX - p.minX + 1, p.maxZ - p.minZ + 1);
        }
    }

    public interface LayerRect {
        void rect(long patchKey, int shift, int x0, int z0, int w, int h);
    }

    /** Sulfur that scrubbed gas left in the ground of a column (kg of S per m²). */
    public double sulfurKgPerM2(int x, int z) {
        GasPatch p = patches.isEmpty() && known.isEmpty() ? null : patch(key(x, z));
        return p == null || p.sulfur == null ? 0 : p.sulfur[p.cell(x, z)];
    }

    /**
     * Gives sulfur back to the ground of a column: a block of it that a feature no longer shows. A patch that went with its
     * gas (it held nothing once the sulfur was in blocks) is made again to hold it.
     *
     * @return the sulfur given back (kg of S); 0 only where no domain lies
     */
    public double returnSulfurKg(int x, int z, double kg) {
        GasPatch p = kg > 0 ? claim(x, z) : null;
        if (p == null) return 0;
        int c = p.cell(x, z);
        float[] sulfur = p.sulfur();
        float was = sulfur[c];
        sulfur[c] = (float) (was + kg / p.areaM2);
        p.dirty = true;
        // the float is the store: what is given is what it gained
        return ((double) sulfur[c] - was) * p.areaM2;
    }

    /**
     * Takes sulfur out of the ground of a column: what a feature shows as blocks. At most what the
     * column of cells holds.
     *
     * @return the sulfur taken (kg of S)
     */
    public double takeSulfurKg(int x, int z, double kg) {
        GasPatch p = !(kg > 0) || patches.isEmpty() && known.isEmpty() ? null : patch(key(x, z));
        if (p == null || p.sulfur == null) return 0;
        int c = p.cell(x, z);
        double held = p.sulfur[c] * p.areaM2, taken = Math.min(kg, held);
        float left = (float) ((held - taken) / p.areaM2);
        // the float is the store: what is taken is what it lost
        taken = ((double) p.sulfur[c] - left) * p.areaM2;
        p.sulfur[c] = left;
        p.dirty = true;
        return taken;
    }

    /** Told of a column of cells whose hazard level or acid dose changed or whose ground took sulfur, at a block in its middle. Called while the field steps. */
    public interface Listener {
        void gasChanged(int x, int z);
    }

    private Listener listener;

    /** Adds a listener; each is told in the order it was added. */
    public void listen(Listener next) {
        Listener before = this.listener;
        this.listener = before == null ? next : (x, z) -> {
            before.gasChanged(x, z);
            next.gasChanged(x, z);
        };
    }

    /** Acid gas (SO2 and H2S) the ground of a column has taken: concentration × time (ppm·s). */
    public double acidDosePpmS(int x, int z) {
        GasPatch p = patches.isEmpty() && known.isEmpty() ? null : patch(key(x, z));
        return p == null || p.acid == null ? 0 : p.acid[p.cell(x, z)];
    }

    /** Gas in transit under a column (kg of that species). */
    public double inTransitKg(GasSpecies species, int x, int z) {
        int s = species.ordinal() - 1;
        GasPatch p = s < 0 || patches.isEmpty() && known.isEmpty() ? null : patch(key(x, z));
        return p == null || p.transit == null ? 0 : p.transit[s][p.cell(x, z)];
    }

    // ---- stepping ----

    @Override
    public void step(double clockS, StepBudget budget) {
        this.clockS = clockS;
        heightM = settings.get(Settings.GAS_LAYER_HEIGHT);
        diffusivity = settings.get(Settings.GAS_EDDY_DIFFUSIVITY);
        entrainment = settings.get(Settings.GAS_ENTRAINMENT);
        scrubM = settings.get(Settings.GAS_SCRUB_LENGTH);
        // regions are read and inflated on the store's writer; those read are taken up while the budget lasts
        layer.takeRead(toLoad, patches::containsKey, this::load, budget);
        if (active.isEmpty() && stepPatches == null) {
            layerS = clockS;
            lagS = 0;
            return;
        }
        // gas in transit rises patch by patch while the budget lasts, from where the last step stopped; a patch left for later
        // rises over all its time then (each keeps its own clock)
        int risen = 0;
        for (int size = active.size(); risen < size && !budget.spent(); risen++) {
            if (riseAt >= active.size()) riseAt = 0;
            GasPatch p = active.get(riseAt++);
            if (p.rising.isEmpty() || clockS - p.transitS < p.riseStepS) continue;
            rise(p, clockS - p.transitS);
            p.transitS = clockS;
            budget.work(1 + (p.rising.size() >> 2));
        }
        if (risen == active.size()) riseAt = 0;
        // a quarter of what is left is kept for publishing the hazard levels after the layer step
        long left = budget.remainingNanos();
        StepBudget layerBudget = left == Long.MAX_VALUE ? budget : new StepBudget(left - left / 4);
        if (layerS != layerS) layerS = clockS;
        if (stepPatches == null && clockS - layerS > maxLagS) {
            // too far behind: the time is given up, said aloud
            skippedS += clockS - layerS - maxLagS;
            layerS = clockS - maxLagS;
        }
        // a layer step goes over the patches active when it began, one patch at a time while the budget lasts, and goes on in the
        // next tick with the same step and direction; the clock of the layer moves when the last patch has done it
        while (!layerBudget.spent()) {
            if (stepPatches == null) {
                if (!(layerS < clockS) || active.isEmpty()) break;
                stepDt = Math.min(clockS - layerS, stepS());
                stepForwards = (sweeps++ & 1) == 0;
                stepPatches = active.toArray(new GasPatch[0]);
                stepAt = 0;
            }
            while (stepAt < stepPatches.length && !layerBudget.spent()) {
                GasPatch p = stepPatches[stepAt];
                stepPatches[stepAt++] = null;
                if (!p.active || p.layerEmpty()) continue;
                refreshElevations(p, layerBudget);
                sweep(p, stepDt, stepForwards);
                layerBudget.work(1 + ((p.maxX - p.minX + 1) * (p.maxZ - p.minZ + 1) >> 6));
            }
            if (stepAt < stepPatches.length) break;
            stepPatches = null;
            layerS += stepDt;
            steps++;
        }
        // after the layer step, as before: a layer that nothing feeds and that is thin everywhere is given to the air, and what
        // changed is published, patch by patch (last first) from where the last tick stopped, at least one patch a tick
        int settled = 0, count = active.size();
        for (; settled < count && (settled == 0 || !budget.spent()); settled++) {
            if (settleAt <= 0 || settleAt > count) settleAt = count;
            GasPatch p = active.get(--settleAt);
            settle(p);
            budget.work(1 + (p.layerEmpty() ? 0 : (p.maxX - p.minX + 1) * (p.maxZ - p.minZ + 1) >> 6));
        }
        if (settled == count) settleAt = 0;
        lagS = clockS - layerS;
        for (int a = active.size() - 1; a >= 0; a--) {
            GasPatch p = active.get(a);
            if (!p.layerEmpty() || !p.rising.isEmpty()) continue;
            active.remove(a);
            p.active = false;
            if (p.holdsNothing()) {
                // nothing left of it: the region file goes with it
                layer.markDirty(p.key);
                unlink(p);
                known.remove(p.key);
                domains.release(p.domain);
                p.domain = null;
            }
        }
    }

    /** Where the rise and the publishing of the active patches go on next tick. */
    private int riseAt, settleAt;
    /** The layer step under way: its patches, the next of them, its length and its direction; null between steps. */
    private GasPatch[] stepPatches;
    private int stepAt;
    private double stepDt;
    private boolean stepForwards;

    /** The step of the surface layer (s): a quarter of what diffusion, the fastest drift and entrainment each need, as a power of two. */
    private double stepS() {
        double dt = Double.POSITIVE_INFINITY;
        for (int a = 0; a < active.size(); a++) {
            GasPatch p = active.get(a);
            if (p.layerEmpty()) continue;
            if (diffusivity > 0) dt = Math.min(dt, 0.25 * p.dxM * p.dxM / diffusivity);
            // the drift of the densest gas the patch held when it was last looked at
            if (p.densest > 0) dt = Math.min(dt, 0.5 * p.dxM / Math.sqrt(GRAVITY * p.densest / AIR_DENSITY * heightM));
        }
        if (entrainment > 0) dt = Math.min(dt, 0.5 * heightM / entrainment);
        if (!(dt < Double.POSITIVE_INFINITY)) return maxLagS;
        return Math.scalb(1.0, Math.clamp(Math.getExponent(dt), -6, 20));
    }

    /** Gas in transit under the columns of a patch moves up for {@code dt} seconds; what arrives is scrubbed, split and let out. */
    private void rise(GasPatch p, double dt) {
        if (!(dt > 0)) return;
        double speed = p.domain.gasSpeed(), perM2 = 1 / p.areaM2, soonest = MAX_RISE_STEP_S;
        double[][] transit = p.transit;
        float[][] flux = p.flux();
        for (int i = p.rising.size() - 1; i >= 0; i--) {
            int c = p.rising.getInt(i), x = p.x(c), z = p.z(c);
            double depth = p.transitDepth[c];
            boolean steam = water != null && water.steamFluxKgPerM2S(x, z) > 0;
            double conductivity = water != null ? water.pathConductivity(x, z, depth) : RockTable.hydraulicConductivity(me.alex4386.typhon.core.platform.BlockKind.ROCK);
            double velocity = conductivity / RockTable.CONDUCTIVITY_PER_PERMEABILITY * (WATER_DENSITY - GAS_DENSITY) * GRAVITY / GAS_VISCOSITY * speed;
            double share = steam || !(depth > 0) ? 1 : 1 - Math.exp(-velocity * dt / depth);
            if (velocity > 0) soonest = Math.min(soonest, RISE_SHARE * depth / velocity);
            if (share < 1) {
                // a rest too thin for the layer to follow even if it came out at once comes out now: the tail of the exponential ends
                double thin = (1 - share) / (p.areaM2 * heightM);
                if (transit[GasPatch.CO2][c] * thin < GasSpecies.CO2.kgPerM3(SPREAD_PPM) && transit[GasPatch.SO2][c] * thin < GasSpecies.SO2.kgPerM3(SPREAD_PPM)
                        && transit[GasPatch.H2S][c] * thin < GasSpecies.H2S.kgPerM3(SPREAD_PPM)) share = 1;
            }
            GasBudget budget = budget(p.transitUid[c]);
            double co2 = transit[GasPatch.CO2][c] * share, so2 = transit[GasPatch.SO2][c] * share, h2s = transit[GasPatch.H2S][c] * share;
            double left = 0;
            for (int s = 0; s < N; s++) {
                transit[s][c] -= transit[s][c] * share;
                if (share == 1) transit[s][c] = 0;
                left += transit[s][c];
            }
            if (so2 > 0 && water != null) {
                double scrubbed = so2 * (1 - Math.exp(-water.scrubLengthM(x, z, depth) / scrubM));
                double sulfur = scrubbed * GasSpecies.SULFUR_MOLAR_MASS / GasSpecies.SO2.molarMass;
                so2 -= scrubbed;
                budget.scrubbedKg[GasSpecies.SO2.ordinal()] += scrubbed;
                budget.depositedSulfurKg += sulfur;
                if (sulfur > 0) {
                    p.sulfur()[c] += (float) (sulfur * perM2);
                    if (listener != null) listener.gasChanged(x, z);
                }
            }
            if (so2 + h2s > 0 && heat != null) {
                // sulfur gas leaves as SO2 where its path is hot and as H2S where it is cool
                int y = (int) Math.floor(p.domain.scale.yAtElevation(p.domain.scale.elevationM(surface.topY(x, z, p.domain.scale.datumY()) + 1) - depth));
                double pathC = 0.5 * (heat.temperatureC(x, y, z) + heat.temperatureC(x, surface.topY(x, z, p.domain.scale.datumY()), z));
                double hot = Math.clamp((pathC - 100) / 300, 0, 1);
                double moles = so2 / GasSpecies.SO2.molarMass + h2s / GasSpecies.H2S.molarMass;
                double so2Out = hot * moles * GasSpecies.SO2.molarMass, h2sOut = (1 - hot) * moles * GasSpecies.H2S.molarMass;
                budget.convertedKg[GasSpecies.SO2.ordinal()] += so2Out - so2;
                budget.convertedKg[GasSpecies.H2S.ordinal()] += h2sOut - h2s;
                so2 = so2Out;
                h2s = h2sOut;
            }
            double perVolume = 1 / (p.areaM2 * heightM);
            out(p, c, GasPatch.CO2, co2, budget, flux, perM2 / dt, perVolume);
            out(p, c, GasPatch.SO2, so2, budget, flux, perM2 / dt, perVolume);
            out(p, c, GasPatch.H2S, h2s, budget, flux, perM2 / dt, perVolume);
            if (co2 + so2 + h2s > 0) {
                p.include(c % p.n, c / p.n);
                p.fed = true;
            }
            if (left <= 0) {
                p.rising.set(i, p.rising.getInt(p.rising.size() - 1));
                p.rising.removeInt(p.rising.size() - 1);
            }
        }
        p.riseStepS = p.rising.isEmpty() ? 0 : soonest;
        p.dirty = true;
    }

    private void out(GasPatch p, int c, int s, double kg, GasBudget budget, float[][] flux, double perM2S, double perVolume) {
        flux[s][c] = (float) (kg * perM2S);
        if (!(kg > 0)) return;
        budget.releasedKg[s + 1] += kg;
        p.layer()[s][c] += kg * perVolume;
    }

    /** Uses the world's terrain model for the ground the gas drifts down. */
    public void terrain(me.alex4386.typhon.core.terrain.Terrain terrain) {
        this.terrain = terrain;
        for (GasPatch p : patches.values()) groundChanged(p);
    }

    /** An elevation not worked out yet. */
    private static final float UNSET = Float.NEGATIVE_INFINITY;
    /** Columns a refresh of the elevations does between two looks at the budget. */
    private static final int REFRESH_CHUNK = 256;

    private void groundChanged(GasPatch p) {
        p.elevStale = p.elevAgain = true;
    }

    /** The ground elevation of a cell (m), worked out on first use; NaN where the floor is only estimated. */
    private float elev(GasPatch p, int c) {
        float[] e = p.elev;
        if (e == null) {
            p.elev = e = new float[p.cells];
            Arrays.fill(e, UNSET);
            p.elevStale = p.elevAgain = false;
            p.elevAt = 0;
        }
        float v = e[c];
        if (v == UNSET) e[c] = v = elevation(p, c);
        return v;
    }

    private float elevation(GasPatch p, int c) {
        double y = terrain.knownY(p.x(c), p.z(c));
        return y == y ? (float) p.domain.scale.elevationM(y) : Float.NaN;
    }

    /**
     * Brings a patch's elevations up to the ground after it changed, a piece at a time while the budget lasts (at least one piece
     * a call), going on where it stopped: the columns near the gas are worked out again, the others forgotten (worked out on
     * first use). Until the pass ends the gas drifts over the ground as the columns not yet reached were last seen.
     */
    private void refreshElevations(GasPatch p, StepBudget budget) {
        if (!p.elevStale) return;
        float[] e = p.elev;
        if (e == null) {
            p.elevStale = p.elevAgain = false;
            p.elevAt = 0;
            return;
        }
        if (p.elevAt == 0) p.elevAgain = false;
        int n = p.n, x0 = p.minX - 1, x1 = p.maxX + 1, z0 = p.minZ - 1, z1 = p.maxZ + 1;
        int c = p.elevAt;
        do {
            int end = Math.min(p.cells, c + REFRESH_CHUNK), worked = 0;
            for (; c < end; c++) {
                if (e[c] == UNSET) continue;
                int ix = c % n, iz = c / n;
                if (ix < x0 || ix > x1 || iz < z0 || iz > z1) {
                    e[c] = UNSET;
                } else {
                    e[c] = elevation(p, c);
                    worked++;
                }
            }
            // the cost of a terrain read (up to four surface-model lookups) is guessed at an eighth of a unit; the budget checks
            // the guess against its clock
            budget.work(1 + (worked >> 3));
        } while (c < p.cells && !budget.spent());
        if (c < p.cells) {
            p.elevAt = c;
            return;
        }
        p.elevAt = 0;
        // changed again during the pass: one more pass for the columns already done
        p.elevStale = p.elevAgain;
    }

    /** One pass over the cells of a patch that may hold gas: spreading, drift, entrainment, dose. */
    private void sweep(GasPatch p, double dt, boolean forwards) {
        int n = p.n;
        double[][] layer = p.layer;
        double volume = p.areaM2 * heightM, vs = p.domain.scale.volumeScale();
        // grow the box by one: gas may enter the cells around it in this pass
        int x0 = Math.max(0, p.minX - 1), x1 = Math.min(n - 1, p.maxX + 1), z0 = Math.max(0, p.minZ - 1), z1 = Math.min(n - 1, p.maxZ + 1);
        int width = x1 - x0 + 1, count = width * (z1 - z0 + 1);
        for (int k = 0; k < count; k++) {
            int o = forwards ? k : count - 1 - k, ix = x0 + o % width, iz = z0 + o / width, c = iz * n + ix;
            // only faces inside the box: what a pass carried to the rim of the box goes further in the next pass, not beyond what is counted
            if (ix + 1 < n) {
                if (ix < x1) face(p, c, p, c + 1, dt, volume, vs);
            } else if (p.link[1] != null || spreads(p, c)) {
                across(p, c, 1, iz * n, dt, volume, vs);
            }
            if (iz + 1 < n) {
                if (iz < z1) face(p, c, p, c + n, dt, volume, vs);
            } else if (p.link[3] != null || spreads(p, c)) {
                across(p, c, 3, ix, dt, volume, vs);
            }
            // the faces towards − belong to the patch beyond, unless that one is not looking at them
            if (ix == 0 && (p.link[0] == null ? spreads(p, c) : !looksAt(p.link[0], n - 1, iz))) across(p, c, 0, iz * n + n - 1, dt, volume, vs);
            if (iz == 0 && (p.link[2] == null ? spreads(p, c) : !looksAt(p.link[2], ix, n - 1))) across(p, c, 2, (n - 1) * n + ix, dt, volume, vs);
        }
        cellSteps += count;
        // entrainment into the air above, the dose the ground takes, and where the layer reaches now
        double keep = Math.exp(-entrainment * dt / heightM);
        GasBudget world = budget(0);
        double[] co2 = layer[GasPatch.CO2], so2 = layer[GasPatch.SO2], h2s = layer[GasPatch.H2S];
        double lostCo2 = 0, lostSo2 = 0, lostH2s = 0;
        double floorCo2 = GasSpecies.CO2.kgPerM3(SPREAD_PPM), floorSo2 = GasSpecies.SO2.kgPerM3(SPREAD_PPM), floorH2s = GasSpecies.H2S.kgPerM3(SPREAD_PPM);
        int minX = Integer.MAX_VALUE, maxX = -1, minZ = Integer.MAX_VALUE, maxZ = -1;
        for (int iz = z0; iz <= z1; iz++) {
            for (int ix = x0; ix <= x1; ix++) {
                int c = iz * n + ix;
                double a = co2[c], b = so2[c], d = h2s[c];
                if (a == 0 && b == 0 && d == 0) continue;
                lostCo2 += a - (co2[c] = a * keep);
                lostSo2 += b - (so2[c] = b * keep);
                lostH2s += d - (h2s[c] = d * keep);
                if (co2[c] < floorCo2 && so2[c] < floorSo2 && h2s[c] < floorH2s) {
                    // too thin to follow: the air has it
                    lostCo2 += co2[c];
                    lostSo2 += so2[c];
                    lostH2s += h2s[c];
                    co2[c] = so2[c] = h2s[c] = 0;
                    continue;
                }
                double acid = (GasSpecies.SO2.ppm(so2[c]) + GasSpecies.H2S.ppm(h2s[c])) * dt;
                if (acid > 0) p.acid()[c] += (float) acid;
                if (ix < minX) minX = ix;
                if (ix > maxX) maxX = ix;
                if (iz < minZ) minZ = iz;
                if (iz > maxZ) maxZ = iz;
            }
        }
        world.ventilatedKg[GasSpecies.CO2.ordinal()] += lostCo2 * volume;
        world.ventilatedKg[GasSpecies.SO2.ordinal()] += lostSo2 * volume;
        world.ventilatedKg[GasSpecies.H2S.ordinal()] += lostH2s * volume;
        p.minX = minX;
        p.maxX = maxX;
        p.minZ = minZ;
        p.maxZ = maxZ;
        p.dirty = true;
    }

    /** Whether a patch's own pass covers one of its cells. */
    private static boolean looksAt(GasPatch p, int ix, int iz) {
        return p.active && !p.layerEmpty() && ix >= p.minX - 1 && ix <= p.maxX + 1 && iz >= p.minZ - 1 && iz <= p.maxZ + 1;
    }

    /** Whether a cell holds enough gas for the patch beyond its edge to be worth making. */
    private boolean spreads(GasPatch p, int c) {
        return GasSpecies.CO2.ppm(p.layer[GasPatch.CO2][c]) >= CLEAR_PPM || GasSpecies.SO2.ppm(p.layer[GasPatch.SO2][c]) >= CLEAR_PPM
                || GasSpecies.H2S.ppm(p.layer[GasPatch.H2S][c]) >= CLEAR_PPM;
    }

    /** The face between an edge cell and the cell beyond it in the neighbouring patch, which is made if gas is about to cross. */
    private void across(GasPatch p, int c, int d, int other, double dt, double volume, double vs) {
        GasPatch nb = p.link[d];
        if (nb == null) {
            nb = claim((p.px + DX[d]) << 8, (p.pz + DZ[d]) << 8);
            if (nb == null) return;
        }
        if (nb.shift != p.shift || nb.areaM2 != p.areaM2) return; // two geometries: the layer does not cross (rare, and said in the design)
        if (nb.elevStale && !nb.active && nb.elev != null) {
            // no pass of its own refreshes a patch at rest: its elevations are worked out afresh on first use
            nb.elev = null;
            nb.elevStale = nb.elevAgain = false;
            nb.elevAt = 0;
        }
        nb.layer();
        boolean before = nb.layerEmpty();
        if ((d & 1) != 0) face(p, c, nb, other, dt, volume, vs);
        else face(nb, other, p, c, dt, volume, vs);
        double[][] layer = nb.layer;
        if (layer[0][other] != 0 || layer[1][other] != 0 || layer[2][other] != 0) {
            nb.include(other % nb.n, other / nb.n);
            if (before) activate(nb);
        }
    }

    /**
     * Gas crossing the face between two neighbouring cells (a towards −, b towards +) in {@code dt}
     * seconds: spreading down the difference in concentration, never past half way to equal, and the
     * downhill drift of the upper cell's gas, never more than a fifth of what it holds.
     */
    private void face(GasPatch pa, int a, GasPatch pb, int b, double dt, double volume, double vs) {
        double[][] la = pa.layer, lb = pb.layer;
        double a0 = la[0][a], a1 = la[1][a], a2 = la[2][a], b0 = lb[0][b], b1 = lb[1][b], b2 = lb[2][b];
        if (a0 == 0 && a1 == 0 && a2 == 0 && b0 == 0 && b1 == 0 && b2 == 0) return;
        // D × (ΔC / dx) × (H × dx × volume scale) × dt, in kg, as a share of a cell's volume
        double spread = Math.min(0.25, diffusivity * heightM * vs * dt / volume);
        double drift = 0;
        float ea = elev(pa, a), eb = elev(pb, b);
        boolean down = ea > eb; // a is the upper cell; false also where a floor is only estimated
        if (ea == ea && eb == eb && ea != eb) {
            double u0 = down ? a0 : b0, u1 = down ? a1 : b1, u2 = down ? a2 : b2;
            double excess = excess(u0, u1, u2);
            if (excess > 0) {
                double slope = Math.abs(ea - eb) / pa.dxM;
                double speed = Math.sqrt(GRAVITY * excess / AIR_DENSITY * heightM) * Math.min(1, slope / FULL_DRIFT_SLOPE);
                // u × H × dx × volume scale × dt of the upper cell's air, as a share of its volume
                drift = Math.min(0.2, speed * heightM * pa.dxM * vs * dt / volume);
            }
        }
        for (int s = 0; s < N; s++) {
            double ca = la[s][a], cb = lb[s][b];
            if (ca == 0 && cb == 0) continue;
            double q = spread * (ca - cb); // from a to b, kg/m³ of a cell
            if (drift > 0) q += down ? drift * ca : -drift * cb;
            la[s][a] = ca - q;
            lb[s][b] = cb + q;
        }
    }

    /** How much denser than air (kg/m³) air holding these concentrations of CO2, SO2 and H2S is: each displaces its own volume of air. */
    static double excess(double co2, double so2, double h2s) {
        return co2 * (1 - GasSpecies.AIR_MOLAR_MASS / GasSpecies.CO2.molarMass) + so2 * (1 - GasSpecies.AIR_MOLAR_MASS / GasSpecies.SO2.molarMass)
                + h2s * (1 - GasSpecies.AIR_MOLAR_MASS / GasSpecies.H2S.molarMass);
    }

    /** Once a tick, patch by patch within the budget: a layer that nothing feeds and that is thin everywhere is given to the air; what changed is published. */
    private void settle(GasPatch p) {
        boolean fed = p.fed;
        p.fed = false;
        if (p.layer != null && !p.layerEmpty()) {
            double[] co2 = p.layer[GasPatch.CO2], so2 = p.layer[GasPatch.SO2], h2s = p.layer[GasPatch.H2S];
            double most = 0, sumCo2 = 0, sumSo2 = 0, sumH2s = 0, densest = 0;
            for (int iz = p.minZ; iz <= p.maxZ; iz++) {
                for (int ix = p.minX; ix <= p.maxX; ix++) {
                    int c = iz * p.n + ix;
                    double a = GasSpecies.CO2.ppm(co2[c]), b = GasSpecies.SO2.ppm(so2[c]), d = GasSpecies.H2S.ppm(h2s[c]);
                    most = Math.max(most, Math.max(a, Math.max(b, d)));
                    sumCo2 += co2[c];
                    sumSo2 += so2[c];
                    sumH2s += h2s[c];
                    densest = Math.max(densest, excess(co2[c], so2[c], h2s[c]));
                    publish(p, c, GasHazard.level(a, b, d), a, b, d);
                }
            }
            p.densest = densest;
            if (most < CLEAR_PPM && !fed && p.rising.isEmpty()) {
                double volume = p.areaM2 * heightM;
                GasBudget world = budget(0);
                world.ventilatedKg[GasSpecies.CO2.ordinal()] += sumCo2 * volume;
                world.ventilatedKg[GasSpecies.SO2.ordinal()] += sumSo2 * volume;
                world.ventilatedKg[GasSpecies.H2S.ordinal()] += sumH2s * volume;
                for (int iz = p.minZ; iz <= p.maxZ; iz++) for (int ix = p.minX; ix <= p.maxX; ix++) publish(p, iz * p.n + ix, GasHazard.NONE, 0, 0, 0);
                p.clearLayer();
            }
        }
    }

    /**
     * Concentrations closer than this to what is published are not published again: 2 % of it, or 0.1 ppm. What
     * reads them (gas filters wearing, {@code GasHazard} levels) does not tell such a step apart.
     */
    static final double PPM_STEP = 0.02, PPM_FLOOR = 0.1;

    private static boolean ppmMoved(float was, double now) {
        return Math.abs(now - was) > Math.max(PPM_FLOOR, PPM_STEP * was);
    }

    /** Writes the hazard level, the acid dose and the concentrations (ppm) of a column into the lock-free view where they changed. */
    private void publish(GasPatch p, int c, int level, double co2Ppm, double so2Ppm, double h2sPpm) {
        if (view == null) return;
        if (p.level == null) {
            if (level == 0 && p.acid == null && co2Ppm + so2Ppm + h2sPpm < PPM_FLOOR) return;
            p.level = new byte[p.cells];
            p.acidPublished = new float[p.cells];
            p.ppmPublished = new float[3 * p.cells];
        }
        float dose = p.acid == null ? 0 : p.acid[c];
        boolean doseMoved = Math.abs(dose - p.acidPublished[c]) > Math.max(60, 0.02f * p.acidPublished[c]);
        float[] was = p.ppmPublished;
        boolean ppmMoved = ppmMoved(was[3 * c], co2Ppm) || ppmMoved(was[3 * c + 1], so2Ppm) || ppmMoved(was[3 * c + 2], h2sPpm);
        if (p.level[c] == level && !doseMoved && !ppmMoved) return;
        int x0 = (p.px << 8) + ((c % p.n) << p.shift), z0 = (p.pz << 8) + ((c / p.n) << p.shift), size = Math.max(SurfaceModel.CELL, 1 << p.shift);
        for (int dz = 0; dz < size; dz += SurfaceModel.CELL) {
            for (int dx = 0; dx < size; dx += SurfaceModel.CELL) {
                if (p.level[c] != level) view.setGasLevel(x0 + dx, z0 + dz, level);
                if (doseMoved) view.acidDose(x0 + dx, z0 + dz, dose);
                if (ppmMoved) view.gasPpm(x0 + dx, z0 + dz, (float) co2Ppm, (float) so2Ppm, (float) h2sPpm);
            }
        }
        boolean levelMoved = p.level[c] != level;
        p.level[c] = (byte) level;
        if (doseMoved) p.acidPublished[c] = dose;
        if (ppmMoved) {
            was[3 * c] = (float) co2Ppm;
            was[3 * c + 1] = (float) so2Ppm;
            was[3 * c + 2] = (float) h2sPpm;
        }
        if (listener != null && (levelMoved || doseMoved)) listener.gasChanged(p.x(c), p.z(c));
    }

    // ---- observations ----

    @Override
    public void surfaceChanged(int x, int z, int oldTopY, int topY) {
        if (patches.isEmpty()) return;
        GasPatch p = patches.get(key(x, z));
        if (p != null) groundChanged(p);
    }

    @Override
    public void climateChanged(int chunkX, int chunkZ) {}

    @Override
    public void blockChanged(int x, int y, int z) {}

    @Override
    public void sectionObserved(long sectionKey, byte[] kinds4096) {}

    @Override
    public void sectionUnloaded(long sectionKey) {}

    // ---- saving ----

    @Override
    public void beforeSave() {
        for (GasPatch p : patches.values()) {
            if (!p.dirty) continue;
            p.dirty = false;
            layer.markDirty(p.key);
        }
    }

    /** Call after the store dropped idle regions from memory: their patches leave the field until they are asked for again. */
    public void afterSave() {
        for (var it = patches.long2ObjectEntrySet().fastIterator(); it.hasNext(); ) {
            GasPatch p = it.next().getValue();
            if (layer.ifLoaded(p.key) == p) continue;
            for (int d = 0; d < 4; d++) {
                if (p.link[d] != null) p.link[d].link[d ^ 1] = null;
                p.link[d] = null;
            }
            it.remove();
        }
        lastKey = Long.MIN_VALUE;
    }

    boolean keep(GasPatch p) {
        return p.active;
    }

    public JsonArray budgetsToJson() {
        JsonArray array = new JsonArray();
        long[] uids = budgets.keySet().toLongArray();
        java.util.Arrays.sort(uids);
        for (long uid : uids) {
            JsonObject o = new JsonObject();
            o.addProperty("uid", Long.toHexString(uid));
            o.add("budget", budgets.get(uid).toJson());
            array.add(o);
        }
        return array;
    }

    public void loadBudgets(JsonArray array) throws IOException {
        for (JsonElement e : array) {
            if (!e.isJsonObject()) throw new IOException("a gas budget is not an object");
            JsonObject o = e.getAsJsonObject();
            Json.keys(o, "gas budget", "uid", "budget");
            long uid;
            try {
                uid = Long.parseUnsignedLong(Json.string(o, "uid"), 16);
            } catch (NumberFormatException bad) {
                throw new IOException("a gas budget of no volcano");
            }
            budget(uid).load(Json.object(o, "budget"));
        }
    }

    @Override
    public EngineStats stats() {
        int cells = 0, quiet = 0;
        for (GasPatch p : patches.values()) {
            int box = p.layerEmpty() ? 0 : (p.maxX - p.minX + 1) * (p.maxZ - p.minZ + 1);
            cells += box + p.rising.size();
            quiet += p.cells - box;
        }
        return new EngineStats(0, 0, cells, quiet, lagS, skippedS, 0, 0);
    }

    public long steps() {
        return steps;
    }

    public long cellSteps() {
        return cellSteps;
    }

    public double layerHeightM() {
        return heightM;
    }
}
