package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.field.CellGrid;
import me.alex4386.typhon.core.field.CrustColumn;
import me.alex4386.typhon.core.field.CylinderConduction;
import me.alex4386.typhon.core.field.PhaseModel;
import me.alex4386.typhon.core.field.RockTable;
import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.heat.HeatField;
import me.alex4386.typhon.core.physics.Conduit;
import me.alex4386.typhon.core.physics.ConduitInput;
import me.alex4386.typhon.core.physics.EruptionClassifier;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.VentEnvironment;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.settings.Settings;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import me.alex4386.typhon.core.store.Json;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;

/**
 * The reduced model a sprint runs by default: the volcano's slow system stepped by events, not by
 * time. Between two ruptures of the deep source nothing fast happens, so the clock jumps by the
 * repose {@code V_s β_s ΔP_c / Q}. Each pulse is a dike walked up the site's crust column in closed
 * form, with {@link DikeMechanics} as {@code Plumbing.stepDike} uses it (toughness, neutral buoyancy,
 * freezing length), to where it stops: it freezes, opens a sill, joins the molten body, or reaches
 * the surface and erupts.
 *
 * <p>Heat is carried on a coarse axisymmetric column around the site: rings of the world's own cell
 * columns, and the world's own cell layers, with the heat field's laws. Its base is held at the
 * supply's temperature over the source; the loss past its outer ring is analytic
 * ({@link CylinderConduction}). The magma in it stacks, melts rock and freezes by the rules of the
 * cells (sill stacking as in Annen et al. 2006). The molten cells are the lumped body: its volume,
 * enthalpy, composition and crystals are theirs, its pressure is a {@link Reservoir}'s state
 * equation over the elastic excess the pulses bring, and its eruptions are the closed-form
 * {@link Decline}.
 *
 * <p>Nothing of the world changes while it runs. At the end the column is written back once, cell by
 * cell, within the step budget ({@link #writeBack}).
 */
final class CoarseSprint {
    /** The share of the explicit stability limit a column step uses: the heat field's own. */
    private static final double STABILITY = 0.4;
    /** Rings at most: a resolution choice; a ring is never narrower than a cell. */
    static final int MAX_RINGS = 24;
    /**
     * How far past the source's footprint the column reaches: this many diffusion lengths √(κ t) of the
     * sprint, so that the heat that leaves the footprint stays inside the column.
     */
    static final double DIFFUSION_LENGTHS = 3;
    /** Above every layer this close (K) to its background and holding no magma, the column is not stepped: the heat field's relaxed limit. */
    static final double RELAXED_K = 0.25;
    /** Conductivity over volumetric heat capacity of the crust, for the column's reach only (m²/s): 1e-6, the usual rock value. */
    static final double REACH_DIFFUSIVITY = 1e-6;

    final Plumbing p;
    final ScaleDomain domain;
    final CellGrid grid;
    final HeatField heat;
    final CrustColumn crust;
    double targetS;
    final boolean through;
    /** The volcano's age when the column was read (s): what the forecast is dated from. */
    double ageAtStartS;
    double doneS;
    /** Why it stopped: it ran its years, or (not through) a dike would reach the surface. */
    boolean finished, atEruption;

    // the column: layers are the world's block layers from the bottom up, rings are sets of cell columns
    final int bottomY, layers, rings;
    final double width;
    final double[] dy, centreM, bg, perArea;
    final double[] ringAreaM2, ringOuterM, ringCentreM;
    final int x0, z0;
    /** The world cell columns (block x, z of a cell) of each ring. */
    int[][] ringX, ringZ;
    /** Per cell (layer × rings + ring): temperature, magma fraction, its rock's melted fraction, frozen magma fraction, composition. */
    final double[] t, m, melted, pluton, silica, water, co2, sulfur;
    final BlockKind[] law;
    /**
     * The rock of each layer where the field has not read the world: the material the field gives a
     * cell it makes there ({@link HeatField#assumedMaterial}), not the site's crust column. The column
     * stands in for the field and is written back into it, cell by cell in its own material; the
     * crust column is what the dikes rise through.
     */
    final BlockKind[] rock;
    /** Magma volume each cell held at the start (m³): the write-back adds the difference. */
    final double[] startM3;
    /** Cells of the molten body. */
    final boolean[] member;
    final double sourceRadiusM, supplyC, supplyM3PerS;
    boolean sourceHot, blocked;
    /**
     * A dike from the source joined the body and stays open: the supply goes on into the body through
     * it while the rock at its root is above the magma's solidus ({@code Plumbing} keeps such a dike
     * CONNECTED until it freezes).
     */
    boolean connected;
    // the deep source and the body
    double sourceStoredM3;
    final double sourceCapacity, sourceLimitPa;
    /** The pressure model of the lumped body (a reservoir with no cells), and the elastic excess it holds (m³). */
    final Reservoir body = new Reservoir(0);
    double bodyExcessM3, bodyBreadthM;
    private Magma lastBodyMagma;
    private int lastBodyTop = -1;
    // books
    final MagmaBudget budget = new MagmaBudget();
    /** Heat the plumbing gave the column (the magma's enthalpy above the cells it entered) and took out of it (J). */
    double deliveredJ, takenJ;
    /** Heat the source's hot base gave the column, and what the column lost past its sides, its relaxed top and its base elsewhere (J). */
    double bottomInJ, lostJ;
    /**
     * Change of what the column holds where a cell took another law at the temperature it had (J):
     * magma became its majority. The heat field books its own such changes as {@code materialJ}.
     */
    double materialJ;
    /** What the column held over its background when it was read (J): {@link #columnJ}. */
    double startJ;
    final ArrayList<Plumbing.AgedEruption> eruptions = new ArrayList<>();
    /** What the eruptions' products are built from, in the order of {@link #eruptions} (products plan P8). */
    final ArrayList<AgedProducts> products = new ArrayList<>();
    /** The air over the site's vent, read at the first eruption: one air for the whole sprint (flag: no climate of winds). */
    private me.alex4386.typhon.core.physics.Column.Air ventAir;
    /**
     * Pressures an eruption's decline is sampled at for its product split and duration (a numerical resolution, flagged):
     * a feed's volume leaves evenly in pressure, so the midpoints of equal pressure steps each stand for an equal volume.
     */
    static final int SPLIT_SAMPLES = 4;
    /** The lowest base and the highest tip (m) of the dikes that rose on the site's axis. */
    double traceBaseM = Double.NaN, traceTipM = Double.NaN;
    long pulses, sills;
    /** The eruption under way, whose end pressure is still being bisected; null when none is. */
    private Eruption eruption;
    /** Volume the pulses delivered to sills and the body (m³). */
    double deliveredM3;
    double lastSillM = Double.NaN;
    /** Model time of the first pulse (s; NaN before it): the next rupture, for the forecast. */
    double firstPulseS = Double.NaN;
    /**
     * The eruption a sprint that is not through stopped before, as the coarse model would run it: its
     * conduit, magma, start pressure, the elevation of the dike's base, whether the source fed it, the
     * volume it would erupt (m³) and its steady output at the start. Null until then. For the forecast.
     */
    ConduitInput nextConduit;
    Magma nextMagma;
    double nextStartPa = Double.NaN, nextBaseM = Double.NaN, nextVolumeM3 = Double.NaN;
    boolean nextFromSource;
    me.alex4386.typhon.core.physics.VentOutput nextOutput;
    // constants
    final double mu, nu, toughness, lockUp;
    // progress
    private double stretchLeftS = Double.NaN;
    private int activeTop;
    int writeLayer, writeRing, writtenTop = -1;
    /** What the write-back put into the field and took out of it (J). */
    double writtenJ, writeTakenJ;

    CoarseSprint(Plumbing p, ScaleDomain domain, double years, boolean through) {
        this(p, domain, years, through, true);
    }

    /**
     * @param take whether the bodies' elastic excess moves into the column (a sprint, which writes it
     *     back), or the column only counts it and the bodies keep theirs (the forecast, which runs over
     *     steps while the world goes on and changes nothing)
     */
    CoarseSprint(Plumbing p, ScaleDomain domain, double years, boolean through, boolean take) {
        this.p = p;
        this.domain = domain;
        this.grid = domain.grid;
        this.heat = p.world.heat;
        this.crust = p.site.crust;
        this.targetS = years * Plumbing.YEAR_S;
        this.through = through;
        this.ageAtStartS = p.ageS;
        budget.law = p.budget.law;
        mu = p.settings.get(Settings.ROCK_SHEAR_MODULUS);
        nu = p.settings.get(Settings.ROCK_POISSON_RATIO);
        toughness = p.settings.get(Settings.PLUMBING_FRACTURE_TOUGHNESS);
        lockUp = p.settings.get(Settings.PLUMBING_LOCK_UP);
        supplyM3PerS = p.siteSupplyM3PerS();
        MeltSource source = p.source();
        sourceStoredM3 = source.storedM3;
        sourceCapacity = source.capacityM3PerPa();
        sourceLimitPa = source.ruptureLimitPa;
        sourceRadiusM = source.footprintRadiusM();
        supplyC = p.site.supply.temperatureC();
        sourceHot = supplyM3PerS > 0 && !source.held();
        // the column: from the domain's bottom to the ground at the site
        bottomY = p.world.bottomY();
        int top = (int) Math.floor(domain.scale.yAtElevation(crust.surfaceM())) - 1;
        layers = Math.max(1, top - bottomY + 1);
        dy = new double[layers];
        centreM = new double[layers];
        bg = new double[layers];
        perArea = new double[layers];
        rock = new BlockKind[layers];
        for (int i = 0; i < layers; i++) {
            int y = bottomY + i;
            dy[i] = grid.dyM(y);
            centreM[i] = domain.scale.elevationM(y) + dy[i] / 2;
            bg[i] = heat.backgroundC(p.site.x, y, p.site.z);
            rock[i] = assumedRock(y);
            perArea[i] = grid.volumeM3(y) / grid.areaTopM2();
        }
        // rings of the world's cell columns, out to the footprint plus the heat's reach over the sprint
        double reach = sourceRadiusM + DIFFUSION_LENGTHS * Math.sqrt(REACH_DIFFUSIVITY * targetS);
        double block = domain.scale.horizontalMetresPerBlock();
        width = Math.max(grid.dxM(), reach / MAX_RINGS);
        rings = Math.max(1, (int) Math.ceil(reach / width));
        ringAreaM2 = new double[rings];
        ringOuterM = new double[rings];
        ringCentreM = new double[rings];
        size = 1 << grid.shift;
        span = ((int) Math.ceil(reach / block) / size + 1) * size;
        x0 = Math.floorDiv(p.site.x, size) * size;
        z0 = Math.floorDiv(p.site.z, size) * size;
        for (int j = 0; j < rings; j++) {
            ringOuterM[j] = (j + 1) * width;
            ringCentreM[j] = (j + 0.5) * width;
        }
        int n = layers * rings;
        t = new double[n];
        m = new double[n];
        melted = new double[n];
        pluton = new double[n];
        silica = new double[n];
        water = new double[n];
        co2 = new double[n];
        sulfur = new double[n];
        law = new BlockKind[n];
        startM3 = new double[n];
        member = new boolean[n];
        this.take = take;
        body.compressibilityPerPa = p.compressibility();
        // the rings and the world's state of the column are read over the steps that follow, within their budget ({@link #prepare})
        rowDz = -span;
        ringCount = new int[rings];
    }

