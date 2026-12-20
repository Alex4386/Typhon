package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.engine.Engine;
import me.alex4386.typhon.core.engine.EngineStats;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.engine.WorldService;
import me.alex4386.typhon.core.express.OreTable;
import me.alex4386.typhon.core.field.CellGrid;
import me.alex4386.typhon.core.field.Domains;
import me.alex4386.typhon.core.field.PhaseModel;
import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.field.SurfaceModel;
import me.alex4386.typhon.core.gas.GasField;
import me.alex4386.typhon.core.heat.HeatField;
import me.alex4386.typhon.core.heat.HeatSection;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.store.WorldStore;
import me.alex4386.typhon.core.water.Groundwater;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntSupplier;

/**
 * The {@code plumbing} engine of a world: the resolved magma of its heat sections
 * ({@link MagmaCells}), the reservoirs found in it, the deformation of its ground, and the
 * {@link Plumbing} of each volcano. Each tick it looks at the magma sections the heat field has
 * stepped (what melted, what locked up, what froze), labels the reservoirs again if their cells
 * changed, and steps the volcanoes. It runs after the cave observer and before the heat field.
 */
public final class PlumbingWorld implements Engine, HeatField.Bottom {
    /** Blocks of standing water over a column, 0 where nobody knows: a cached read, never a world read. */
    public interface StandingWater {
        int blocks(int x, int z);

        /** The floor block under a column's water (Y), {@code HostWorld.UNKNOWN} where nobody knows: a cached read. */
        default int floorY(int x, int z) {
            return me.alex4386.typhon.core.platform.HostWorld.UNKNOWN;
        }

        /** Takes the top block of a column's water away through the block writer; false where it cannot now. */
        default boolean drain(int x, int z) {
            return false;
        }
    }

    /** Lava standing in a column (m), crust included, 0 where there is none or nobody knows: never a world read. */
    public interface StandingLava {
        double depthM(int x, int z);

        /** The bulk density of the lava standing in a column (kg/m³), vesicles in; NaN where none stands or it is not known. */
        default double densityKgPerM3(int x, int z) {
            return Double.NaN;
        }
    }

    public final HeatField heat;
    public final MagmaCells cells;
    public final Deformation deformation;
    /** What the deformation has written to the block columns, and what it owes ({@code deform.written}). */
    public final DeformationWriter written;
    /** What failure left in the rock ({@code stress.cells}): one layer for every volcano of the world. */
    public final me.alex4386.typhon.core.stress.StressCells stress;
    final ReservoirFinder finder;
    final SurfaceModel surface;
    /** The ground as the terrain model has it: the world's one, set by the runtime; until then one over the surface model alone. */
    me.alex4386.typhon.core.terrain.Terrain terrain;
    final Groundwater water;
    final GasField gas;
    /** The air eruption columns rise through: the world's, set by the runtime; until then the standard atmosphere. */
    me.alex4386.typhon.core.atmos.Atmosphere atmosphere;
    /** Where columns leave mass above the tropopause (the upper gas layer, P24); none until one is set. */
    ColumnInjection injection = ColumnInjection.NONE;
    /** Who follows the steps of erupting columns (the lightning); none until one is set. */
    ColumnListener columns = ColumnListener.NONE;
    /** Who takes the ballistic clasts of erupting vents (the bomb field); none until one is set. */
    BombListener bombs = BombListener.NONE;
    /** Who takes the tephra of erupting columns (the tephra phases); none until one is set. */
    TephraListener tephra = TephraListener.NONE;
    /** Who takes the collapse of erupting vents (the density-current phases, P11); none until one is set. */
    PdcListener pdc = PdcListener.NONE;
    /** Who looks after the stability of the domes over the vents (products P17c); none until one is set. */
    DomeListener dome = DomeListener.NONE;
    /** Who builds the products of eruptions that ran inside sprints (the edifice, P8); none until one is set. */
    AgedListener aged = AgedListener.NONE;
    /** Who digs a vent's crater that a phreatomagmatic explosion widened, and throws what it held (P14b); none until one is set. */
    CraterListener craters = CraterListener.NONE;
    /** Who takes the air blasts of explosions (P17d); none until one is set. */
    BlastListener blasts = BlastListener.NONE;
    /** The snow and ice over the ground, which vents erupt under (products P26d); none until one is set. */
    IceCover ice = IceCover.NONE;
    private final WorldService service;
    private IntSupplier bottomY = () -> -64;
    private StandingWater standing = (x, z) -> 0;
    StandingLava lava = (x, z) -> 0;
    private final ArrayList<Plumbing> volcanoes = new ArrayList<>();
    /** False while a sheet is handed to the cells: its volume is in the deformation books already. */
    boolean bookDisplaced = true;
    private double clockS = Double.NaN, lagS;
    private double[] scratch = new double[0];
    private boolean marksStale;
    private long sectionsEvolved;

    /**
     * @param water the groundwater conduits draw on, or null
     * @param gas where reservoirs and vents put their gas, or null
     * @param service where the crust column of a site is asked for, or null
     */
    /** The world's atmosphere: eruption columns rise through it. */
    public void atmosphere(me.alex4386.typhon.core.atmos.Atmosphere atmosphere) {
        this.atmosphere = atmosphere;
    }

    /** Where eruption columns leave the mass they carry above the tropopause. */
    public void injection(ColumnInjection injection) {
        this.injection = injection == null ? ColumnInjection.NONE : injection;
    }

    /** Who follows each step of an erupting vent's column. */
    public void columns(ColumnListener columns) {
        this.columns = columns == null ? ColumnListener.NONE : columns;
    }

    /** Who takes the ballistic clasts of each step of an erupting vent. */
    public void bombs(BombListener bombs) {
        this.bombs = bombs == null ? BombListener.NONE : bombs;
    }

    /** Who takes the tephra of each step of an erupting vent's column. */
    public void tephra(TephraListener tephra) {
        this.tephra = tephra == null ? TephraListener.NONE : tephra;
    }

    /** Who takes the collapse of each step of an erupting vent; its events go to the volcano they name. */
    public void pdc(PdcListener pdc) {
        this.pdc = pdc == null ? PdcListener.NONE : pdc;
        this.pdc.events((uid, e) -> {
            Plumbing p = owner(uid);
            if (p != null) p.event(e);
        });
    }

    /** Who looks after the domes over the vents; its events go to the volcano they name. */
    public void dome(DomeListener dome) {
        this.dome = dome == null ? DomeListener.NONE : dome;
        this.dome.events((uid, e) -> {
            Plumbing p = owner(uid);
            if (p != null) p.event(e);
        });
    }

    /** Who builds the products of eruptions that ran inside sprints. */
    public void aged(AgedListener aged) {
        this.aged = aged == null ? AgedListener.NONE : aged;
    }

    /** Who digs the craters phreatomagmatic explosions widen and throws out what they held. */
    public void craters(CraterListener craters) {
        this.craters = craters == null ? CraterListener.NONE : craters;
    }

    /** Who takes the air blasts of the explosions. */
    public void blasts(BlastListener blasts) {
        this.blasts = blasts == null ? BlastListener.NONE : blasts;
    }

    /** The snow and ice over the ground: vents under it melt their vaults and cauldrons (products P26d). */
    public void ice(IceCover ice) {
        this.ice = ice == null ? IceCover.NONE : ice;
    }

    /** The world's clock (s), NaN before the first step. */
    double clockS() {
        return clockS;
    }

    public PlumbingWorld(HeatField heat, HeatField.DomainAt domainAt, Domains domains, SurfaceModel surface, Groundwater water, GasField gas,
                         WorldService service, WorldStore store) {
        this.heat = heat;
        this.surface = surface;
        this.terrain = new me.alex4386.typhon.core.terrain.Terrain(surface);
        this.water = water;
        this.gas = gas;
        this.service = service;
        this.cells = new MagmaCells(heat, domainAt, domains, store);
        heat.magmaLaw(cells::lawOf);
        // the heat field names the sections it stepped: the magma there is looked at, and no other
        heat.onStepped(key -> {
            if (cells.sections.containsKey(key)) cells.due.add(key);
            // and the pore water's thermal pressurisation reads its temperature (products P22d)
            for (int i = 0; i < volcanoes.size(); i++) volcanoes.get(i).heatStepped(key);
        });
        this.finder = new ReservoirFinder(cells);
        this.deformation = new Deformation(store);
        this.deformation.deferred = true;
        this.written = new DeformationWriter(deformation, store, (x, z) -> {
            ScaleDomain domain = cells.domainAt(x, z);
            return domain == null ? 0 : domain.scale.horizontalMetresPerBlock();
        });
        this.stress = new me.alex4386.typhon.core.stress.StressCells(store);
        // a crack goes down to the topmost failed open cell under it (products P20e)
        this.written.failures = DeformationWriter.failures(stress, (x, z) -> {
            ScaleDomain domain = cells.domainAt(x, z);
            return domain == null ? 0 : 1 << domain.grid.shift;
        });
        // the stress field follows the load on the ground and the water in the pores, when they change
        if (surface != null) {
            surface.listen(new SurfaceModel.Listener() {
                @Override
                public void surfaceChanged(int x, int z, int oldTopY, int topY) {
                    for (int i = 0; i < volcanoes.size(); i++) volcanoes.get(i).surfaceChanged(x, z);
                }

                @Override
                public void climateChanged(int chunkX, int chunkZ) {}
            });
        }
        if (water != null) water.onPatchStepped(key -> {
            for (int i = 0; i < volcanoes.size(); i++) volcanoes.get(i).poreChanged(key);
        });
        if (water != null) water.onAltered(column -> {
            int x = me.alex4386.typhon.core.platform.Keys.columnX(column), z = me.alex4386.typhon.core.platform.Keys.columnZ(column);
            for (int i = 0; i < volcanoes.size(); i++) volcanoes.get(i).weakened(x, z);
        });
        // a failed cell opens fractures: the permeability the thermal pressurisation reads there changes (products P22d)
        stress.listen((x, y, z) -> {
            for (int i = 0; i < volcanoes.size(); i++) volcanoes.get(i).porousChanged(x, z);
        });
        // what the ground gives way to is booked where it happens, as a point source at its depth
        cells.displaced = (x, y, z, v) -> {
            if (!bookDisplaced) return;
            ScaleDomain domain = cells.domainAt(x, z);
            if (domain == null) return;
            double depth = Math.max(1, surfaceOr(domain, x, z, domain.scale.elevationM(y + 1)) - domain.scale.elevationM(y + 0.5));
            deformation.mogi(x + 0.5, z + 0.5, depth, v, 0.25, domain.scale.horizontalMetresPerBlock());
        };
        marksStale = cells.sectionCount() > 0;
        if (cells.sectionCount() > 0) cells.membershipChanged = true; // reservoirs are found again from the cells
    }

    /** Uses the world's terrain model for the ground's slope. */
    public void terrain(me.alex4386.typhon.core.terrain.Terrain terrain) {
        this.terrain = terrain;
    }

    public void bottomY(IntSupplier bottomY) {
        this.bottomY = bottomY;
    }

    /** Where the thermal pressurisation of the pore water solves (products P22d); null: it does not run. */
    java.util.concurrent.Executor workers;

    /** Sets where the off-thread solvers of the volcanoes run ({@code WorkerPool.shared()}). */
    public void workers(java.util.concurrent.Executor workers) {
        this.workers = workers;
    }

    public void standingLava(StandingLava lava) {
        this.lava = lava;
    }

    public void standingWater(StandingWater standing) {
        this.standing = standing;
    }

    int bottomY() {
        return bottomY.getAsInt();
    }

    void add(Plumbing plumbing) {
        volcanoes.add(plumbing);
    }

    /** Takes a volcano out of the world: freeze it first if its magma is not to stay as it is. */
    public void remove(Plumbing plumbing) {
        volcanoes.remove(plumbing);
        if (plumbing.leftovers()) {
            // a coarse sprint writing its column back, sheets being handed over and a freeze under way finish within the
            // step budget (a freeze asked for during a write-back runs after it); its bodies stay its own until then
            leaving.add(plumbing);
            return;
        }
        release(plumbing);
    }

    private void release(Plumbing plumbing) {
        for (Reservoir r : finder.reservoirs) if (r.ownerUid == plumbing.uid) r.ownerUid = 0;
        cells.membershipChanged = true; // its reservoirs find a new owner
    }

    /** Volcanoes taken out of the world with work left: a coarse write-back, sheets being handed over, a freeze. */
    private final ArrayList<Plumbing> leaving = new ArrayList<>();

    public List<Plumbing> volcanoes() {
        return java.util.Collections.unmodifiableList(volcanoes);
    }

    /** Every reservoir of the world. */
    public List<Reservoir> reservoirs() {
        return java.util.Collections.unmodifiableList(finder.reservoirs);
    }

    public Reservoir reservoir(int id) {
        return finder.byId(id);
    }

    @Override
    public String id() {
        return "plumbing";
    }

    /** The bottom of the crust is at the magma's temperature over a supplied source. */
    @Override
    public double temperatureC(int x, int z) {
        for (int i = 0; i < volcanoes.size(); i++) {
            Plumbing p = volcanoes.get(i);
            if (p.overSource(x, z)) return p.site.supply.temperatureC();
        }
        return Double.NaN;
    }

    @Override
    public void footprints(HeatField.Footprints out) {
        for (int i = 0; i < volcanoes.size(); i++) volcanoes.get(i).footprint(out);
    }

    // ---- what a volcano asks of the world ----

    /**
     * Whether the observed ground at a column is still on disk: its read is started off the world's
     * thread, and {@link #surfaceM} would wait for it now.
     */
    boolean surfaceOnDisk(int x, int z) {
        return surface.onDisk(x, z);
    }

    /** Elevation of the ground at a column (m), or NaN where nobody has seen it. */
    double surfaceM(ScaleDomain domain, int x, int z) {
        if (!surface.observed(x, z)) return Double.NaN;
        return domain.scale.elevationM(surface.topY(x, z, domain.scale.datumY()) + 1);
    }