    /** {@link #rock} of a block layer; the column holds no void, so where the field would take the site's column to be void, the crust column's kind. */
    private BlockKind assumedRock(int y) {
        BlockKind kind = heat.assumedMaterial(domain, p.site.x, y, p.site.z);
        return RockTable.isVoid(kind) ? crust.kindAt(domain.scale.elevationM(y) + grid.dyM(y) / 2) : kind;
    }

    // ---- a write-back under way, saved and read ----

    /**
     * What a coarse sprint that is writing its column back needs to go on after a load: the column's
     * geometry (its rings are laid out again from it), the state of each cell, where the write-back
     * stands, and the books the volcano takes when it is done. The cells already written are the
     * world's and are saved with it, so the save holds the column and the cursor that writes the rest.
     */
    JsonObject writingJson() {
        if (writtenTop < 0) {
            findActive();
            writtenTop = activeTop;
        }
        JsonObject o = new JsonObject();
        o.addProperty("targetS", targetS);
        o.addProperty("through", through);
        o.addProperty("ageAtStartS", ageAtStartS);
        o.addProperty("doneS", doneS);
        o.addProperty("atEruption", atEruption);
        o.addProperty("bottomY", bottomY);
        o.addProperty("layers", layers);
        o.addProperty("rings", rings);
        o.addProperty("width", width);
        o.addProperty("x0", x0);
        o.addProperty("z0", z0);
        o.addProperty("span", span);
        o.add("bg", numbers(bg));
        for (String key : new String[]{"t", "m", "pluton", "silica", "water", "co2", "sulfur", "startM3"}) o.add(key, numbers(array(key)));
        JsonArray laws = new JsonArray();
        for (BlockKind k : law) laws.add(k.name());
        o.add("law", laws);
        o.addProperty("writeLayer", writeLayer);
        o.addProperty("writeRing", writeRing);
        o.addProperty("writtenTop", writtenTop);
        o.addProperty("writtenJ", writtenJ);
        o.addProperty("writeTakenJ", writeTakenJ);
        o.addProperty("sourceStoredM3", sourceStoredM3);
        o.add("budget", budget.toJson());
        o.addProperty("deliveredJ", deliveredJ);
        o.addProperty("takenJ", takenJ);
        o.addProperty("bottomInJ", bottomInJ);
        o.addProperty("lostJ", lostJ);
        o.addProperty("materialJ", materialJ);
        o.addProperty("startJ", startJ);
        o.addProperty("bodyExcessM3", bodyExcessM3);
        o.add("bodyMagma", Plumbing.magma(body.magma));
        o.add("bodyTopM", maybe(body.topM));
        JsonArray list = new JsonArray();
        for (Plumbing.AgedEruption e : eruptions) list.add(Plumbing.agedJson(e));
        o.add("eruptions", list);
        list = new JsonArray();
        for (AgedProducts b : products) list.add(b.toJson());
        o.add("products", list);
        o.addProperty("deliveredM3", deliveredM3);
        o.addProperty("pulses", pulses);
        o.addProperty("sills", sills);
        o.add("lastSillM", maybe(lastSillM));
        o.add("traceBaseM", maybe(traceBaseM));
        o.add("traceTipM", maybe(traceTipM));
        return o;
    }

    private static final String[] WRITING_KEYS = {"targetS", "through", "ageAtStartS", "doneS", "atEruption", "bottomY", "layers", "rings", "width", "x0",
            "z0", "span", "bg", "t", "m", "pluton", "silica", "water", "co2", "sulfur", "startM3", "law", "writeLayer", "writeRing", "writtenTop", "writtenJ",
            "writeTakenJ", "sourceStoredM3", "budget", "deliveredJ", "takenJ", "bottomInJ", "lostJ", "materialJ", "startJ", "bodyExcessM3", "bodyMagma",
            "bodyTopM", "eruptions", "products", "deliveredM3", "pulses", "sills", "lastSillM", "traceBaseM", "traceTipM"};

    private double[] array(String key) {
        return switch (key) {
            case "t" -> t;
            case "m" -> m;
            case "pluton" -> pluton;
            case "silica" -> silica;
            case "water" -> water;
            case "co2" -> co2;
            case "sulfur" -> sulfur;
            case "startM3" -> startM3;
            default -> throw new IllegalArgumentException(key);
        };
    }

    private static JsonArray numbers(double[] values) {
        JsonArray a = new JsonArray();
        for (double v : values) a.add(v);
        return a;
    }