    /**
     * The ground at a column as a load on the crust: {@link #surfaceM} less what the deformation has
     * written there. A column the ground raised carries no more rock than before: the rise is the
     * crust's own response, not added mass (products P20c); nor does a crack take any away (P20e). The
     * offset is the one of the column the surface model's cell was observed at.
     */
    double loadSurfaceM(ScaleDomain domain, int x, int z) {
        if (!surface.observed(x, z)) return Double.NaN;
        int c = SurfaceModel.CELL, rx = (x & -c) | c >> 1, rz = (z & -c) | c >> 1;
        return domain.scale.elevationM(surface.topY(x, z, domain.scale.datumY()) + 1 - written.writtenUp(rx, rz) + written.crackDepth(rx, rz));
    }

    private double surfaceOr(ScaleDomain domain, int x, int z, double fallbackM) {
        double seen = surfaceM(domain, x, z);
        return seen == seen ? seen : fallbackM;
    }

    /** The highest block magma may be put into at a column: the ground where it was seen, else no limit the field does not set itself. */
    int topY(ScaleDomain domain, int x, int z) {
        return surface.observed(x, z) ? surface.topY(x, z, domain.scale.datumY()) : Keys.MAX_VERTICAL;
    }

    double waterDepthM(ScaleDomain domain, int x, int z) {
        return domain.scale.blocksToMetres(standing.blocks(x, z));
    }

    /** Blocks of standing water over a column, 0 where nobody knows. */
    int waterBlocks(int x, int z) {
        return standing.blocks(x, z);
    }

    /** The floor block under a column's standing water, {@code HostWorld.UNKNOWN} where nobody knows. */
    int waterFloorY(int x, int z) {
        return standing.floorY(x, z);
    }

    /** Takes the top block of a column's standing water away; false where it cannot now. */
    boolean drainWater(int x, int z) {
        return standing.drain(x, z);
    }

    void requestSurface(int x, int z) {
        if (service != null) service.requestSurface(x >> 4, z >> 4);
    }

    /** Whether a reservoir has a cell in a block column. */
    boolean under(Reservoir r, int x, int z) {
        int[] at = new int[3];
        for (int c = 0; c < r.cellCount; c++) {
            ReservoirFinder.position(r, c, at);
            int size = 1 << r.sections[c].domain.grid.shift;
            if (x >= at[0] && x < at[0] + size && z >= at[2] && z < at[2] + size) return true;
        }
        return false;
    }

    /** Draws a sheet into the cells it crosses ({@code sheetM}), or takes it out again. */
    void mark(Sheet s, boolean on) {
        // a delivery that is drawing the sheet's marks again is overtaken: the marks are drawn here
        if (s.cooling != null && s.cooling.marking()) s.cooling = null;
        unmark(s);
        if (!on || !(s.volumeM3 > 0)) return;
        double fraction = s.cellFraction(cells);
        if (!(fraction > 0)) return;
        int[] n = {0};
        s.forEachCell(cells, (x, y, z, share) -> n[0]++);
        if (s.markedX == null || s.markedX.length < n[0]) {
            s.markedX = new int[n[0]];
            s.markedY = new int[n[0]];
            s.markedZ = new int[n[0]];
        }
        s.markedFraction = (float) fraction;
        s.forEachCell(cells, (x, y, z, share) -> {
            s.markedX[s.marked] = x;
            s.markedY[s.marked] = y;
            s.markedZ[s.marked] = z;
            s.marked++;
            cells.sheet(x, y, z, fraction, false);
        });
    }

    private void unmark(Sheet s) {
        for (int i = 0; i < s.marked; i++) cells.sheet(s.markedX[i], s.markedY[i], s.markedZ[i], -s.markedFraction, false);
        s.marked = 0;
    }

    /** Draws a conduit into the cells of its vent's column, or takes it out. */
    void mark(ConduitState c, ScaleDomain domain, boolean on) {
        if (on == c.marked || domain == null) return;
        c.marked = on;
        double fraction = Math.min(1, Math.PI * c.radiusM * c.radiusM / domain.grid.areaTopM2());
        if (on) c.markedFraction = fraction;
        int y0 = Math.max(bottomY(), (int) Math.floor(domain.scale.yAtElevation(domain.scale.elevationM(c.ventY + 1) - c.lengthM)));
        for (int y = y0; y <= c.ventY; y++) cells.sheet(c.ventX, y, c.ventZ, on ? c.markedFraction : -c.markedFraction, on);
    }

    /**
     * Cools every cell of a domain that holds magma above its solidus to just under it, a cell at a
     * time within the step budget. Its result is the heat taken out (J), counted as it goes
     * ({@link #takenJ}) so that the books can take it in pieces.
     *
     * <p>The cells go on between steps. A pool's mix reads its cells' temperatures and writes them
     * later, so it would put back what the sweep took: the pools of the domain are not mixed while it
     * freezes ({@link #refreshes}), and a pass starts only after a mix under way there is done. Heat
     * can still reach a cell after its turn (from the rock around), so a pass that found a cell above
     * its solidus is followed by another; the sweep ends with a pass that found none.
     */
    final class FreezeSweep implements me.alex4386.typhon.core.job.ResumableJob<Double> {
        private final java.util.function.Supplier<ScaleDomain> domainOf;
        private MagmaCells.Section[] sections;
        private int at, cell;
        private double taken, booked;
        /** Whether this pass found a cell above its solidus. */
        private boolean found;

        /** @param domainOf the domain to cool, asked for when the sweep starts */
        FreezeSweep(java.util.function.Supplier<ScaleDomain> domainOf) {
            this.domainOf = domainOf;
        }

        @Override
        public boolean step(StepBudget budget) {
            if (sections == null) {
                ScaleDomain domain = domainOf.get();
                if (refreshing != null && in(refreshing.r, domain)) return false;
                ArrayList<MagmaCells.Section> list = new ArrayList<>();
                for (MagmaCells.Section sec : cells.sections()) if (sec.domain == domain) list.add(sec);
                sections = list.toArray(new MagmaCells.Section[0]);
                budget.work(1 + sections.length / 64);
            }
            while (at < sections.length) {
                MagmaCells.Section sec = sections[at];
                CellGrid grid = sec.domain.grid;
                int n = grid.side, size = 1 << grid.shift;
                while (cell < sec.m.length) {
                    int i = cell++;
                    if (!(sec.m[i] > 0)) continue;
                    budget.work(1);
                    int x = (Keys.sectionX(sec.key) << 4) + (i % n) * size, y = (Keys.sectionY(sec.key) << 4) + i / grid.layer,
                            z = (Keys.sectionZ(sec.key) << 4) + (i % grid.layer / n) * size;
                    double solidus = PhaseModel.solidusC(sec.silica[i], sec.h2o[i]) - 1, t = heat.temperatureC(x, y, z);
                    if (t > solidus) {
                        BlockKind kind = heat.material(x, y, z);
                        double joules = grid.volumeM3(y) * (heat.enthalpyJPerM3(kind, t) - heat.enthalpyJPerM3(kind, solidus));
                        heat.addJ(x, y, z, -joules);
                        taken += joules;
                        if (t > solidus + 1) found = true;
                    }
                    if (budget.spent() && cell < sec.m.length) return false;
                }
                cells.due(sec);
                at++;
                cell = 0;
                budget.work(1);
                if (budget.spent() && at < sections.length) return false;
            }
            if (!found) return true;
            // another pass, over the sections as they are now
            found = false;
            sections = null;
            at = 0;
            return false;
        }

        /** Heat taken out since the last call (J). */
        double takenJ() {
            double d = taken - booked;
            booked = taken;
            return d;
        }

        @Override
        public Double result() {
            return taken;
        }

        @Override
        public String name() {
            return "magma freeze";
        }
    }

    // ---- stepping ----

    /** A hydrothermal explosion: the volcano whose ground it is tells the host ({@link PlumbingEvent.HydrothermalExplosion}). */
    public void explosion(Groundwater.Explosion e) {
        Plumbing owner = volcanoAt(e.x(), e.z());
        if (owner != null) owner.event(new PlumbingEvent.HydrothermalExplosion(e.x(), e.y(), e.z(), e.focusDepthM(), e.craterRadiusM(), e.rimM(), e.overpressurePa()));
    }

    /** The volcano a column's magma is booked with: the owner of its domain, else the nearest site; null in a world without volcanoes. */
    public Plumbing volcanoAt(int x, int z) {
        ScaleDomain domain = cells.domainAt(x, z);
        Plumbing owner = domain == null ? null : owner(domain.ownerUid());
        return owner != null ? owner : nearest(x, z);
    }

    /** The lowest block level magma is drawn at. */
    public int floorY() {
        return bottomY();
    }

    private Plumbing owner(long uid) {
        for (int i = 0; i < volcanoes.size(); i++) if (volcanoes.get(i).uid == uid) return volcanoes.get(i);
        return null;
    }

    /** The volcano whose site is nearest to a column, or null. */
    private Plumbing nearest(double x, double z) {
        Plumbing best = null;
        double least = Double.POSITIVE_INFINITY;
        for (int i = 0; i < volcanoes.size(); i++) {
            Plumbing p = volcanoes.get(i);
            double d = Math.hypot(p.site.x - x, p.site.z - z);
            if (d < least) {
                least = d;
                best = p;
            }
        }
        return best;
    }

    @Override
    public void step(double clockS, StepBudget budget) {
        double dt = this.clockS == this.clockS ? Math.max(0, clockS - this.clockS) : 0;
        // after a load the marks are drawn again first; until they are, the plumbing's clock waits (no time is lost)
        if (marksStale && !remark(budget)) return;
        // a volcano's step whose conduits the budget cut goes on first, with nothing else moving; the clock waits (no time is lost)
        if (midStep()) {
            finishSteps(budget);
            return;
        }
        this.clockS = clockS;
        if (volcanoes.isEmpty() && leaving.isEmpty() && cells.sectionCount() == 0) return;
        requestColumns();
        evolve(budget);
        // a refresh under way goes on first: the cells are not labelled again while a pool is half mixed
        if (refreshing != null && refreshing.step(budget)) endRefresh();
        relabel(budget);
        refreshes(budget);
        if (!finder.heirs.isEmpty()) {
            // after the refresh, so that a merged body's top is known
            for (int i = 0; i < volcanoes.size(); i++) volcanoes.get(i).followHeirs(finder.heirs);
            finder.heirs.clear();
        }
        for (int i = 0; i < volcanoes.size(); i++) volcanoes.get(i).step(dt, budget);
        // the pore water's thermal pressurisation: a pass goes on, or starts where the heat stepped (products P22d)
        for (int i = 0; i < volcanoes.size() && !budget.spent(); i++) volcanoes.get(i).stepThermal(clockS, budget);
        // the ground the failures and bodies of this step moved, within what is left of the budget (or the next steps')
        deformation.drain(budget);
        // the block columns under the cells it changed: what each owes now, and the moves owed queued
        written.scan(budget);
        written.drain(budget);
        for (int i = 0; i < leaving.size() && !budget.spent(); i++) {
            Plumbing p = leaving.get(i);
            if (!p.stepLeftovers(budget)) continue;
            leaving.remove(i--);
            release(p);
        }
        lagS = 0;
    }

    /** The sections whose saved marks are being taken out after a load, and how far; null when none. */
    private MagmaCells.Section[] remarkSections;
    private int remarkAt;

    /**
     * After a load the sheets and conduits are drawn into the cells again: the marks are not what is
     * saved. A section at a time while the budget lasts (at least one), then the volcanoes' bodies.
     *
     * @return true when done
     */
    private boolean remark(StepBudget budget) {
        if (remarkSections == null) {
            ArrayList<MagmaCells.Section> list = new ArrayList<>();
            for (MagmaCells.Section sec : cells.sections()) list.add(sec);
            remarkSections = list.toArray(new MagmaCells.Section[0]);
            remarkAt = 0;
        }
        boolean least = true;
        while (remarkAt < remarkSections.length) {
            if (!least && budget.spent()) return false;
            least = false;
            MagmaCells.Section sec = remarkSections[remarkAt++];
            for (int i = 0; i < sec.sheetM.length; i++) {
                if (sec.sheetM[i] == 0) continue;
                cells.sheet((Keys.sectionX(sec.key) << 4) + (i % sec.domain.grid.side << sec.domain.grid.shift), (Keys.sectionY(sec.key) << 4) + i / sec.domain.grid.layer,
                        (Keys.sectionZ(sec.key) << 4) + (i % sec.domain.grid.layer / sec.domain.grid.side << sec.domain.grid.shift), -sec.sheetM[i], true);
            }
            budget.work(1 + (sec.sheetM.length >> 4));
        }
        if (!least && budget.spent()) return false;
        marksStale = false;
        remarkSections = null;
        for (Plumbing p : volcanoes) {
            for (Dike d : p.dikes()) mark(d, true);
            for (Sill s : p.sills()) mark(s, true);
            for (ConduitState c : p.conduits()) mark(c, p.domain(), true);
        }
        return true;
    }

    /** Asks once for the blocks of each site's column: the crust dikes rise through. */
    private void requestColumns() {
        if (service == null) return;
        for (int i = 0; i < volcanoes.size(); i++) {
            Plumbing p = volcanoes.get(i);
            if (p.columnRequested) continue;
            p.columnRequested = true;
            int bottom = bottomY() >> 4, top = p.ventY >> 4;
            for (int sy = bottom; sy <= top; sy++) service.requestSection(Keys.section(p.site.x >> 4, sy, p.site.z >> 4), 1);
        }
    }

    /**
     * Looks at the magma sections whose cells the heat field has stepped since they were last looked
     * at, or whose cells changed: only those (the heat field names them), and no more than the budget
     * allows; the rest wait for the next tick.
     */
    private void evolve(StepBudget budget) {
        if (cells.due.isEmpty()) return;
        dueScratch.clear();
        dueScratch.addAll(cells.due);
        for (int k = 0; k < dueScratch.size() && !budget.spent(); k++) {
            long key = dueScratch.getLong(k);
            cells.due.remove(key);
            MagmaCells.Section sec = cells.sections.get(key);
            if (sec == null) continue;
            if (budget.timed() && heat.onDisk(key)) {
                // its heat is still on disk: the heat field reads it off this thread, and the section waits for it
                cells.due.add(key);
                continue;
            }
            HeatSection hs = heat.section(key);
            if (hs == null) continue;
            double stepped = heat.steppedToS(hs);
            if (stepped == sec.seenStepS) continue;
            boolean heatStepped = sec.seenStepS == sec.seenStepS;
            sec.seenStepS = stepped;
            evolve(sec, hs, heatStepped);
            sectionsEvolved++;
            budget.work(sec.m.length);
        }
    }