    private static void numbers(JsonObject o, String key, double[] into) throws IOException {
        JsonArray a = Json.array(o, key);
        if (a.size() != into.length) throw new IOException("\"" + key + "\" has " + a.size() + " values, not " + into.length);
        for (int i = 0; i < into.length; i++) {
            JsonElement e = a.get(i);
            if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber() || !Double.isFinite(e.getAsDouble())) throw new IOException("\"" + key + "\" holds a value that is not a finite number");
            into[i] = e.getAsDouble();
        }
    }

    /** NaN as null: JSON has no NaN. */
    static JsonElement maybe(double v) {
        return v == v ? new JsonPrimitive(v) : JsonNull.INSTANCE;
    }

    static double maybe(JsonObject o, String key) throws IOException {
        JsonElement e = o.get(key);
        return e == null || e.isJsonNull() ? Double.NaN : Json.number(o, key);
    }

    /** A coarse sprint that was writing its column back when it was saved: it lays its rings out again, then writes the rest ({@link #writeBack}). */
    CoarseSprint(Plumbing p, ScaleDomain domain, JsonObject o) throws IOException {
        Json.keys(o, "coarse write-back", WRITING_KEYS);
        this.p = p;
        this.domain = domain;
        this.grid = domain.grid;
        this.heat = p.world.heat;
        this.crust = p.site.crust;
        this.targetS = Json.number(o, "targetS");
        this.through = Json.bool(o, "through");
        this.ageAtStartS = Json.number(o, "ageAtStartS");
        this.doneS = Json.number(o, "doneS");
        this.atEruption = Json.bool(o, "atEruption");
        this.finished = true;
        this.take = true;
        budget.law = p.budget.law;
        mu = nu = toughness = lockUp = Double.NaN; // the model does not run again
        supplyM3PerS = sourceRadiusM = supplyC = sourceCapacity = sourceLimitPa = Double.NaN;
        bottomY = Json.int32(o, "bottomY");
        layers = Json.int32(o, "layers");
        rings = Json.int32(o, "rings");
        width = Json.number(o, "width");
        x0 = Json.int32(o, "x0");
        z0 = Json.int32(o, "z0");
        span = Json.int32(o, "span");
        size = 1 << grid.shift;
        if (layers < 1 || rings < 1 || rings > MAX_RINGS || !(width > 0) || span < 0) throw new IOException("coarse write-back: a column that cannot be");
        dy = new double[layers];
        centreM = new double[layers];
        bg = new double[layers];
        perArea = new double[layers];
        rock = new BlockKind[layers];
        for (int i = 0; i < layers; i++) {
            int y = bottomY + i;
            dy[i] = grid.dyM(y);
            centreM[i] = domain.scale.elevationM(y) + dy[i] / 2;
            rock[i] = assumedRock(y);
            perArea[i] = grid.volumeM3(y) / grid.areaTopM2();
        }
        numbers(o, "bg", bg);
        ringAreaM2 = new double[rings];
        ringOuterM = new double[rings];
        ringCentreM = new double[rings];
        for (int j = 0; j < rings; j++) {
            ringOuterM[j] = (j + 1) * width;
            ringCentreM[j] = (j + 0.5) * width;
        }
        int n = layers * rings;
        t = new double[n];
        m = new double[n];
        melted = new double[n];
        pluton = new double[n];
        silica = new double[n];
        water = new double[n];
        co2 = new double[n];
        sulfur = new double[n];
        startM3 = new double[n];
        member = new boolean[n];
        for (String key : new String[]{"t", "m", "pluton", "silica", "water", "co2", "sulfur", "startM3"}) numbers(o, key, array(key));
        law = new BlockKind[n];
        JsonArray laws = Json.array(o, "law");
        if (laws.size() != n) throw new IOException("coarse write-back: \"law\" has " + laws.size() + " values, not " + n);
        try {
            for (int k = 0; k < n; k++) law[k] = BlockKind.valueOf(laws.get(k).getAsString());
        } catch (RuntimeException x) {
            throw new IOException("coarse write-back: a material this version does not know");
        }
        writeLayer = Json.int32(o, "writeLayer");
        writeRing = Json.int32(o, "writeRing");
        writtenTop = Json.int32(o, "writtenTop");
        if (writtenTop < 0 || writtenTop >= layers || writeRing < 0 || writeRing >= rings || writeLayer < 0) throw new IOException("coarse write-back: a cursor outside its column");
        writtenJ = Json.number(o, "writtenJ");
        writeTakenJ = Json.number(o, "writeTakenJ");
        sourceStoredM3 = Json.number(o, "sourceStoredM3");
        budget.load(Json.object(o, "budget"));
        deliveredJ = Json.number(o, "deliveredJ");
        takenJ = Json.number(o, "takenJ");
        bottomInJ = Json.number(o, "bottomInJ");
        lostJ = Json.number(o, "lostJ");
        materialJ = Json.number(o, "materialJ");
        startJ = Json.number(o, "startJ");
        bodyExcessM3 = Json.number(o, "bodyExcessM3");
        body.magma = Plumbing.magma(Json.object(o, "bodyMagma"));
        body.topM = maybe(o, "bodyTopM");
        for (JsonElement e : Json.array(o, "eruptions")) eruptions.add(Plumbing.agedOf(e));
        for (JsonElement e : Json.array(o, "products")) products.add(AgedProducts.fromJson(e));
        deliveredM3 = Json.number(o, "deliveredM3");
        pulses = Json.integer(o, "pulses");
        sills = Json.integer(o, "sills");
        lastSillM = maybe(o, "lastSillM");
        traceBaseM = maybe(o, "traceBaseM");
        traceTipM = maybe(o, "traceTipM");
        // the rings are laid out again by the budgeted pieces of prepare; nothing is read
        restored = true;
        rowDz = -span;
        ringCount = new int[rings];
    }

    /** Read from a save in the middle of its write-back: {@link #prepare} lays out the rings and reads nothing. */
    private boolean restored;

    // ---- reading the column, in pieces ----

    private static final BlockKind[] KINDS = BlockKind.values();
    private final boolean take;
    private final int size, span;
    /** 0 counts the rings' columns, 1 fills them, 2 lists the sections near the site, 3 reads the heat, 4 the magma, 5 done. */
    private int phase;
    private int rowDz, cursor;
    private int[] ringCount;
    private ArrayList<me.alex4386.typhon.core.heat.HeatSection> heatList;
    private ArrayList<MagmaCells.Section> magmaList;
    private double[] sumT, sumM, sumSilica, sumWater, sumCo2, sumS, sumMelted, temps;
    private int[] seenT, magmaLaw, kindVotes;
    private BlockKind[] voted;

    /** Whether the column has been read and the model can run. */
    boolean prepared() {
        return phase == 5;
    }

    /**
     * Reads the column within the budget, a row of the ring square or one section at a time, and
     * goes on where it stopped on the next call. When everything is read it averages the rings,
     * counts what the column holds, takes the bodies' excess (a sprint) and marks the body, all in
     * that one call, so that what it read and what it took agree.
     *
     * @return whether the column is read
     */
    boolean prepare(StepBudget work) {
        int row = 2 * span / size + 1;
        while (phase == 0 && !work.spent()) {
            for (int dx = -span; dx <= span; dx += size) {
                int j = ringOf(x0 + dx, z0 + rowDz);
                if (j >= 0) ringCount[j]++;
            }
            work.work(1 + (row >> 4));
            if ((rowDz += size) > span) {
                ringX = new int[rings][];
                ringZ = new int[rings][];
                for (int j = 0; j < rings; j++) {
                    ringX[j] = new int[ringCount[j]];
                    ringZ[j] = new int[ringCount[j]];
                    ringAreaM2[j] = ringCount[j] * grid.areaTopM2();
                }
                Arrays.fill(ringCount, 0);
                rowDz = -span;
                phase = 1;
            }
        }
        while (phase == 1 && !work.spent()) {
            for (int dx = -span; dx <= span; dx += size) {
                int j = ringOf(x0 + dx, z0 + rowDz);
                if (j < 0) continue;
                ringX[j][ringCount[j]] = x0 + dx;
                ringZ[j][ringCount[j]++] = z0 + rowDz;
            }
            work.work(1 + (row >> 4));
            if ((rowDz += size) > span) {
                ringCount = null;
                phase = restored ? 5 : 2;
            }
        }
        if (phase == 2 && !work.spent()) {
            int n = layers * rings;
            sumT = new double[n];
            sumM = new double[n];
            sumSilica = new double[n];
            sumWater = new double[n];
            sumCo2 = new double[n];
            sumS = new double[n];
            sumMelted = new double[n];
            seenT = new int[n];
            magmaLaw = new int[n];
            kindVotes = new int[n];
            voted = new BlockKind[n];
            temps = new double[grid.cellsPerSection()];
            double reach = rings * width / domain.scale.horizontalMetresPerBlock() + 16;
            heatList = new ArrayList<>();
            heat.sectionsNear(x0, z0, reach, sec -> {
                if (sec.domain != domain) return;
                int sy = Keys.sectionY(sec.key) << 4;
                if (sy + 15 < bottomY || sy > bottomY + layers - 1) return;
                heatList.add(sec);
            });
            magmaList = new ArrayList<>();
            for (MagmaCells.Section sec : p.world.cells.sections()) {
                if (sec.domain != domain) continue;
                int sx = Keys.sectionX(sec.key) << 4, sy = Keys.sectionY(sec.key) << 4, sz = Keys.sectionZ(sec.key) << 4;
                if (sy + 15 < bottomY || sy > bottomY + layers - 1) continue;
                // a section wholly outside the square of the rings holds nothing of the column
                if (sx + 16 <= x0 - span || sx > x0 + span || sz + 16 <= z0 - span || sz > z0 + span) continue;
                magmaList.add(sec);
            }
            work.work(1 + ((heatList.size() + magmaList.size()) >> 4));
            cursor = 0;
            phase = 3;
        }
        while (phase == 3 && !work.spent()) {
            if (cursor >= heatList.size()) {
                heatList = null;
                cursor = 0;
                phase = 4;
                break;
            }
            me.alex4386.typhon.core.heat.HeatSection sec = heatList.get(cursor);
            heatList.set(cursor++, null);
            // a section the field freed or read again since the list was taken is read as the field holds it now, or not at all
            if (heat.heldSection(sec.key) == sec) readHeat(sec);
            work.work(1 + (grid.cellsPerSection() >> 6));
        }
        while (phase == 4 && !work.spent()) {
            if (cursor >= magmaList.size()) {
                // the averages a layer at a time within the budget; the list goes once they are all done
                if (finishRead(work)) magmaList = null;
                break;
            }
            MagmaCells.Section sec = magmaList.get(cursor);
            magmaList.set(cursor++, null);
            if (p.world.cells.section(sec.key) == sec) readMagma(sec);
            work.work(1 + (sec.m.length >> 6));
        }
        return phase == 5;
    }

    private void readHeat(me.alex4386.typhon.core.heat.HeatSection sec) {
        int sx = Keys.sectionX(sec.key) << 4, sy = Keys.sectionY(sec.key) << 4, sz = Keys.sectionZ(sec.key) << 4;
        heat.temperatures(sec, temps);
        byte[] mats = heat.materials(sec);
        int side = grid.side;
        for (int c = 0; c < grid.layer; c++) {
            int x = sx + (c % side) * size, z = sz + (c / side) * size, j = ringOf(x, z);
            if (j < 0) continue;
            for (int yy = 0; yy < 16; yy++) {
                int i = sy + yy - bottomY;
                if (i < 0 || i >= layers) continue;
                int cell = yy * grid.layer + c, k = at(i, j);
                sumT[k] += temps[cell];
                seenT[k]++;
                BlockKind kind = KINDS[mats[cell]];
                if (RockTable.isVoid(kind)) continue;
                if (voted[k] == kind) kindVotes[k]++;
                else if (--kindVotes[k] < 0) {
                    voted[k] = kind;
                    kindVotes[k] = 1;
                }
            }
        }
    }

    private void readMagma(MagmaCells.Section sec) {
        int sx = Keys.sectionX(sec.key) << 4, sy = Keys.sectionY(sec.key) << 4, sz = Keys.sectionZ(sec.key) << 4;
        int side = grid.side;
        for (int cell = 0; cell < sec.m.length; cell++) {
            double mm = sec.m[cell];
            if (!(mm > 0)) continue;
            int c = cell % grid.layer, i = sy + cell / grid.layer - bottomY;
            if (i < 0 || i >= layers) continue;
            int j = ringOf(sx + (c % side) * size, sz + (c / side) * size);
            if (j < 0) continue;
            int k = at(i, j);
            sumM[k] += mm;
            sumSilica[k] += mm * sec.silica[cell];
            sumWater[k] += mm * sec.h2o[cell];
            sumCo2[k] += mm * sec.co2[cell];
            sumS[k] += mm * sec.sulfur[cell];
            sumMelted[k] += sec.melted[cell];
            if (mm >= MagmaCells.MAJORITY) magmaLaw[k]++;
        }
    }

    /** The rings' averages, what the column holds, the bodies' excess and the body's cells: in the call that read the last section. */
    private boolean finishRead(StepBudget work) {
        for (; finishAt < layers; finishAt++) {
            // a layer at least, then while the budget lasts
            if (finishAt > finishFrom && work.spent()) {
                finishFrom = finishAt;
                return false;
            }
            int i = finishAt;
            for (int j = 0; j < rings; j++) {
                int k = at(i, j), cols = ringX[j].length;
                t[k] = cols > 0 ? (sumT[k] + (cols - seenT[k]) * bg[i]) / cols : bg[i];
                m[k] = cols > 0 ? sumM[k] / cols : 0;
                startM3[k] = sumM[k] * grid.volumeM3(bottomY + i);
                silica[k] = sumM[k] > 0 ? sumSilica[k] / sumM[k] : p.site.supply.silicaWt();
                water[k] = sumM[k] > 0 ? sumWater[k] / sumM[k] : p.site.supply.waterWt();
                co2[k] = sumM[k] > 0 ? sumCo2[k] / sumM[k] : 0;
                sulfur[k] = sumM[k] > 0 ? sumS[k] / sumM[k] : 0;
                melted[k] = cols > 0 ? sumMelted[k] / cols : 0;
                law[k] = magmaLaw[k] * 2 > cols ? MagmaCells.law(silica[k]) : voted[k] != null && seenT[k] * 2 > cols ? voted[k] : rock[i];
            }
            // what the column holds over its background, summed in columnJ's order as the layers are done
            for (int j = 0; j < rings; j++) {
                int k = at(i, j);
                finishJ += (heat.enthalpyJPerM3(law[k], t[k]) - heat.enthalpyJPerM3(law[k], bg[i])) * cellM3(i, j);
            }
            work.work(1 + rings);
        }
        sumT = sumM = sumSilica = sumWater = sumCo2 = sumS = sumMelted = temps = null;
        seenT = magmaLaw = kindVotes = null;
        voted = null;
        startJ = finishJ;
        ageAtStartS = p.ageS;
        for (Reservoir r : p.world.finder.reservoirs) {
            if (r.ownerUid != p.uid || r.cells() == 0 || r.excessM3 == 0) continue;
            // what the bodies stored elastically moves into the lumped body
            bodyExcessM3 += r.excessM3;
            if (!take) continue;
            excessFrom.add(r);
            excessTaken.add(r.excessM3);
            r.excessM3 = 0;
            r.changed();
        }
        membership();
        phase = 5;
        return true;
    }

    /** Where the averages of {@link #finishRead} go on, where they began in this call, and the column's enthalpy so far. */
    private int finishAt, finishFrom;
    private double finishJ;

    /**
     * What the column holds over its background (J), by each cell's law. Its change over the sprint is
     * what came in less what went out: {@code deliveredJ - takenJ + bottomInJ - lostJ + materialJ}.
     */
    double columnJ() {
        double sum = 0;
        for (int i = 0; i < layers; i++) {
            for (int j = 0; j < rings; j++) {
                int k = at(i, j);
                sum += (heat.enthalpyJPerM3(law[k], t[k]) - heat.enthalpyJPerM3(law[k], bg[i])) * cellM3(i, j);
            }
        }
        return sum;
    }

    /** A cell of the column takes another law at the temperature it has: what it holds changes, booked as {@link #materialJ}. */
    private void relaw(int i, int j, BlockKind kind) {
        int k = at(i, j);
        if (law[k] == kind) return;
        double before = heat.enthalpyJPerM3(law[k], t[k]) - heat.enthalpyJPerM3(law[k], bg[i]);
        law[k] = kind;
        materialJ += (heat.enthalpyJPerM3(kind, t[k]) - heat.enthalpyJPerM3(kind, bg[i]) - before) * cellM3(i, j);
    }

    private final ArrayList<Reservoir> excessFrom = new ArrayList<>();
    private final it.unimi.dsi.fastutil.doubles.DoubleArrayList excessTaken = new it.unimi.dsi.fastutil.doubles.DoubleArrayList();

    /** The excess this sprint took from a body at its start (m³), while that body is still one of the world's; 0 for any other. */
    double taken(Reservoir r) {
        if (!live(r)) return 0;
        double sum = 0;
        for (int i = 0; i < excessFrom.size(); i++) if (excessFrom.get(i) == r) sum += excessTaken.getDouble(i);
        return sum;
    }

    /**
     * The excess this sprint took from bodies that are no longer the world's (m³): the heat field
     * goes on while the sprint runs, and a body can merge into another or freeze away, its object
     * dropped. That volume has no body to go back to.
     */
    double takenFromGone() {
        double sum = 0;
        for (int i = 0; i < excessFrom.size(); i++) if (!live(excessFrom.get(i))) sum += excessTaken.getDouble(i);
        return sum;
    }

    /** The first body that gave excess and is gone, or null: its magma and roof stand for {@link #takenFromGone}. */
    Reservoir firstGone() {
        for (Reservoir r : excessFrom) if (!live(r)) return r;
        return null;
    }

    private boolean live(Reservoir r) {
        for (Reservoir o : p.world.finder.reservoirs) if (o == r) return true;
        return false;
    }

    /**
     * A sprint stopped before its write-back: the bodies get back the excess the column took from
     * them; nothing else was changed. The excess of a body that is gone goes to the plumbing's own
     * ({@code Plumbing.coarseExcessM3}), which places it in this volcano's largest body or, where there
     * is none, at the site column at that body's roof.
     */
    void restore() {
        for (int i = 0; i < excessFrom.size(); i++) {
            Reservoir r = excessFrom.get(i);
            double v = excessTaken.getDouble(i);
            if (live(r)) {
                r.excessM3 += v;
                r.changed();
            } else {
                p.orphanCoarseExcess(v, r.magma, r.topM());
            }
        }
        excessFrom.clear();
        excessTaken.clear();
    }

    /** The ring of a cell column (its corner block), or -1 outside the column. */
    private int ringOf(int x, int z) {
        double r = Math.hypot(x - x0, z - z0) * domain.scale.horizontalMetresPerBlock();
        int j = (int) Math.floor(r / width);
        return j < rings ? j : -1;
    }

    private int at(int layer, int ring) {
        return layer * rings + ring;
    }

    private double cellM3(int i, int j) {
        return perArea[i] * ringAreaM2[j];
    }

    // ---- running ----

    /**
     * Runs events and column steps until the sprint is done or the budget is spent.
     *
     * @return whether the model has finished (the write-back is next)
     */
    boolean run(StepBudget work) {
        if (phase != 5 && !prepare(work)) return false;
        while (!finished && !work.spent()) {
            // an eruption under way is finished first: the sprint waits for it
            if (!finishEruption(work)) break;
            if (finished) break;
            double left = targetS - doneS;
            if (!(left > targetS * 1e-12)) {
                finished = true;
                if (stall != null) freezeStall(); // still molten at the end: written back as the magma of its blade, which the cells freeze
                break;
            }
            // the clock jumps to the next rupture of the source, to a stalled dike going on, or to the end
            boolean supplied = sourceHot && !blocked && !connected;
            double toRupture = supplied ? Math.max(0, (sourceCapacity * sourceLimitPa - sourceStoredM3) / supplyM3PerS) : Double.POSITIVE_INFINITY;
            double toStall = stall != null ? Math.max(0, stall.atS - doneS) : Double.POSITIVE_INFINITY;
            if (!advance(Math.min(left, Math.min(toRupture, toStall)), work)) break; // the budget ran out inside the stretch; the rest comes next step
            if (finished) break;
            if (stall != null && doneS >= stall.atS - 1e-9 * Math.max(1, stall.atS)) {
                if (sourceHot && !blocked && !connected) resume();
                else freezeStall();
            } else if (supplied && sourceStoredM3 >= sourceCapacity * sourceLimitPa * (1 - 1e-9)) {
                pulse(true);
            }
        }
        return finished;
    }

    /**
     * Steps the column through a stretch without a rupture of the source: conduction, the phases of
     * the magma, the supply, the body's creep and its own ruptures.
     *
     * @return whether the whole stretch was done
     */
    private boolean advance(double dtS, StepBudget work) {
        if (stretchLeftS != stretchLeftS) stretchLeftS = dtS;
        while (stretchLeftS > 0 && !finished) {
            if (work.spent()) return false;
            double step = Math.min(stretchLeftS, stableS());
            conduct(step);
            phases();
            membership();
            creep(step);
            if (sourceHot && !blocked) {
                budget.add(MagmaBudget.SUPPLIED, supplyM3PerS * step, p.site.supply);
                if (connected && body.volumeM3 > 0 && t[at(0, 0)] > PhaseModel.solidusC(p.site.supply.silicaWt(), p.site.supply.waterWt())) {
                    bodyIn(supplyM3PerS * step, p.site.supply);
                    deliveredM3 += supplyM3PerS * step;
                } else {
                    sourceStoredM3 += supplyM3PerS * step;
                    if (connected) {
                        // the connection froze: the source fills again, and its next rupture is due
                        connected = false;
                        stretchLeftS -= step;
                        doneS += step;
                        stretchLeftS = Double.NaN;
                        return true;
                    }
                }
            }
            stretchLeftS -= step;
            doneS += step;
            work.work(Math.max(1, (activeTop + 1) * rings / 8));
            // a body at its limit sends a dike now
            if (body.volumeM3 > 0 && bodyPressurePa() >= body.ruptureLimitPa) {
                pulse(false);
                if (!finishEruption(work)) return false; // the rest of the eruption, and of the stretch, comes next step
            }
        }
        stretchLeftS = Double.NaN;
        return true;
    }

    // ---- heat ----

    /** The highest layer stepped: two above the highest that departs from its background or holds magma. */
    private void findActive() {
        int top = 0;
        for (int i = layers - 1; i >= 0 && top == 0; i--) {
            for (int j = 0; j < rings; j++) {
                int k = at(i, j);
                if (Math.abs(t[k] - bg[i]) > RELAXED_K || m[k] > 0 || pluton[k] > 0) {
                    top = i;
                    break;
                }
            }
        }
        activeTop = Math.min(layers - 1, top + 2);
    }

    private double heatCapacity(BlockKind kind) {
        return heat.enthalpyJPerM3(kind, 1) - heat.enthalpyJPerM3(kind, 0);
    }

    /** The explicit stability limit of the stepped layers (s). */
    private double stableS() {
        findActive();
        double limit = Double.POSITIVE_INFINITY;
        for (int i = 0; i <= activeTop; i++) {
            for (int j = 0; j < rings; j++) {
                BlockKind kind = law[at(i, j)];
                double kappa = RockTable.conductivity(kind) / heatCapacity(kind);
                limit = Math.min(limit, STABILITY / (2 * kappa * (1 / (width * width) + 1 / (dy[i] * dy[i]))));
            }
        }
        return limit;
    }

    private double[] conducted;

    /** Explicit conduction over the stepped layers: vertical and radial faces, the source's hot base, the analytic side loss. */
    private void conduct(double dtS) {
        int top = activeTop + 1;
        // the heat each cell takes this step: one array kept for every step, not a new one each time
        if (conducted == null || conducted.length < top * rings) conducted = new double[layers * rings];
        double[] q = conducted;
        java.util.Arrays.fill(q, 0, top * rings, 0);
        for (int i = 0; i < top; i++) {
            for (int j = 0; j < rings; j++) {
                int k = at(i, j);
                double kc = RockTable.conductivity(law[k]), theta = t[k] - bg[i];
                if (i + 1 < layers) {
                    int u = at(i + 1, j);
                    double g = ringAreaM2[j] / (dy[i] / (2 * kc) + dy[i + 1] / (2 * RockTable.conductivity(law[u])));
                    double f = g * (theta - (t[u] - bg[i + 1])) * dtS;
                    q[k] -= f;
                    if (i + 1 < top) q[u] += f;
                    else lostJ += f; // into a relaxed layer, which stays at its background: the heat goes on into the far field
                }
                double face = 2 * Math.PI * ringOuterM[j] * dy[i];
                if (j + 1 < rings) {
                    int o = at(i, j + 1);
                    double g = face / (width / (2 * kc) + width / (2 * RockTable.conductivity(law[o])));
                    double f = g * (theta - (t[o] - bg[i])) * dtS;
                    q[k] -= f;
                    q[o] += f;
                } else {
                    // past the outer ring: a cylinder of the column's radius in an infinite medium (Carslaw & Jaeger 1959, §13.5)
                    double a = ringOuterM[j], tau = RockTable.conductivity(law[k]) / heatCapacity(law[k]) * (doneS + dtS) / (a * a);
                    double f = face * kc * theta / a * CylinderConduction.flux(tau) * dtS;
                    q[k] -= f;
                    lostJ += f;
                }
                if (i == 0) {
                    // the base: held at the supply's temperature over the source (the heat field's bottom), at the background elsewhere
                    boolean over = sourceHot && ringCentreM[j] <= sourceRadiusM;
                    double f = ringAreaM2[j] * 2 * kc / dy[0] * ((over ? supplyC : bg[0]) - t[k]) * dtS;
                    q[k] += f;
                    if (over) bottomInJ += f;
                    else lostJ -= f;
                }
            }
        }
        for (int i = 0; i < top; i++) {
            for (int j = 0; j < rings; j++) {
                int k = at(i, j);
                if (q[k] != 0) t[k] = heat.temperatureOf(law[k], heat.enthalpyJPerM3(law[k], t[k]) + q[k] / cellM3(i, j));
            }
        }
    }

    /**
     * Rock melts into the magma and magma freezes, by the rules of the cells ({@code PlumbingWorld.evolve}).
     * Frozen magma that melts again is the magma it was: only the country rock's share is assimilated.
     */
    private void phases() {
        for (int i = 0; i <= activeTop; i++) {
            for (int j = 0; j < rings; j++) {
                int k = at(i, j);
                if (m[k] < MagmaCells.MAJORITY && t[k] > heat.rockSolidusC(law[k].ordinal())) {
                    int kind = law[k].ordinal();
                    double rockSilica = heat.silicaWt(kind), rockWater = heat.waterWt(kind);
                    double melt = PhaseModel.meltFraction(t[k], rockSilica, rockWater);
                    if (melt > melted[k]) {
                        double add = PlumbingWorld.assimilated(m[k], melted[k], melt), now = m[k] + add;
                        double fromPluton = m[k] < 1 ? Math.min(pluton[k], add * pluton[k] / (1 - m[k])) : 0, country = add - fromPluton;
                        double rockS = Segregation.crustSulfurWt(rockSilica);
                        // the frozen magma keeps the composition it froze with
                        silica[k] = (silica[k] * (m[k] + fromPluton) + rockSilica * country) / now;
                        water[k] = (water[k] * (m[k] + fromPluton) + rockWater * country) / now;
                        co2[k] = co2[k] * (m[k] + fromPluton) / now;
                        sulfur[k] = (sulfur[k] * (m[k] + fromPluton) + rockS * country) / now;
                        pluton[k] -= fromPluton;
                        melted[k] = melt;
                        if (country > 0) budget.add(MagmaBudget.ASSIMILATED, country * cellM3(i, j), new Magma(rockSilica, t[k], rockWater, 0, rockS, 0));
                        m[k] = Math.min(1, now);
                        if (m[k] >= MagmaCells.MAJORITY) relaw(i, j, MagmaCells.law(silica[k]));
                    }
                }
                if (m[k] > 0 && t[k] < PhaseModel.solidusC(silica[k], water[k])) {
                    // frozen through: rock of its kind, written back as magma under its solidus, which the cells freeze
                    pluton[k] = Math.min(1, pluton[k] + m[k]);
                    m[k] = 0;
                    melted[k] = 0;
                }
            }
        }
    }

    /** Which cells are the body: magma of the majority under lock-up, with the cells' hysteresis. Sets the lumped body from them. */
    private void membership() {
        // the excess is held at the body's enthalpy: when the body changes, the excess gives the difference to its cells (or takes it)
        double excessJ = bodyExcessM3 != 0 && body.volumeM3 > 0 ? bodyExcessM3 * budget.law.applyAsDouble(body.magma) : Double.NaN;
        double v = 0, h = 0, s = 0, w = 0, c = 0, su = 0, topArea = 0, cellsJ = 0, minC = Double.POSITIVE_INFINITY, maxC = Double.NEGATIVE_INFINITY;
        int topLayer = -1, bottomLayer = -1;
        int last = Math.min(Math.max(activeTop, 0), layers - 1);
        Arrays.fill(lawVolume, 0);
        for (int i = 0; i <= last; i++) {
            for (int j = 0; j < rings; j++) {
                int k = at(i, j);
                if (m[k] < MagmaCells.MAJORITY) {
                    member[k] = false;
                    continue;
                }
                double crystals = 1 - PhaseModel.meltFraction(t[k], silica[k], water[k]);
                member[k] = member[k] ? crystals < lockUp : crystals <= lockUp - MagmaCells.HYSTERESIS;
                if (!member[k]) continue;
                double vol = m[k] * cellM3(i, j);
                v += vol;
                h += vol * t[k];
                s += vol * silica[k];
                w += vol * water[k];
                c += vol * co2[k];
                su += vol * sulfur[k];
                cellsJ += heat.enthalpyJPerM3(law[k], t[k]) * cellM3(i, j);
                lawVolume[law[k].ordinal()] += cellM3(i, j);
                minC = Math.min(minC, t[k]);
                maxC = Math.max(maxC, t[k]);
                if (bottomLayer < 0) bottomLayer = i;
                if (i > topLayer) {
                    topLayer = i;
                    topArea = 0;
                }
                if (i == topLayer) topArea += ringAreaM2[j];
            }
        }
        body.volumeM3 = v;
        if (v > 0) {
            double tc = h / v, sil = s / v, wat = w / v;
            body.magma = new Magma(sil, tc, wat, c / v, su / v, 1 - PhaseModel.meltFraction(tc, sil, wat), p.site.supply.metals());
            // a convecting interior is one pool, as the cells' bodies are ({@code ReservoirFinder.refresh}): its cells take the
            // temperature at which they hold what they hold now, each by its own law, and the pool's composition
            double meanC = poolC(cellsJ, minC, maxC);
            Magma pool = new Magma(sil, meanC, wat, c / v, su / v, 1 - PhaseModel.meltFraction(meanC, sil, wat), p.site.supply.metals());
            double height = centreM[topLayer] + dy[topLayer] / 2 - (centreM[bottomLayer] - dy[bottomLayer] / 2);
            if (ReservoirFinder.convects(pool, maxC - minC, height, lockUp)) {
                mix(meanC, cellsJ, last, pool);
                body.magma = pool;
            }
            body.topM = centreM[topLayer] + dy[topLayer] / 2;
            body.centreM = body.topM - v / Math.max(1, topArea) / 2;
            body.lithostaticPa = crust.pressurePa(body.centreM);
            body.ruptureLimitPa = 2 * crust.intactTensileStrengthPa(body.topM);
            body.crustDensityKgPerM3 = crust.meanDensity(body.topM, crust.surfaceM());
            bodyBreadthM = 2 * Math.sqrt(topArea / Math.PI);
            lastBodyMagma = body.magma;
            lastBodyTop = topLayer;
            if (excessJ == excessJ) heatBody(excessJ - bodyExcessM3 * budget.law.applyAsDouble(body.magma));
        } else if (bodyExcessM3 != 0 && lastBodyTop >= 0) {
            // the body froze: what it stored elastically stays where its roof was ({@code PlumbingWorld} does so for an orphaned excess)
            double excess = bodyExcessM3;
            bodyExcessM3 = 0;
            if (excess > 0) deposit(excess, lastBodyMagma, lastBodyTop, lastBodyTop, bodyBreadthM / 2, false);
            else budget.add(MagmaBudget.BREACHED, excess, lastBodyMagma);
        }
        body.excessM3 = bodyExcessM3;
        body.changed();
    }

    /** Volume of the body's cells by their law (m³), summed by {@link #membership}; and a temperature per law, for {@link #mix}. */
    private final double[] lawVolume = new double[KINDS.length], lawC = new double[KINDS.length];

    /** The temperature at which the body's cells, each by its own law, hold {@code cellsJ} (whole cells, as the cells' pools are summed). */
    private double poolC(double cellsJ, double minC, double maxC) {
        if (!(maxC > minC)) return minC;
        double lo = minC, hi = maxC;
        for (int it = 0; it < 60 && hi - lo > 1e-6; it++) {
            double mid = 0.5 * (lo + hi), sum = 0;
            for (int kind = 0; kind < KINDS.length; kind++) if (lawVolume[kind] > 0) sum += lawVolume[kind] * heat.enthalpyJPerM3(KINDS[kind], mid);
            if (sum < cellsJ) lo = mid;
            else hi = mid;
        }
        return 0.5 * (lo + hi);
    }

    /**
     * Mixes the body's cells to the pool: each takes what a cell of its law holds at the pool's
     * temperature, less the same share per m³ of what the bisection left over, so that the cells hold
     * {@code cellsJ} as before and mixing makes no heat; then the pool's composition and the law it gives.
     */
    private void mix(double meanC, double cellsJ, int last, Magma pool) {
        double held = 0, volume = 0;
        for (int kind = 0; kind < KINDS.length; kind++) {
            if (!(lawVolume[kind] > 0)) continue;
            held += lawVolume[kind] * heat.enthalpyJPerM3(KINDS[kind], meanC);
            volume += lawVolume[kind];
        }
        double off = (held - cellsJ) / volume;
        for (int kind = 0; kind < KINDS.length; kind++) {
            if (lawVolume[kind] > 0) lawC[kind] = heat.temperatureOf(KINDS[kind], heat.enthalpyJPerM3(KINDS[kind], meanC) - off);
        }
        BlockKind kind = MagmaCells.law(pool.silicaWt());
        for (int i = 0; i <= last; i++) {
            for (int j = 0; j < rings; j++) {
                int k = at(i, j);
                if (!member[k]) continue;
                t[k] = lawC[law[k].ordinal()];
                silica[k] = pool.silicaWt();
                water[k] = pool.waterWt();
                co2[k] = pool.co2Wt();
                sulfur[k] = pool.sulfurWt();
                relaw(i, j, kind);
            }
        }
    }

    private double bodyPressurePa() {
        body.excessM3 = bodyExcessM3;
        body.changed();
        return body.overpressurePa();
    }

    /** The wall creeps: what the body stores elastically makes room for itself in its roof ({@code Plumbing.kinetics}). */
    private void creep(double dtS) {
        if (!(body.volumeM3 > 0 && bodyExcessM3 > 0)) return;
        double pa = bodyPressurePa();
        if (!(pa > 0)) return;
        int roof = Math.min(layers - 1, lastBodyTop + 1);
        double wallK = t[at(roof, 0)] + 273.15;
        double viscosity = Plumbing.WALL_VISCOSITY_PA_S * Math.exp(Plumbing.WALL_ACTIVATION / Magma.GAS_CONSTANT * (1 / wallK - 1 / Plumbing.WALL_REFERENCE_K));
        double moved = bodyExcessM3 * -Math.expm1(-dtS * pa / viscosity);
        if (!(moved > 0)) return;
        bodyExcessM3 -= moved;
        deposit(moved, body.magma, roof, roof, bodyBreadthM / 2, false);
    }

    private int layerAt(double elevationM) {
        return (int) Math.clamp(Math.floor(domain.scale.yAtElevation(elevationM)) - bottomY, 0, layers - 1);
    }

    /**
     * Puts magma into the column over the layers from {@code fromLayer} to {@code toLayer} and the rings
     * inside {@code radiusM}: by the rings' area for a sill or a roof, by the length of the blade in
     * each ring for a dike through the axis. What does not fit in a cell goes into the cells above.
     */
    void deposit(double volumeM3, Magma magma, int fromLayer, int toLayer, double radiusM, boolean blade) {
        if (!(volumeM3 > 0)) return;
        int last = 0;
        while (last + 1 < rings && ringOuterM[last] < radiusM) last++;
        double[] weight = new double[last + 1];
        double sum = 0;
        for (int j = 0; j <= last; j++) {
            double inner = j * width, outer = ringOuterM[j];
            weight[j] = blade ? Math.min(outer, radiusM) - Math.min(inner, radiusM) : ringAreaM2[j];
            if (!(weight[j] > 0)) weight[j] = j == 0 ? 1e-9 : 0;
            sum += weight[j];
        }
        double heights = 0;
        for (int i = fromLayer; i <= toLayer; i++) heights += dy[i];
        double left = 0;
        for (int i = fromLayer; i <= toLayer; i++) {
            for (int j = 0; j <= last; j++) left += put(i, j, volumeM3 * dy[i] / heights * weight[j] / sum, magma);
        }
        // what found no room rises through the cells above, layer by layer
        for (int i = toLayer + 1; left > 0 && i < layers; i++) {
            double room = 0;
            for (int j = 0; j <= last; j++) room += Math.max(0, 1 - m[at(i, j)] - pluton[at(i, j)]) * cellM3(i, j);
            if (!(room > 0)) continue;
            double moved = Math.min(left, room), rest = 0;
            for (int j = 0; j <= last; j++) rest += put(i, j, moved * Math.max(0, 1 - m[at(i, j)] - pluton[at(i, j)]) * cellM3(i, j) / room, magma);
            left -= moved - rest;
        }
        if (left > 0) budget.add(MagmaBudget.BREACHED, left, magma);
        findActive();
    }

    /**
     * Magma into one cell: it fills what the cell has free, mixes by volume, and the cell receives the
     * magma's enthalpy above what the cell holds at its temperature, by the magma's law; the rock it
     * pushed aside is booked as displaced (as {@code MagmaCells.intrude} does).
     *
     * @return the volume that found no room
     */
    private double put(int i, int j, double v, Magma magma) {
        if (!(v > 0)) return 0;
        int k = at(i, j);
        double cell = cellM3(i, j), in = Math.min(v, Math.max(0, 1 - m[k] - pluton[k]) * cell);
        if (!(in > 0)) return v;
        double was = m[k] * cell, now = was + in;
        silica[k] = (silica[k] * was + magma.silicaWt() * in) / now;
        water[k] = (water[k] * was + magma.waterWt() * in) / now;
        co2[k] = (co2[k] * was + magma.co2Wt() * in) / now;
        sulfur[k] = (sulfur[k] * was + magma.sulfurWt() * in) / now;
        BlockKind magmaLaw = MagmaCells.law(magma.silicaWt());
        double hCell = heat.enthalpyJPerM3(magmaLaw, t[k]), joules = in * (heat.enthalpyJPerM3(magmaLaw, magma.temperatureC()) - hCell);
        m[k] = Math.min(1, now / cell);
        if (m[k] >= MagmaCells.MAJORITY) relaw(i, j, MagmaCells.law(silica[k]));
        t[k] = heat.temperatureOf(law[k], heat.enthalpyJPerM3(law[k], t[k]) + joules / cell);
        deliveredJ += joules;
        budget.energy(MagmaBudget.DISPLACED, in * hCell);
        return v - in;
    }

    // ---- pulses ----

    /**
     * A body at its rupture limit sends a dike, walked up the column a cell layer at a time as
     * {@code Plumbing.stepDike} runs one with its feed attached: it stops by toughness, at its level of
     * neutral buoyancy or by freezing, joins the molten body, or reaches the surface. A vertical blade
     * in the regional strike (flagged: the coarse model does not ask the stress field for a plane).
     */
    private void pulse(boolean source) {
        if (pulses++ == 0) firstPulseS = doneS;
        if (source && stall != null) freezeStall(); // one stalled dike at a time: the older one freezes where it stands
        Magma magma = source ? p.site.supply : body.magma;
        double baseM = source ? domain.scale.elevationM(bottomY) : body.topM, surface = crust.surfaceM();
        double breadth = Math.max(grid.dxM(), Math.min(source ? 2 * sourceRadiusM : Math.max(bodyBreadthM, grid.dxM()), surface - baseM));
        Walk w = walk(source, magma, baseM, baseM, breadth);
        take(source, w.volume);
        if (!(w.volume > 0) && w.arrest != Dike.Arrest.SURFACE) {
            // nothing could leave: the feed stays at its limit, and the supply cannot enter a source that cannot drain
            if (source) blocked = true;
            return;
        }
        stopped(source, magma, baseM, w.tipM, breadth, w.volume, w.opening, w.arrest);
    }

    /** Where a walk up the column stopped, the volume it took from its feed (m³), its last opening (m), and why. */
    private record Walk(double tipM, double volume, double opening, Dike.Arrest arrest) {}

    /** Walks a dike's tip from {@code tipM} up the column, fed by its body as it stands now. */
    private Walk walk(boolean source, Magma magma, double baseM, double tipM, double breadth) {
        double surface = crust.surfaceM();
        double feedPa = source ? sourceStoredM3 / sourceCapacity : bodyPressurePa();
        double capacity = source ? sourceCapacity : body.capacityM3PerPa();
        double volume = 0, opening = 0;
        Dike.Arrest arrest;
        double eta = magma.viscosity(magma.waterWt()), rho = magma.density(), solidus = PhaseModel.solidusC(magma.silicaWt(), magma.waterWt());
        while (true) {
            if (tipM >= surface - 1e-6) {
                arrest = Dike.Arrest.SURFACE;
                break;
            }
            double height = tipM - baseM, feed = Math.max(0, feedPa - volume / capacity);
            double tip = height > 0 ? DikeMechanics.tipOverpressurePa(crust, magma, baseM, tipM, breadth, feed, true, toughness) : feed;
            double head = height > 0 ? DikeMechanics.headLengthM(crust, magma, tipM, height, breadth, toughness) : 1;
            if (DikeMechanics.stressIntensity(tip, breadth) < toughness) {
                arrest = height > 0 && DikeMechanics.buoyancyPa(crust, magma, tipM - head, tipM) <= 0 ? Dike.Arrest.NEUTRAL : Dike.Arrest.TOUGHNESS;
                break;
            }
            double w = DikeMechanics.openingM(tip, Math.min(breadth, Math.max(height, DikeMechanics.MIN_HEAD_M)), mu, nu);
            double v = DikeMechanics.speedMPerS(w, tip / Math.max(height, DikeMechanics.MIN_HEAD_M), eta, rho);
            int layer = layerAt(tipM);
            double freezeS = DikeMechanics.solidificationS(w, ConduitState.KAPPA, MagmaBudget.MAGMA_SPECIFIC_HEAT, solidus, t[at(layer, 0)]);
            if (!(v > 0) || v * freezeS < Math.max(head, DikeMechanics.MIN_HEAD_M)) {
                arrest = Dike.Arrest.FROZE;
                break;
            }
            double dh = Math.min(domain.scale.elevationM(bottomY + layer + 1), surface) - tipM;
            if (!(dh > 0)) dh = Math.min(dy[layer], surface - tipM);
            double need = w * breadth * dh, got = Math.min(need, feed * capacity);
            if (!(got > need * 1e-6)) {
                arrest = Dike.Arrest.TOUGHNESS;
                break;
            }
            volume += got;
            tipM += dh * got / need;
            opening = w;
            // a tip that enters a cell of the molten body joins it (the cell the tip is in, as Plumbing.stepDike asks)
            if (source && member[at(layerAt(tipM), 0)]) {
                arrest = Dike.Arrest.MERGED;
                break;
            }
        }
        return new Walk(tipM, volume, opening, arrest);
    }

    /** What a dike does where its walk stopped: erupt, join the body, or settle (a sill, a frozen blade, or a stall). */
    private void stopped(boolean source, Magma magma, double baseM, double tipM, double breadth, double volume, double opening, Dike.Arrest arrest) {
        int base = layerAt(baseM + 1e-6), tipLayer = Math.max(base, layerAt(tipM - 1e-6));
        switch (arrest) {
            case SURFACE -> erupt(source, magma, volume, opening, breadth, baseM, base, tipLayer);
            case MERGED -> {
                // the dike stays open to its feed: magma flows until the body's pressure stands against the feed's and the dike's buoyancy
                double more = balance(DikeMechanics.buoyancyPa(crust, magma, baseM, tipM), volume);
                take(true, more);
                bodyIn(volume + more, magma);
                deliveredM3 += volume + more;
                connected = true;
            }
            default -> settle(source, magma, volume, baseM, tipM, breadth, opening, arrest, base, tipLayer);
        }
        if (arrest != Dike.Arrest.SURFACE || through) trace(baseM, tipM);
    }

    /**
     * A dike from the source that stopped without a sill and is still attached waits molten, as
     * {@code Plumbing} keeps a stalled dike and tries it again each step with what its feed holds then:
     * the supply raises the source's pressure until the tip's stress intensity reaches the toughness
     * again, at a feed of K_c / √(π b / 2) less the dike's buoyancy (the attached tip's overpressure is
     * linear in the feed), and until it holds the magma that opens the next cell layer, unless the dike freezes first ({@link DikeMechanics#solidificationS} of its
     * opening against the rock at its tip).
     */
    private static final class Stall {
        final Magma magma;
        final double baseM, tipM, breadth, volume, opening, atS;

        Stall(Magma magma, double baseM, double tipM, double breadth, double volume, double opening, double atS) {
            this.magma = magma;
            this.baseM = baseM;
            this.tipM = tipM;
            this.breadth = breadth;
            this.volume = volume;
            this.opening = opening;
            this.atS = atS;
        }
    }

    /** The stalled dike, or null. */
    private Stall stall;

    /** The model time at which a stalled dike goes on (s), or NaN where it freezes before the supply can push it. */
    private double resumeAtS(Magma magma, double baseM, double tipM, double breadth, double opening) {
        if (!(sourceHot && !blocked && !connected && supplyM3PerS > 0 && opening > 0)) return Double.NaN;
        double needPa = toughness / Math.sqrt(Math.PI * breadth / 2) - DikeMechanics.buoyancyPa(crust, magma, baseM, tipM);
        // and the magma to open the next cell layer at the opening it has (a walk takes what the source holds over its lithostatic load)
        int layer = layerAt(tipM);
        double dh = Math.min(domain.scale.elevationM(bottomY + layer + 1), crust.surfaceM()) - tipM;
        if (!(dh > 1e-6)) dh = Math.min(dy[layer], crust.surfaceM() - tipM);
        double needM3 = Math.max(needPa * sourceCapacity, opening * breadth * dh);
        double waitS = Math.max(0, needM3 - sourceStoredM3) / supplyM3PerS;
        double freezeS = DikeMechanics.solidificationS(opening, ConduitState.KAPPA, MagmaBudget.MAGMA_SPECIFIC_HEAT,
                PhaseModel.solidusC(magma.silicaWt(), magma.waterWt()), t[at(layerAt(tipM - 1e-6), 0)]);
        return waitS <= freezeS ? doneS + waitS : Double.NaN;
    }

    /** The stalled dike goes on from where it stood, with what the source holds now. */
    private void resume() {
        Stall s = stall;
        stall = null;
        Walk w = walk(true, s.magma, s.baseM, s.tipM, s.breadth);
        if (!(w.volume > 0) && w.arrest != Dike.Arrest.SURFACE) {
            // the tip stands at its toughness and no more comes: it freezes where it is
            stall = s;
            freezeStall();
            return;
        }
        take(true, w.volume);
        stopped(true, s.magma, s.baseM, w.tipM, s.breadth, s.volume + w.volume, w.volume > 0 ? w.opening : s.opening, w.arrest);
    }

    /** The stalled dike freezes where it stands. */
    private void freezeStall() {
        Stall s = stall;
        stall = null;
        int base = layerAt(s.baseM + 1e-6), tipLayer = Math.max(base, layerAt(s.tipM - 1e-6));
        deposit(s.volume, s.magma, base, tipLayer, s.breadth / 2, true);
    }

    private void trace(double baseM, double tipM) {
        if (!(baseM >= traceBaseM)) traceBaseM = baseM;
        if (!(tipM <= traceTipM)) traceTipM = tipM;
    }

    /** Takes a volume out of a dike's feed (a negative volume gives it back). */
    private void take(boolean source, double v) {
        if (v == 0) return;
        if (source) sourceStoredM3 -= v;
        else bodyExcessM3 -= v;
    }

    /** The volume that flows from the source into the body until the source's pressure and the dike's buoyancy stand against the body's. */
    private double balance(double buoyancyPa, double alreadyM3) {
        double lo = 0, hi = Math.max(0, sourceStoredM3);
        for (int it = 0; it < 60; it++) {
            double mid = 0.5 * (lo + hi);
            body.excessM3 = bodyExcessM3 + alreadyM3 + mid;
            body.changed();
            if ((sourceStoredM3 - mid) / sourceCapacity + buoyancyPa - body.overpressurePa() > 0) lo = mid;
            else hi = mid;
        }
        body.excessM3 = bodyExcessM3;
        body.changed();
        return 0.5 * (lo + hi);
    }

    /**
     * Magma that joins the body: its volume is stored elastically (at the body's temperature), the
     * heat it holds above that goes into the body's cells, and its composition mixes into them ({@code ReservoirFinder.recharge}).
     */
    private void bodyIn(double v, Magma in) {
        if (!(v > 0)) return;
        bodyExcessM3 += v;
        double total = body.volumeM3;
        // the excess is held at the body's enthalpy by the body's law: the cells get the rest
        heatBody(v * (budget.law.applyAsDouble(in) - budget.law.applyAsDouble(body.magma)));
        for (int i = 0; i <= activeTop; i++) {
            for (int j = 0; j < rings; j++) {
                int k = at(i, j);
                if (!member[k]) continue;
                double cell = cellM3(i, j), share = m[k] * cell / total, was = m[k] * cell, add = v * share, now = was + add;
                silica[k] = (silica[k] * was + in.silicaWt() * add) / now;
                water[k] = (water[k] * was + in.waterWt() * add) / now;
                co2[k] = (co2[k] * was + in.co2Wt() * add) / now;
                sulfur[k] = (sulfur[k] * was + in.sulfurWt() * add) / now;
            }
        }
    }

    /** Heat given to the body's cells by their magma volume (J; negative takes it): the plumbing's, as the field's books have it. */
    private void heatBody(double joules) {
        if (joules == 0 || !(body.volumeM3 > 0)) return;
        for (int i = 0; i <= activeTop; i++) {
            for (int j = 0; j < rings; j++) {
                int k = at(i, j);
                if (!member[k]) continue;
                double cell = cellM3(i, j), share = m[k] * cell / body.volumeM3;
                t[k] = heat.temperatureOf(law[k], heat.enthalpyJPerM3(law[k], t[k]) + joules * share / cell);
            }
        }
        deliveredJ += joules;
    }

    /**
     * What stopped a dike decides what it does next ({@code Plumbing.settle}): a sill where the magma's
     * overpressure exceeds the rock's strength by most, fed by its feed until the sill stands against
     * it; else it freezes where it is. A dike that would run sideways at its level of neutral buoyancy
     * freezes where it stands (flagged: the coarse model has no lateral dikes).
     */
    private void settle(boolean source, Magma magma, double volume, double baseM, double tipM, double breadth, double opening, Dike.Arrest arrest,
                        int base, int tipLayer) {
        double feed = Math.max(0, source ? sourceStoredM3 / sourceCapacity : bodyPressurePa());
        double level = tipM, most = feed + DikeMechanics.buoyancyPa(crust, magma, baseM, tipM) - crust.intactTensileStrengthPa(tipM);
        for (int layer = 1; layer < crust.layers(); layer++) {
            double z = crust.layerTopM(layer);
            if (!(z > baseM && z < tipM)) continue;
            double over = feed + DikeMechanics.buoyancyPa(crust, magma, baseM, z) - crust.intactTensileStrengthPa(z + 1e-3);
            if (over > most) {
                most = over;
                level = z;
            }
        }
        if (!(most >= 0)) {
            double at = source && arrest != Dike.Arrest.FROZE ? resumeAtS(magma, baseM, tipM, breadth, opening) : Double.NaN;
            if (at == at) stall = new Stall(magma, baseM, tipM, breadth, volume, opening, at);
            else deposit(volume, magma, base, tipLayer, breadth / 2, true);
            return;
        }
        double depth = Math.max(1, crust.surfaceM() - level), buoyancy = DikeMechanics.buoyancyPa(crust, magma, baseM, level);
        double capacity = source ? sourceCapacity : Math.max(1e-6, body.capacityM3PerPa());
        double lo = 0, hi = Math.max(0, source ? sourceStoredM3 : bodyExcessM3);
        for (int it = 0; it < 60; it++) {
            double mid = 0.5 * (lo + hi);
            if (feed - mid / capacity + buoyancy - sillPressurePa(volume + mid, depth) > 0) lo = mid;
            else hi = mid;
        }
        double more = 0.5 * (lo + hi);
        take(source, more);
        double v = volume + more, radius = Math.max(grid.dxM() / 2, Math.min(closedRadius(v), depth));
        int at = layerAt(level);
        deposit(v, magma, at, at, radius, false);
        deliveredM3 += v;
        sills++;
        lastSillM = level;
    }

    /** Overpressure of a penny sill holding a volume (Pa): its compliance, with the roof's bending once it is as wide as it is deep. */
    private double sillPressurePa(double volumeM3, double depthM) {
        double r = Math.max(grid.dxM() / 2, Math.min(closedRadius(volumeM3), depthM));
        double c = DikeMechanics.sillCompliance(r, mu, nu) + (r >= depthM ? DikeMechanics.roofCompliance(r, depthM, mu, nu) : 0);
        return volumeM3 / c;
    }

    private double closedRadius(double volumeM3) {
        return Math.pow(3 * mu * volumeM3 / (4 * (1 - nu) * toughness * Math.sqrt(Math.PI)), 0.4);
    }

    /**
     * A dike reached the surface. Not through: the sprint ends before the pulse, its feed left at the
     * rupture limit, so the live model sends that dike. Through: the feed's pressure declines through
     * the conduit the dike opened, the pipe of the conductance of the whole fissure as {@code Plumbing.arrive} opens it (no focusing), down to where
     * the conduit can no longer stay open ({@link Decline}); what left is recorded, and the dike freezes
     * in place.
     */
    private void erupt(boolean source, Magma magma, double volume, double opening, double breadth, double baseM, int base, int tipLayer) {
        double surface = crust.surfaceM(), length = Math.max(1, surface - baseM);
        double radius = ConduitState.fissureRadiusM(Math.max(opening, 1e-3), Math.max(1, breadth));
        ConduitInput in = new ConduitInput(length, radius, crust.meanDensity(baseM, surface), p.config);
        // the vent's real surroundings: the water over the site, the aquifer the conduit crosses, the air
        int ventY = (int) Math.floor(domain.scale.yAtElevation(surface)) - 1;
        if (ventAir == null) ventAir = p.airAt(p.site.x, ventY, p.site.z, domain);
        VentEnvironment env = p.environmentAt(p.site.x, ventY, p.site.z, length, radius, ventAir, domain);
        // not through: what it would do, for the forecast, on the feed as it stands (the dike's volume given back)
        if (!through) take(source, -volume);
        double start = source ? sourceStoredM3 / sourceCapacity : bodyPressurePa();
        // the end as the live conduit meets it: a new conduit, as old as its eruption (the freezing speed of the age it has at
        // the end, Decline.followed), its vent crusting as the flow wanes. Its decline is a conduit solve a step, so it is spread
        // over the sprint's steps within their budget (finishEruption); the sprint waits for it. The eruption takes no time in
        // the sprint, so no recharge comes in while it runs (flag)
        double capacity = source ? sourceCapacity : Math.max(1e-6, body.capacityM3PerPa());
        eruption = new Eruption(source, magma, volume, breadth, baseM, base, tipLayer, in, env, ventY, radius, start,
                new Decline.Follow(in, magma, env, start, 0, capacity, 0, 0));
    }

    /** An eruption whose end pressure is being bisected ({@link #erupt}, {@link #finishEruption}). */
    private record Eruption(boolean source, Magma magma, double volume, double breadth, double baseM, int base, int tipLayer, ConduitInput in,
                            VentEnvironment env, int ventY, double radius, double startPa, Decline.Follow search) {}

    /**
     * Work units of one conduit solve, about its cost in microseconds (numerical: a guess, as {@link StepBudget#work} asks; the
     * clock is read after it all the same).
     */
    static final int CONDUIT_SOLVE_UNITS = 40;

    /**
     * Goes on with the eruption under way, if one is: bisects its end pressure until the budget is spent, then takes what left
     * from the feed and records it.
     *
     * @return whether no eruption is left under way
     */
    private boolean finishEruption(StepBudget work) {
        Eruption e = eruption;
        if (e == null) return true;
        while (!e.search().done()) {
            if (work.spent()) return false;
            e.search().step();
            work.work(CONDUIT_SOLVE_UNITS);
        }
        eruption = null;
        boolean source = e.source();
        Magma magma = e.magma();
        Decline.End ended = e.search().end();
        double start = e.startPa(), end = Math.min(start, ended.endless() ? e.search().decline().lowestPa() : ended.endPa());
        if (!through) {
            nextConduit = e.in();
            nextMagma = magma;
            nextStartPa = start;
            nextBaseM = e.baseM();
            nextFromSource = source;
            nextOutput = Conduit.solve(e.in(), magma, start, e.env());
            nextVolumeM3 = source ? Math.max(0, (start - end) * sourceCapacity) : Math.max(0, bodyExcessAt(start) - bodyExcessAt(end));
            finished = true;
            atEruption = true;
            return true;
        }
        double erupted;
        if (source) {
            erupted = Math.max(0, sourceStoredM3 - end * sourceCapacity);
            sourceStoredM3 -= erupted;
        } else {
            double before = bodyExcessM3;
            body.excessM3 = bodyExcessM3;
            body.changed();
            body.settleAt(end);
            bodyExcessM3 = Math.min(before, body.excessM3);
            erupted = before - bodyExcessM3;
        }
        budget.add(MagmaBudget.ERUPTED, erupted, magma);
        if (!source && bodyExcessM3 < 0) {
            // what came out of the body's cells left with the enthalpy those cells held, not the body's mean
            double out = -bodyExcessM3, joules = withdraw(out);
            budget.energy(MagmaBudget.ERUPTED, joules - (out - Math.max(0, -bodyExcessM3)) * budget.law.applyAsDouble(magma));
        }
        record(e.in(), magma, e.env(), start, end, erupted, e.ventY(), e.radius());
        deposit(e.volume(), magma, e.base(), e.tipLayer(), e.breadth() / 2, true);
        work.work(CONDUIT_SOLVE_UNITS * (1 + SPLIT_SAMPLES));
        return true;
    }

    /**
     * Records an eruption of the sprint and what its products are built from (products plan P8). Its product split and
     * duration come from the decline sampled at {@link #SPLIT_SAMPLES} pressures: each sample stands for an equal share
     * of the volume, its products in the shares of its output, over the time that volume takes at its flux. The
     * opening's output (the highest flux) stands for the sizes and speeds of the bombs and the column; the output that
     * collapsed most, for the density currents. The record keeps the solids of the ash and of the collapse: their gas
     * leaves as gas.
     */
    private void record(ConduitInput in, Magma magma, VentEnvironment env, double startPa, double endPa, double erupted, int ventY, double radius) {
        me.alex4386.typhon.core.physics.VentOutput rep = Conduit.solve(in, magma, startPa, env);
        double lava = 0, dome = 0, bomb = 0, hot = 0, burst = 0, ash = 0, ashSolids = 0, pdc = 0, pdcSolids = 0, wet = 0, surfaced = 0, perVolumeS = 0,
                top = rep.plumeHeightM;
        // the output whose collapse stands for the eruption's: of the opening and the samples, the one that collapsed most
        me.alex4386.typhon.core.physics.VentOutput collapse = rep.pdcSolidsKgPerS() > 0 ? rep : null;
        int n = 0;
        for (int k = 0; k < SPLIT_SAMPLES; k++) {
            double pa = endPa + (k + 0.5) / SPLIT_SAMPLES * (startPa - endPa);
            me.alex4386.typhon.core.physics.VentOutput o = startPa > endPa ? Conduit.solve(in, magma, pa, env) : rep;
            double m = o.massRateKgPerS;
            if (!(m > 0)) continue;
            lava += o.lavaKgPerS / m;
            dome += o.domeKgPerS / m;
            bomb += o.bombKgPerS / m;
            hot += o.hotFallKgPerS() / m;
            burst += o.burstKgPerS / m;
            ash += o.ashKgPerS / m;
            ashSolids += o.ashSolidsKgPerS() / m;
            pdc += o.pdcKgPerS / m;
            pdcSolids += o.pdcSolidsKgPerS() / m;
            if (o.pdcSolidsKgPerS() > (collapse == null ? 0 : collapse.pdcSolidsKgPerS())) collapse = o;
            wet += o.wetKgPerS / m;
            surfaced += o.wetSurfacedKgPerS / m;
            double q = o.drainM3PerS > 0 ? o.drainM3PerS : m / magma.density();
            perVolumeS += 1 / q;
            top = Math.max(top, o.plumeHeightM);
            n++;
        }
        if (n == 0) {
            // no sample flowed: the opening's output stands for it all
            double m = Math.max(rep.massRateKgPerS, 1e-30);
            lava = rep.lavaKgPerS / m;
            dome = rep.domeKgPerS / m;
            bomb = rep.bombKgPerS / m;
            hot = rep.hotFallKgPerS() / m;
            burst = rep.burstKgPerS / m;
            ash = rep.ashKgPerS / m;
            ashSolids = rep.ashSolidsKgPerS() / m;
            pdc = rep.pdcKgPerS / m;
            pdcSolids = rep.pdcSolidsKgPerS() / m;
            wet = rep.wetKgPerS / m;
            surfaced = rep.wetSurfacedKgPerS / m;
            perVolumeS = rep.drainM3PerS > 0 ? 1 / rep.drainM3PerS : 0;
            n = 1;
        }
        double sum = lava + dome + bomb + ash + pdc, mass = erupted * magma.density();
        double f = sum > 0 ? mass / sum : 0;
        double durationS = erupted / n * perVolumeS;
        // named as the classifier names a live vent: the fall-back estimated to land hot counts as lava; the record keeps
        // the effused lava and all that was thrown, which the launcher lands (AgedProducts)
        EruptionClassifier.Style style = EruptionClassifier.style(sum, lava + hot, dome, Math.max(0, bomb - hot), burst, ash, pdc, surfaced,
                rep.exitViscosityPaS, top);
        if (style == null) style = EruptionClassifier.style(rep);
        Plumbing.AgedEruption e = new Plumbing.AgedEruption(ageAtStartS + doneS, erupted, style, "main", p.site.x, ventY, p.site.z, magma.silicaWt(),
                (lava + dome) * f, bomb * f, ashSolids * f, pdcSolids * f, wet * f, env.waterDepthM(), top, durationS, true);
        eruptions.add(e);
        double umbrellaM = rep.column != null && rep.column.buoyant() ? rep.column.umbrellaRadiusM(durationS / 2, p.config.umbrellaShape) : 0;
        double[] tephra = e.ashKg() > 0 ? p.world.tephra.summary(p.site.x, p.site.z, magma.silicaWt(), rep, umbrellaM, p.settings) : null;
        double[] collapsed = e.pdcKg() > 0 && collapse != null ? p.world.pdc.summary(collapse, p.config, magma.silicaWt()) : null;
        products.add(AgedProducts.of(e, rep, radius, magma.temperatureC(), magma.density(), tephra, collapsed));
    }

    /** The elastic excess at which the body stands at an overpressure (m³); the body's own excess is left as it was. */
    private double bodyExcessAt(double pa) {
        double before = bodyExcessM3;
        body.excessM3 = bodyExcessM3;
        body.changed();
        body.settleAt(pa);
        double at = body.excessM3;
        body.excessM3 = before;
        body.changed();
        return at;
    }

    /**
     * What an eruption took beyond the elastic store comes out of the top of the body; rock at the background closes in ({@code MagmaCells.remove}).
     *
     * @return the enthalpy the magma that came out held (J)
     */
    private double withdraw(double v) {
        double left = v, joules = 0;
        for (int i = activeTop; i >= 0 && left > 0; i--) {
            for (int j = 0; j < rings && left > 0; j++) {
                int k = at(i, j);
                if (!member[k]) continue;
                double cell = cellM3(i, j), out = Math.min(left, m[k] * cell);
                double hT = heat.enthalpyJPerM3(law[k], t[k]), hBg = heat.enthalpyJPerM3(law[k], bg[i]);
                m[k] -= out / cell;
                t[k] = heat.temperatureOf(law[k], hT - out * (hT - hBg) / cell);
                takenJ += out * (hT - hBg);
                budget.energy(MagmaBudget.REFILLED, out * hBg);
                joules += out * hT;
                left -= out;
            }
        }
        bodyExcessM3 += v - left;
        if (left > 0) budget.add(MagmaBudget.BREACHED, -left, body.magma);
        return joules;
    }

    // ---- write-back ----

    /** The magma of a cell of the column, at its temperature. */
    private Magma magmaAt(int k) {
        return new Magma(silica[k], t[k], water[k], co2[k], sulfur[k], 1 - PhaseModel.meltFraction(t[k], silica[k], water[k]), p.site.supply.metals());
    }

    /**
     * Writes the column into the world, one ring of one layer at a time within the budget: each cell
     * takes the magma its ring holds now (molten, and frozen, which the cells then freeze), added to or
     * taken from what it held in proportion to its room or its magma, the ring's composition, and the
     * ring's temperature by its own material. Layers above the stepped ones are left as they are.
     *
     * @return whether everything is written
     */
    boolean writeBack(StepBudget work) {
        MagmaCells cells = p.world.cells;
        if (writtenTop < 0) {
            findActive();
            writtenTop = activeTop;
        }
        p.world.bookDisplaced = false; // the column's volume is the sprint's
        try {
            while (writeLayer <= writtenTop) {
                if (work.spent()) return false;
                int i = writeLayer, j = writeRing, y = bottomY + i, k = at(i, j), n = ringX[j].length;
                double cellV = grid.volumeM3(y), target = (m[k] + pluton[k]) * cellM3(i, j), change = target - startM3[k];
                Magma magma = target > 0 ? magmaAt(k) : null;
                if (Math.abs(change) > 1e-9 * Math.max(1, target)) {
                    if (magma == null) magma = magmaAt(k);
                    double room = 0;
                    for (int c = 0; c < n; c++) room += change > 0 ? 1 - fraction(cells, ringX[j][c], y, ringZ[j][c]) : fraction(cells, ringX[j][c], y, ringZ[j][c]);
                    double left = Math.abs(change);
                    for (int c = 0; c < n && room > 0; c++) {
                        int x = ringX[j][c], z = ringZ[j][c];
                        double mm = fraction(cells, x, y, z), share = (change > 0 ? 1 - mm : mm) / room * Math.abs(change);
                        if (!(share > 0)) continue;
                        if (change > 0) {
                            double lost = cells.intrude(x, y, z, share, magma, y);
                            writtenJ += (share - lost) * cells.enthalpyJPerM3(magma) - cells.lastDisplacedJ;
                            left -= share - lost;
                        } else {
                            left -= cells.remove(x, y, z, share);
                            writeTakenJ += cells.lastTakenJ;
                        }
                    }
                    if (left > 1e-9 * Math.max(1, target)) budget.add(MagmaBudget.BREACHED, change > 0 ? left : -left, magma);
                }
                for (int c = 0; c < n; c++) {
                    int x = ringX[j][c], z = ringZ[j][c];
                    // the column mixed its ring as a whole: every cell of it holds the ring's magma, whether its volume changed or not
                    // (intrude mixed the added share into what the cell held)
                    if (magma != null && fraction(cells, x, y, z) > 0) cells.composition(x, y, z, magma);
                    // the cell keeps its own material: the cells set a magma law where magma becomes the majority, and freeze it
                    // to rock of its kind; the ring's majority is no cell's material
                    BlockKind kind = heat.material(x, y, z);
                    if (kind == null || RockTable.isVoid(kind)) continue;
                    double now = heat.temperatureC(x, y, z);
                    if (Math.abs(now - t[k]) < 1e-6) continue;
                    double joules = (heat.enthalpyJPerM3(kind, t[k]) - heat.enthalpyJPerM3(kind, now)) * cellV;
                    heat.addJ(x, y, z, joules);
                    writtenJ += joules;
                }
                work.work(n);
                if (++writeRing >= rings) {
                    writeRing = 0;
                    writeLayer++;
                }
            }
        } finally {
            p.world.bookDisplaced = true;
        }
        return true;
    }

    private static double fraction(MagmaCells cells, int x, int y, int z) {
        MagmaCells.Section sec = cells.sectionAt(x, y, z);
        return sec == null ? 0 : sec.m[sec.domain.grid.cell(x, y, z)];
    }
}