    private final it.unimi.dsi.fastutil.longs.LongArrayList dueScratch = new it.unimi.dsi.fastutil.longs.LongArrayList();

    /**
     * Volume fraction of a cell that joins its magma when the rock part's melt fraction rises from
     * {@code melted} to {@code melt}. The melt fractions are of the rock the cell had before it began
     * to melt, {@code (1 - m) / (1 - melted)}, not of what is left of it.
     */
    static double assimilated(double m, double melted, double melt) {
        if (!(melt > melted) || melted >= 1) return 0;
        return (melt - melted) * (1 - m) / (1 - melted);
    }

    /**
     * The composition of a cell whose magma ({@code m}) took up {@code add} of molten wall rock:
     * CO2 is diluted (the rock's carbon is left out), the rock brings the S and metals of the crust of
     * its silica (Segregation.crust). Silica and water are the caller's.
     *
     * @return the rock's S (wt%)
     */
    static double assimilate(MagmaCells.Section sec, int i, double m, double add, double rockSilica) {
        double now = m + add, rockS = Segregation.crustSulfurWt(rockSilica);
        sec.co2[i] = (float) (sec.co2[i] * m / now);
        sec.sulfur[i] = (float) ((sec.sulfur[i] * m + rockS * add) / now);
        sec.mixMetals(i, m, Segregation.crust(rockSilica, 0), add, now);
        return rockS;
    }

    private void evolve(MagmaCells.Section sec, HeatSection hs, boolean heatStepped) {
        CellGrid grid = sec.domain.grid;
        int cellCount = sec.m.length, n = grid.side, size = 1 << grid.shift;
        if (scratch.length < cellCount) scratch = new double[cellCount];
        double[] t = scratch;
        heat.temperatures(hs, t);
        byte[] mats = heat.materials(hs);
        Plumbing owner = owner(sec.domain.ownerUid());
        double lockUp = owner == null ? 0.5 : owner.lockUp();
        int sx = Keys.sectionX(sec.key) << 4, sy = Keys.sectionY(sec.key) << 4, sz = Keys.sectionZ(sec.key) << 4;
        double assimilated = 0, silica = 0, h2o = 0, sulfur = 0, hot = 0, frozenM3 = 0, frozenSilica = 0;
        int molten = 0;
        boolean touched = false;
        for (int i = 0; i < cellCount; i++) {
            float m = sec.m[i];
            double temperature = t[i];
            int y = sy + i / grid.layer;
            if (m < MagmaCells.MAJORITY && temperature > heat.rockSolidusC(mats[i])) {
                // the rock of the cell melts: what is molten of it joins the magma, with the rock's composition
                double rockSilica = heat.silicaWt(mats[i]), rockWater = heat.waterWt(mats[i]);
                double melt = PhaseModel.meltFraction(temperature, rockSilica, rockWater);
                if (melt > sec.melted[i]) {
                    double add = assimilated(m, sec.melted[i], melt), now = m + add;
                    sec.silica[i] = (float) ((sec.silica[i] * m + rockSilica * add) / now);
                    sec.h2o[i] = (float) ((sec.h2o[i] * m + rockWater * add) / now);
                    double rockS = assimilate(sec, i, m, add, rockSilica);
                    if (m == 0 && sec.sheetM[i] == 0) sec.used++;
                    sec.melted[i] = (float) melt;
                    sec.m[i] = m = (float) Math.min(1, now);
                    double v = add * grid.volumeM3(y);
                    assimilated += v;
                    silica += v * rockSilica;
                    h2o += v * rockWater;
                    sulfur += v * rockS;
                    hot += v * temperature;
                    touched = true;
                    if (m >= MagmaCells.MAJORITY)
                        heat.material(sx + (i % n) * size, y, sz + (i % grid.layer / n) * size, MagmaCells.law(sec.silica[i]));
                }
            }
            if (!(m > 0)) continue;
            byte flags = sec.flags[i], was = flags;
            boolean member = sec.member(i);
            double crystals = 1 - PhaseModel.meltFraction(temperature, sec.silica[i], sec.h2o[i]);
            if (temperature < PhaseModel.solidusC(sec.silica[i], sec.h2o[i])) {
                // frozen through: it is rock of its kind from here on, and melts again as rock does; the grain
                // is that of the body it froze in, where that is still known
                int body = sec.body[i] & 0xffff;
                Reservoir r = body == 0 ? null : finder.byId(body);
                if (r != null) sec.grain[i] = MagmaCells.grainCode(MagmaCells.grain(r));
                frozenM3 += m * grid.volumeM3(y);
                frozenSilica += m * grid.volumeM3(y) * sec.silica[i];
                sec.pluton[i] = Math.min(1, sec.pluton[i] + m); // block expression writes it as plutonic rock of its silica
                sec.m[i] = 0;
                sec.melted[i] = 0;
                sec.flags[i] &= MagmaCells.BAKE_DUE | MagmaCells.BAKED;
                if (sec.sheetM[i] == 0) sec.used--;
                if (member) cells.membershipChanged = true;
                touched = true;
                continue;
            } else {
                flags &= ~MagmaCells.FROZEN;
                if ((flags & MagmaCells.MOLTEN) == 0) {
                    if (crystals <= lockUp - MagmaCells.HYSTERESIS) flags |= MagmaCells.MOLTEN;
                } else if (crystals >= lockUp) {
                    flags &= ~(MagmaCells.MOLTEN | MagmaCells.POOLED);
                }
            }
            if (flags != was) {
                sec.flags[i] = flags;
                touched = true;
            }
            boolean now = sec.member(i);
            if (now != member) cells.membershipChanged = true;
            if (now) {
                molten++;
                int body = sec.body[i] & 0xffff;
                if (heatStepped && body != 0) {
                    Reservoir r = finder.byId(body);
                    if (r != null) r.stale = true;
                }
                // magma at the edge of a section: the one beyond it has to exist to see what melts there
                int xc = i % n, zc = i % grid.layer / n, j = i / grid.layer;
                if (xc == 0) cells.ensure(sx - 1, y, sz + zc * size);
                if (xc == n - 1) cells.ensure(sx + 16, y, sz + zc * size);
                if (zc == 0) cells.ensure(sx + xc * size, y, sz - 1);
                if (zc == n - 1) cells.ensure(sx + xc * size, y, sz + 16);
                if (j == 0 && y - 1 >= bottomY()) cells.ensure(sx + xc * size, y - 1, sz + zc * size);
                if (j == 15) cells.ensure(sx + xc * size, y + 1, sz + zc * size);
            }
        }
        sec.molten = molten;
        if (touched) cells.touch(sec);
        if (owner == null) owner = nearest(sx + 8, sz + 8);
        if (owner == null) return;
        if (assimilated > 0)
            owner.budget.add(MagmaBudget.ASSIMILATED, assimilated, new Magma(silica / assimilated, hot / assimilated, h2o / assimilated, 0, sulfur / assimilated, 0));
        if (frozenM3 > 0) owner.budget.add(MagmaBudget.FROZEN, frozenM3, new Magma(frozenSilica / frozenM3, 700, 0, 0, 0, 1));
    }

    /**
     * Labels the cells again when their membership changed, in budgeted pieces; what the labelling
     * ended is settled when it is taken over. A take-over waits while a pool is half mixed.
     */
    private void relabel(StepBudget budget) {
        if (!cells.membershipChanged && !finder.labelling()) return;
        ArrayList<Reservoir> orphaned = new ArrayList<>();
        if (!finder.relabel(orphaned, budget, refreshing == null || !refreshing.mixing())) return;
        // a refresh summing cells that were labelled again starts over (the take-over marks every reservoir stale)
        if (refreshing != null) refreshing = null;
        for (Reservoir old : finder.ended) {
            // what still floated in it stays in its cells, spread through the rock; its floor masses are booked as ore
            disseminate(old);
            book(old);
        }
        finder.ended.clear();
        for (Reservoir old : orphaned) {
            // what it stored elastically stays where its roof was
            ScaleDomain domain = cells.domainAt(old.roofX, old.roofZ);
            if (domain == null) continue;
            if (old.pendingJ != 0) heat.addJ(old.roofX, old.roofY, old.roofZ, old.pendingJ);
            old.pendingJ = 0;
            if (old.excessM3 < 0) {
                // it was drawn below what its cells held: the deficit comes out of the cell its roof was, and
                // what that cell cannot give closes with the cavity (booked against what breached)
                double take = cells.remove(old.roofX, old.roofY, old.roofZ, -old.excessM3), deficit = -old.excessM3 - take;
                if (old.budget != null) old.budget.energy(MagmaBudget.REFILLED, cells.lastRefilledJ);
                // the deficit was held at the pool's enthalpy, the roof's magma left with its own: the roof keeps the difference
                if (take > 0) heat.addJ(old.roofX, old.roofY, old.roofZ, cells.lastTakenJ + cells.lastRefilledJ - take * cells.enthalpyJPerM3(old.magma));
                if (deficit > 0 && old.budget != null) old.budget.add(MagmaBudget.BREACHED, -deficit, old.magma);
                continue;
            }
            double left = cells.intrude(old.roofX, old.roofY, old.roofZ, old.excessM3, old.magma, topY(domain, old.roofX, old.roofZ));
            if (old.budget != null) old.budget.energy(MagmaBudget.DISPLACED, cells.lastDisplacedJ);
            if (left > 0 && old.budget != null) old.budget.add(MagmaBudget.BREACHED, left, old.magma);
        }
        for (Reservoir r : finder.reservoirs) r.stale = true;
    }

    /** The refresh under way, or null; and where the next one is looked for among the stale reservoirs. */
    private ReservoirFinder.Refreshing refreshing;
    private Plumbing refreshOwner;
    private int refreshFrom;

    /** Starts refreshes of the stale reservoirs, round the list from where the last left off, while the budget lasts. */
    private void refreshes(StepBudget budget) {
        boolean least = refreshing == null;
        // each stale reservoir at most once a step
        for (int started = 0; refreshing == null && started < finder.reservoirs.size(); started++) {
            if (!least && budget.spent()) return;
            least = false;
            int n = finder.reservoirs.size();
            Reservoir next = null;
            for (int k = 0; k < n && next == null; k++) {
                Reservoir r = finder.reservoirs.get((refreshFrom + k) % n);
                // a pool being frozen is mixed once the freeze is done (FreezeSweep)
                if (r.stale && !(r.cellCount > 0 && freezingIn(r.sections[0].domain))) {
                    next = r;
                    refreshFrom = (refreshFrom + k + 1) % n;
                }
            }
            if (next == null) return;
            if (!beginRefresh(next)) continue;
            if (refreshing.step(budget)) endRefresh();
        }
    }

    /** Whether a freeze is cooling the cells of a domain, for a volcano of the world or one that left it. */
    private boolean freezingIn(ScaleDomain domain) {
        for (int i = 0; i < volcanoes.size(); i++) if (volcanoes.get(i).freezing() && volcanoes.get(i).domain() == domain) return true;
        for (int i = 0; i < leaving.size(); i++) if (leaving.get(i).freezing() && leaving.get(i).domain() == domain) return true;
        return false;
    }

    private static boolean in(Reservoir r, ScaleDomain domain) {
        return r.cellCount > 0 && r.sections[0].domain == domain;
    }

    /** Totals, pool, owner and the crust around one reservoir; then the crystals that settled become cumulate on its floor. */
    private boolean beginRefresh(Reservoir r) {
        if (r.cellCount == 0) {
            r.stale = false;
            return false;
        }
        Plumbing owner = owner(r.ownerUid);
        if (owner == null) {
            int[] at = new int[3];
            ReservoirFinder.position(r, 0, at);
            owner = nearest(at[0], at[2]);
        }
        // a new body takes what its cells do not keep (MgO, Cl, Pt + Pd, fO2) from the supply of its site
        if (!r.composed && owner != null) r.magma = r.magma.withMetals(owner.site.supply.metals());
        refreshOwner = owner;
        refreshing = finder.new Refreshing(r, owner == null ? 0.5 : owner.lockUp());
        return true;
    }

    private void endRefresh() {
        Reservoir r = refreshing.r;
        Plumbing owner = refreshOwner;
        refreshing = null;
        refreshOwner = null;
        if (r.volumeM3 > 0) r.composed = true;
        if (owner == null || !(r.volumeM3 > 0)) return;
        r.ownerUid = owner.uid;
        r.budget = owner.budget;
        r.compressibilityPerPa = owner.compressibility();
        r.lithostaticPa = owner.site.crust.pressurePa(r.centreM);
        r.crustDensityKgPerM3 = owner.site.crust.meanDensity(r.topM, owner.site.crust.surfaceM());
        r.ruptureLimitPa = 2 * owner.site.crust.intactTensileStrengthPa(r.topM);
        r.changed();
        remelt(r);
        if (r.holdState && r.heldC == r.heldC) {
            // hold: every cell of the body is put back at the temperature it is held at (the heat is the hold's)
            BlockKind law = MagmaCells.law(r.magma.silicaWt());
            int[] at = new int[3];
            double hJ = heat.enthalpyJPerM3(law, r.heldC);
            for (int c = 0; c < r.cellCount; c++) {
                ReservoirFinder.position(r, c, at);
                double j = (hJ - heat.enthalpyJPerM3(law, heat.temperatureC(at[0], at[1], at[2]))) * r.sections[c].domain.grid.volumeM3(at[1]);
                if (j != 0) heat.addJ(at[0], at[1], at[2], j);
            }
        }
        if (r.settledM3 > 0 && r.convecting && !r.holdState) settle(r, owner.settings.get(me.alex4386.typhon.core.settings.Settings.PLUMBING_CRYSTAL_SILICA_DEFICIT));
    }

    /**
     * Puts the sulfide and oxide that still floated in a body that is gone back into the composition
     * of its cells, by their volume: grains and droplets frozen in place are part of the rock,
     * not a segregation. Pt + Pd and Cl, which the cells do not keep, are left out (flagged).
     */
    void disseminate(Reservoir old) {
        MetalPhase spread = new MetalPhase();
        spread.add(old.sulfideSuspended.take(1));
        spread.add(old.oxideSuspended.take(1));
        spread(old, spread);
    }

    /** Puts a phase into the composition of a gone body's cells, as {@link #disseminate} does. */
    private void spread(Reservoir old, MetalPhase spread) {
        if (spread.empty()) return;
        // by the magma of each cell; where none is left (it froze), by the cells' volume: their arrays keep the metals either way
        double total = 0, volume = 0;
        int[] at = new int[3];
        for (int c = 0; c < old.cellCount; c++) {
            ReservoirFinder.position(old, c, at);
            MagmaCells.Section sec = old.sections[c];
            double cell = sec.domain.grid.volumeM3(at[1]);
            total += sec.m[old.cells[c]] * cell;
            volume += cell;
        }
        boolean byMagma = total > 0;
        double kg = (byMagma ? total : volume) * old.magma.density();
        if (!(kg > 0)) return;
        for (int c = 0; c < old.cellCount; c++) {
            MagmaCells.Section sec = old.sections[c];
            int i = old.cells[c];
            if (byMagma && !(sec.m[i] > 0)) continue;
            sec.feo[i] += (float) (Partition.feoOfFe(spread.feKg) / kg * 100);
            sec.ni[i] += (float) (spread.niKg / kg * 1e6);
            sec.cr[i] += (float) (spread.crKg / kg * 1e6);
            sec.cu[i] += (float) (spread.cuKg / kg * 1e6);
            sec.au[i] += (float) (spread.auKg / kg * 1e9);
            sec.sulfur[i] += (float) (spread.sKg / kg * 100);
            cells.touch(sec);
        }
    }

    /**
     * Books the floor masses of a body that is gone to {@code ore.cells} ({@link OreCell}): the blocks
     * they make ({@link OreTable#blocks}) are laid in its cells from the floor up, the lowest first and
     * those nearest the floor cell first, as many to a cell as the cell writes as rock. Mass that makes
     * no block, or finds no cell, stays in the rock as grains ({@link #spread}). Block expression
     * writes the blocks once their cell is rock.
     */
    void book(Reservoir old) {
        if (old.cellCount == 0 || old.sulfide.empty() && old.oxide.empty()) {
            old.sulfide.clear();
            old.oxide.clear();
            return;
        }
        MetalPhase sulfide = old.sulfide.take(1), oxide = old.oxide.take(1);
        int n = old.cellCount;
        int[][] at = new int[n][3];
        Integer[] order = new Integer[n];
        for (int c = 0; c < n; c++) {
            ReservoirFinder.position(old, c, at[c]);
            order[c] = c;
        }
        int fx = old.floorY != Integer.MIN_VALUE ? old.floorX : at[0][0], fz = old.floorY != Integer.MIN_VALUE ? old.floorZ : at[0][2];
        java.util.Arrays.sort(order, (a, b) -> {
            if (at[a][1] != at[b][1]) return Integer.compare(at[a][1], at[b][1]);
            long da = sq(at[a][0] - fx) + sq(at[a][2] - fz), db = sq(at[b][0] - fx) + sq(at[b][2] - fz);
            return da != db ? Long.compare(da, db) : Integer.compare(a, b);
        });
        int floor = order[0];
        MagmaCells.Section floorSec = old.sections[floor];
        CellGrid grid = floorSec.domain.grid;
        double blockM3 = grid.blockVolumeM3(at[floor][1]);
        int fi = old.cells[floor];
        BlockKind rock = me.alex4386.typhon.core.field.IgneousRock.name(floorSec.silica[fi] > 0 ? floorSec.silica[fi] : old.magma.silicaWt(),
                MagmaCells.grain(floorSec, fi, at[floor][1]));
        double rockKgPerM3 = me.alex4386.typhon.core.field.RockTable.density(rock);
        int[] blocks = OreTable.blocks(sulfide, oxide, blockM3, rockKgPerM3);
        double[] shares = OreTable.shares(sulfide, oxide, blockM3, blocks);
        double bookedS = 0, bookedO = 0;
        int k = 0, room = -1;
        for (OreTable.Mineral m : OreTable.Mineral.values()) {
            for (int b = 0; b < blocks[m.ordinal()]; b++) {
                while (room <= 0 && k < n) {
                    int c = order[k];
                    MagmaCells.Section sec = old.sections[c];
                    int i = old.cells[c], bpc = sec.domain.grid.blocksPerCell();
                    float f = sec.m[i] > 0 ? sec.m[i] : sec.pluton[i];
                    room = f > 0 ? Math.max(1, Math.round(f * bpc)) : bpc;
                    if (room <= 0) k++;
                }
                if (room <= 0) break; // no cell left: the rest stays in the rock
                int c = order[k];
                MagmaCells.Section sec = old.sections[c];
                if (sec.ore == null) sec.ore = new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>();
                OreCell cell = sec.ore.computeIfAbsent(old.cells[c], x -> new OreCell());
                cell.planned[m.ordinal()]++;
                if (m.sulfide()) {
                    cell.sulfide.add(sulfide, shares[m.ordinal()]);
                    bookedS += shares[m.ordinal()];
                } else {
                    cell.oxide.add(oxide, shares[m.ordinal()]);
                    bookedO += shares[m.ordinal()];
                }
                cells.touch(sec);
                if (--room == 0) k++;
            }
        }
        // what no block holds: grains in the rock
        MetalPhase rest = new MetalPhase();
        rest.add(sulfide, Math.max(0, 1 - bookedS));
        rest.add(oxide, Math.max(0, 1 - bookedO));
        spread(old, rest);
    }

    private static long sq(long v) {
        return v * v;
    }

    /**
     * A body that melts a cell with booked ore takes back what no written block shows. Ore that was
     * written melts like the world's own ore, as rock of the crust: its ledger entry is closed and
     * its metal does not come back (docs/ai/ore-genesis.md).
     */
    private void remelt(Reservoir r) {
        if (r.holdState) return;
        for (int c = 0; c < r.cellCount; c++) {
            MagmaCells.Section sec = r.sections[c];
            if (sec.ore == null) continue;
            OreCell cell = sec.ore.remove(r.cells[c]);
            if (cell == null) continue;
            if (sec.ore.isEmpty()) sec.ore = null;
            MetalPhase sulfide = cell.sulfide.take(cell.unwrittenShare(true)), oxide = cell.oxide.take(cell.unwrittenShare(false));
            Segregation.redissolve(r, r.lithostaticPa, sulfide, oxide);
            cells.touch(sec);
        }
    }

    /**
     * Turns settled crystals into cumulate: the lowest pool cells become mush at the packing
     * fraction, poorer in silica than the pool by what their extra crystals lack, and the pool
     * keeps the rest. Volume, silica and volatiles are conserved between the two.
     */
    void settle(Reservoir r, double deficitWt) {
        double phi = Math.clamp(r.magma.crystalFraction(), 0, Magma.MAX_PACKING), extra = Magma.MAX_PACKING - phi;
        if (!(extra > 0.01)) return;
        int[] at = new int[3];
        boolean any = false;
        // the lowest cells first; one pass finds the floor level still in the pool
        while (r.volumeM3 > 0) {
            int lowest = -1, lowestY = Integer.MAX_VALUE;
            for (int c = 0; c < r.cellCount; c++) {
                MagmaCells.Section sec = r.sections[c];
                int i = r.cells[c];
                if ((sec.flags[i] & MagmaCells.CUMULATE) != 0) continue;
                int y = (Keys.sectionY(sec.key) << 4) + i / sec.domain.grid.layer;
                if (y < lowestY) {
                    lowestY = y;
                    lowest = c;
                }
            }
            if (lowest < 0) break;
            MagmaCells.Section sec = r.sections[lowest];
            int i = r.cells[lowest];
            ReservoirFinder.position(r, lowest, at);
            double v = sec.m[i] * sec.domain.grid.volumeM3(at[1]);
            if (r.settledM3 < extra * v || !(r.volumeM3 - v > 0)) break;
            r.settledM3 -= extra * v;
            Magma pool = r.magma;
            double cellSilica = pool.silicaWt() - extra * deficitWt, keep = (1 - Magma.MAX_PACKING) / (1 - phi);
            sec.silica[i] = (float) cellSilica;
            sec.h2o[i] = (float) (pool.waterWt() * keep);
            sec.co2[i] = (float) (pool.co2Wt() * keep);
            sec.sulfur[i] = (float) (pool.sulfurWt() * keep);
            double rest = r.volumeM3 - v;
            Magma.Metals[] split = cumulate(pool, r.volumeM3, v);
            sec.setMetals(i, split[0]);
            sec.flags[i] = (byte) ((sec.flags[i] | MagmaCells.CUMULATE) & ~MagmaCells.POOLED);
            r.magma = new Magma((pool.silicaWt() * r.volumeM3 - cellSilica * v) / rest, pool.temperatureC(),
                    (pool.waterWt() * r.volumeM3 - sec.h2o[i] * v) / rest, (pool.co2Wt() * r.volumeM3 - sec.co2[i] * v) / rest,
                    (pool.sulfurWt() * r.volumeM3 - sec.sulfur[i] * v) / rest, pool.crystalFraction(), split[1]);
            r.volumeM3 = rest;
            cells.touch(sec);
            any = true;
        }
        if (any) {
            cells.membershipChanged = true;
            r.changed();
        }
    }

    /**
     * The metals of a cumulate cell of {@code v} m³ settled from a pool of {@code poolM3}, and of the
     * pool that is left: [cell, pool]. The cell is mush at the packing fraction: crystals at D times
     * the melt, and melt between them (Partition). The pool is debited by mass balance. Pt + Pd, Cl
     * and F, which the cells do not keep, stay in the pool: Pt + Pd go to a cumulate only through
     * sulfide, and the Cl and F of the melt between the crystals are left out (flagged). MgO leaves the pool
     * by its D but is not kept by the cell.
     */
    static Magma.Metals[] cumulate(Magma pool, double poolM3, double v) {
        Magma.Metals x = pool.metals();
        double[] d = Partition.cumulate(pool);
        double phi = pool.crystalFraction(), rest = poolM3 - v;
        double[] bulk = {x.feoWt(), x.niPpm(), x.crPpm(), x.cuPpm(), x.auPpb(), x.mgoWt()}, cell = new double[6], left = new double[6];
        for (int k = 0; k < 6; k++) {
            double c = Partition.melt(bulk[k], phi, d[k]) * (Magma.MAX_PACKING * d[k] + 1 - Magma.MAX_PACKING);
            cell[k] = Math.min(c, bulk[k] * poolM3 / v);
            left[k] = Math.max(0, (bulk[k] * poolM3 - cell[k] * v) / rest);
        }
        Magma.Metals inCell = new Magma.Metals(cell[0], cell[5], cell[1], cell[2], cell[3], cell[4], 0, 0, 0, x.fo2Dfmq());
        Magma.Metals inPool = new Magma.Metals(left[0], left[5], left[1], left[2], left[3], left[4], x.pgePpb() * poolM3 / rest,
                x.clWt() * poolM3 / rest, x.fWt() * poolM3 / rest, x.fo2Dfmq());
        return new Magma.Metals[] {inCell, inPool};
    }

    @Override
    public void blockChanged(int x, int y, int z) {}

    @Override
    public void sectionObserved(long sectionKey, byte[] kinds4096) {
        int sx = Keys.sectionX(sectionKey), sz = Keys.sectionZ(sectionKey);
        for (int i = 0; i < volcanoes.size(); i++) {
            Plumbing p = volcanoes.get(i);
            if (p.site.x >> 4 != sx || p.site.z >> 4 != sz) continue;
            byte[] run = new byte[16];
            for (int y = 0; y < 16; y++) run[y] = kinds4096[Keys.local(p.site.x, y, p.site.z)];
            p.observed(Keys.sectionY(sectionKey), run);
        }
    }

    @Override
    public void sectionUnloaded(long sectionKey) {}

    @Override
    public void beforeSave() {
        finishSteps(StepBudget.unlimited());
        // a coarse sprint writing its column back is saved as it stands, with the cursor that writes the rest (Plumbing.toJson)
        for (int i = 0; i < volcanoes.size(); i++) volcanoes.get(i).beforeSave();
        cells.beforeSave();
        deformation.beforeSave();
        written.beforeSave();
    }

    private boolean midStep() {
        for (int i = 0; i < volcanoes.size(); i++) if (volcanoes.get(i).midStep()) return true;
        return false;
    }

    /** Takes the rest of the volcanoes' steps whose conduits were cut, within the budget; true once none is under way. */
    private boolean finishSteps(StepBudget budget) {
        boolean done = true;
        for (int i = 0; i < volcanoes.size(); i++) done &= volcanoes.get(i).finishStep(budget);
        return done;
    }

    /**
     * {@link #beforeSave()} with the volcanoes' steps under way finished and the sources the deformation
     * still adds row by row added, within the budget, first.
     */
    @Override
    public boolean beforeSave(StepBudget budget) {
        if (!finishSteps(budget) || !cells.beforeSave(budget)) return false;
        deformation.drain(budget);
        if (deformation.pendingSources() > 0) return false;
        beforeSave();
        return true;
    }

    /** Active: cells of molten magma. Sleeping: the other cells that hold magma or a sheet. */
    @Override
    public EngineStats stats() {
        int moltenCells = cells.cellsMolten();
        return new EngineStats(0, 0, moltenCells, Math.max(0, cells.cellsUsed() - moltenCells), lagS, 0, 0, 0);
    }

    /** Times a dike was due anywhere in the world and the cap on molten dikes (or a hold) kept the pressure in its body. */
    public long dikeCapHits() {
        long hits = 0;
        for (Plumbing p : volcanoes) hits += p.dikeCapHits;
        return hits;
    }

    public long sectionsEvolved() {
        return sectionsEvolved;
    }

    public long relabels() {
        return finder.relabels;
    }
}
