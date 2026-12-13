package me.alex4386.typhon.core.plumbing;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import me.alex4386.typhon.core.field.CellGrid;
import me.alex4386.typhon.core.field.IgneousRock;
import me.alex4386.typhon.core.field.PhaseModel;
import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.heat.HeatField;
import me.alex4386.typhon.core.heat.HeatSection;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.store.LayerStore;
import me.alex4386.typhon.core.store.WorldStore;

import java.util.ArrayList;

/**
 * The resolved magma of a world: per cell of the heat field's sections the volume fraction that is
 * magma (molten, mush or frozen to plutonic rock) and its bulk composition. The enthalpy of that
 * magma is the heat field's: one field, one temperature. Sparse: a section exists only where magma
 * is or rock may be melting next to it.
 */
public final class MagmaCells {
    /** The cell's magma is below lock-up and may belong to a reservoir (set at lock-up − 0.05, cleared at lock-up). */
    public static final byte MOLTEN = 1;
    /** The cell's magma is below its solidus: plutonic rock. */
    public static final byte FROZEN = 2;
    /** Settled crystals at the packing fraction: mush whatever the temperature says, until it freezes. */
    public static final byte CUMULATE = 4;
    /** A conduit crosses the cell (its cross-section is in {@code sheetM}). */
    public static final byte CONDUIT = 8;
    /** Member of a reservoir whose interior convects and is held as one pool. */
    public static final byte POOLED = 16;
    /** The rock of the cell passed the aureole grade and its blocks are still to be baked. */
    public static final byte BAKE_DUE = 32;
    /** The blocks of the cell were baked: it is not done twice. */
    public static final byte BAKED = 64;
    /** A mixed cell counts as magma from this volume fraction: the majority rule. */
    public static final double MAJORITY = 0.5;
    /** Numerical hysteresis of reservoir membership, in crystal fraction. */
    public static final double HYSTERESIS = 0.05;

    /** The magma state of one 16³ section, in the cells of the heat section there. */
    public static final class Section {
        public final long key;
        public final ScaleDomain domain;
        /** Volume fraction of resolved magma, 0..1. */
        public final float[] m;
        /** Bulk composition of that magma (wt%). */
        public final float[] silica, h2o, co2, sulfur;
        /**
         * The metals of that magma that are kept per cell: FeO (wt%), Ni, Cr, Cu (ppm), Au (ppb). MgO,
         * Cl, Pt + Pd and fO2 are the body's ({@link Reservoir#magma}), or the site supply's where the
         * cell belongs to no body.
         */
        public final float[] feo, ni, cr, cu, au;
        /** Volume fraction held by thin sheets crossing the cell (display and booking only). */
        public final float[] sheetM;
        /** Highest melt fraction the rock part of the cell reached: what of it has joined the magma. */
        public final float[] melted;
        /** Volume fraction that froze through and is not written to the world as plutonic rock yet (block expression). */
        public final float[] pluton;
        /**
         * What block expression has drawn in this section, one bit per block at index {@code Keys.local}; null until used.
         * {@code shown}: blocks written for the cells' magma; {@code mush}: those of them that are magma blocks, not lava.
         * {@code sheet} and {@code sheetMush}: the same for the display blocks of dikes, sills, conduits and cavity flows.
         */
        public long[] shown, mush, sheet, sheetMush;
        /** Changed since block expression last looked. */
        public boolean expressDirty;
        /** Id of the reservoir the cell belongs to, or 0. */
        public final short[] body;
        public final byte[] flags;
        /**
         * Grain class of the body the cell's magma last belonged to, as 1 + {@link IgneousRock.Grain#ordinal};
         * 0 where it never belonged to one ({@link #grain}).
         */
        public final byte[] grain;
        /**
         * Per block, for the display blocks of sheets ({@code sheet}): the SiO2 (wt%) and grain class
         * (as {@link #grain}) of the sheet that last wanted the block, what it freezes to, and the axis
         * its columns grow along ({@code HostWorld.AXIS_*}). Null until used.
         */
        public float[] sheetSilica;
        public byte[] sheetGrain, sheetAxis;
        /** {@code ore.cells}: the ore booked to cells of this section, by cell index ({@link OreCell}); null while there is none. */
        public Int2ObjectOpenHashMap<OreCell> ore;
        /** The heat field's clock for this section when its cells were last looked at. */
        double seenStepS = Double.NaN;
        /** Cells with magma or a sheet, and cells that are reservoir members as of the last look. */
        int used, molten;
        MagmaLayer.Region region;
        /** Scratch of the labelling. */
        short[] label;
        /** The labelling the scratch belongs to. */
        int labelGen;

        Section(long key, ScaleDomain domain) {
            this.key = key;
            this.domain = domain;
            int n = domain.grid.cellsPerSection();
            m = new float[n];
            silica = new float[n];
            h2o = new float[n];
            co2 = new float[n];
            sulfur = new float[n];
            feo = new float[n];
            ni = new float[n];
            cr = new float[n];
            cu = new float[n];
            au = new float[n];
            sheetM = new float[n];
            melted = new float[n];
            pluton = new float[n];
            body = new short[n];
            flags = new byte[n];
            grain = new byte[n];
        }

        /** A copy of what a save writes (the arrays and masks; not the ore, which the save takes as bytes): for the store's writer. */
        Section(Section o) {
            key = o.key;
            domain = o.domain;
            m = o.m.clone();
            silica = o.silica.clone();
            h2o = o.h2o.clone();
            co2 = o.co2.clone();
            sulfur = o.sulfur.clone();
            feo = o.feo.clone();
            ni = o.ni.clone();
            cr = o.cr.clone();
            cu = o.cu.clone();
            au = o.au.clone();
            sheetM = o.sheetM.clone();
            melted = o.melted.clone();
            pluton = o.pluton.clone();
            body = o.body.clone();
            flags = o.flags.clone();
            grain = o.grain.clone();
            shown = o.shown != null ? o.shown.clone() : null;
            mush = o.mush != null ? o.mush.clone() : null;
            sheet = o.sheet != null ? o.sheet.clone() : null;
            sheetMush = o.sheetMush != null ? o.sheetMush.clone() : null;
            sheetSilica = o.sheetSilica != null ? o.sheetSilica.clone() : null;
            sheetGrain = o.sheetGrain != null ? o.sheetGrain.clone() : null;
            sheetAxis = o.sheetAxis != null ? o.sheetAxis.clone() : null;
        }

        public boolean member(int i) {
            return m[i] >= MAJORITY && (flags[i] & (MOLTEN | FROZEN | CUMULATE)) == MOLTEN;
        }

        /** The cell's metals: its own five, the rest from {@code body} (the body's or the site supply's). */
        public Magma.Metals metals(int i, Magma.Metals body) {
            return body.withCellMetals(feo[i], ni[i], cr[i], cu[i], au[i]);
        }

        /** Sets the cell's five metals. */
        public void setMetals(int i, Magma.Metals m) {
            feo[i] = (float) m.feoWt();
            ni[i] = (float) m.niPpm();
            cr[i] = (float) m.crPpm();
            cu[i] = (float) m.cuPpm();
            au[i] = (float) m.auPpb();
        }

        /** Mixes {@code put} of magma carrying {@code m} into {@code was} of the cell's own (any units; {@code now} = was + put). */
        void mixMetals(int i, double was, Magma.Metals m, double put, double now) {
            feo[i] = (float) ((feo[i] * was + m.feoWt() * put) / now);
            ni[i] = (float) ((ni[i] * was + m.niPpm() * put) / now);
            cr[i] = (float) ((cr[i] * was + m.crPpm() * put) / now);
            cu[i] = (float) ((cu[i] * was + m.cuPpm() * put) / now);
            au[i] = (float) ((au[i] * was + m.auPpb() * put) / now);
        }
    }

    final HeatField heat;
    private final HeatField.DomainAt domainAt;
    private final LayerStore<MagmaLayer.Region> layer;
    private final me.alex4386.typhon.core.field.Domains domains;
    final Long2ObjectOpenHashMap<Section> sections = new Long2ObjectOpenHashMap<>();
    private final ArrayList<MagmaLayer.Region> regions = new ArrayList<>();
    private final Long2ObjectOpenHashMap<MagmaLayer.Region> byRegion = new Long2ObjectOpenHashMap<>();
    /** Sections to be looked at by the next evolve: their heat stepped, or their cells changed. */
    final it.unimi.dsi.fastutil.longs.LongOpenHashSet due = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();

    /** The section is looked at with the next evolve, whatever the heat field did. */
    void due(Section sec) {
        sec.seenStepS = Double.NaN;
        due.add(sec.key);
    }

    /** Set when a cell joined or left the set of reservoir cells: the labelling is stale. */
    boolean membershipChanged;
    /** Rock volume displaced by intruded magma since it was last taken (m³), with where: the deformation books it. */
    public interface Displaced {
        void at(int x, int y, int z, double volumeM3);
    }

    Displaced displaced = (x, y, z, v) -> {};
    /** Heat the last {@link #remove} took out of the ground with the magma (J). */
    public double lastTakenJ;
    /**
     * Enthalpy (J, from 0 °C) of the rock that the last {@link #intrude} pushed aside, at the
     * temperature of the cells it entered, and of the rock at its background that closes in where the
     * last {@link #remove} took magma out: with these the plumbing's energy books close against the field.
     */
    public double lastDisplacedJ, lastRefilledJ;
    private long lastKey;
    private Section last;

    public MagmaCells(HeatField heat, HeatField.DomainAt domainAt, me.alex4386.typhon.core.field.Domains domains, WorldStore store) {
        this.heat = heat;
        this.domainAt = domainAt;
        this.domains = domains;
        MagmaLayer magmaLayer = new MagmaLayer(domains);
        layer = store == null ? LayerStore.inMemory(magmaLayer) : store.layer(magmaLayer);
    }

    /**
     * Takes up everything stored: magma is small against a world, and stays in memory. Call once the
     * world's domains are read, which the sections name.
     */
    public void load() {
        for (long key : layer.stored()) if (!byRegion.containsKey(key)) adopt(key, layer.region(key));
    }

    private void adopt(long key, MagmaLayer.Region region) {
        byRegion.put(key, region);
        regions.add(region);
        for (Section sec : region.sections.values()) {
            domains.retain(sec.domain); // a domain row stays for as long as magma refers to it
            sec.region = region;
            sections.put(sec.key, sec);
            due.add(sec.key);
        }
    }

    /** The code a grain class is kept as in {@link Section#grain} and {@link Section#sheetGrain}. */
    public static byte grainCode(IgneousRock.Grain grain) {
        return (byte) (1 + grain.ordinal());
    }

    /**
     * The grain class a frozen cell is written with: that of the body its magma last belonged to, or,
     * where it belonged to none, that of a body no larger than the cell (half its shortest edge).
     */
    public static IgneousRock.Grain grain(Section sec, int i, int y) {
        int code = sec.grain[i];
        if (code > 0) return IgneousRock.Grain.values()[code - 1];
        CellGrid grid = sec.domain.grid;
        return IgneousRock.grain(0.5 * Math.min(grid.dxM(), grid.dyM(y)));
    }

    /** The grain class of a reservoir: by its half-thickness, half its height or breadth, whichever is less. */
    static IgneousRock.Grain grain(Reservoir r) {
        return IgneousRock.grain(0.5 * Math.min(r.heightM(), r.breadthM()));
    }

    /** The law the field steps a magma of this silica with: the volcanic kind of the same range. */
    public static BlockKind law(double silicaWt) {
        return PhaseModel.plutonic(silicaWt).volcanic;
    }

    /** Volumetric enthalpy of a magma (J/m³ from 0 °C) by the law of its kind: what its cells hold in the heat field. */
    public double enthalpyJPerM3(Magma magma) {
        return heat.enthalpyJPerM3(law(magma.silicaWt()), magma.temperatureC());
    }

    /** The geometry cells at a column are in, or null where the world has none. */
    public ScaleDomain domainAt(int x, int z) {
        return domainAt.at(x, z);
    }

    public Section section(long key) {
        if (last != null && lastKey == key) return last;
        Section sec = sections.get(key);
        if (sec != null) {
            last = sec;
            lastKey = key;
        }
        return sec;
    }

    public Section sectionAt(int x, int y, int z) {
        return section(Keys.sectionOf(x, y, z));
    }

    /** The section there, made if the heat field can hold one. */
    Section ensure(int x, int y, int z) {
        long key = Keys.sectionOf(x, y, z);
        Section sec = section(key);
        if (sec != null) return sec;
        ScaleDomain domain = domainAt.at(x, z);
        if (domain == null) return null;
        HeatSection heatSection = heat.claim(key, domain);
        if (heatSection == null) return null;
        sec = new Section(key, heatSection.domain);
        long regionKey = Keys.regionOfSection(key);
        MagmaLayer.Region region = byRegion.get(regionKey);
        if (region == null) adopt(regionKey, region = layer.region(regionKey));
        region.sections.put(Keys.sectionInRegion(key), sec);
        domains.retain(sec.domain);
        sec.region = region;
        sections.put(key, sec);
        due.add(key);
        return sec;
    }

    /** Sections changed since block expression took the list: each once. */
    public final ArrayList<Section> changed = new ArrayList<>();

    /** The section's saved state changed without anything for expression to compare. */
    public void dirty(Section sec) {
        sec.region.dirty = true;
    }

    public void touch(Section sec) {
        sec.region.dirty = true;
        if (!sec.expressDirty) {
            sec.expressDirty = true;
            changed.add(sec);
        }
    }

    /** The section there, made if the heat field can hold one: for block expression, which keeps what it drew with the cells. */
    public Section sectionFor(int x, int y, int z) {
        return ensure(x, y, z);
    }

    /** The law the field keeps for a cell that is mostly magma, whatever blocks an observation finds there; −1: none. */
    public int lawOf(long sectionKey, int cell) {
        Section sec = section(sectionKey);
        return sec != null && sec.m[cell] >= MAJORITY ? law(sec.silica[cell]).ordinal() : -1;
    }

    public int sectionCount() {
        return sections.size();
    }

    /** The sections whose region comes within {@code range} blocks of x, z: one test per region, then its sections. */
    public void sectionsNear(double x, double z, double range, java.util.function.Consumer<Section> each) {
        for (MagmaLayer.Region region : regions) {
            if (!regionNear(region.key, x, z, range)) continue;
            for (Section sec : region.sections.values()) each.accept(sec);
        }
    }

    /** Whether a region's column (256 blocks square) comes within {@code range} of x, z horizontally. */
    private static boolean regionNear(long key, double x, double z, double range) {
        int x0 = Keys.regionX(key) << Keys.REGION_SHIFT, z0 = Keys.regionZ(key) << Keys.REGION_SHIFT;
        double dx = Math.clamp(x, x0, x0 + (1 << Keys.REGION_SHIFT)) - x, dz = Math.clamp(z, z0, z0 + (1 << Keys.REGION_SHIFT)) - z;
        return dx * dx + dz * dz <= range * range;
    }

    public Iterable<Section> sections() {
        return sections.values();
    }

    /** Volume fraction of resolved magma in the cell of a block. */
    public double m(int x, int y, int z) {
        Section sec = sectionAt(x, y, z);
        return sec == null ? 0 : sec.m[sec.domain.grid.cell(x, y, z)];
    }

    public int body(int x, int y, int z) {
        Section sec = sectionAt(x, y, z);
        return sec == null ? 0 : sec.body[sec.domain.grid.cell(x, y, z)] & 0xffff;
    }

    public int flags(int x, int y, int z) {
        Section sec = sectionAt(x, y, z);
        return sec == null ? 0 : sec.flags[sec.domain.grid.cell(x, y, z)];
    }

    public double silicaWt(int x, int y, int z) {
        Section sec = sectionAt(x, y, z);
        return sec == null ? Double.NaN : sec.m[sec.domain.grid.cell(x, y, z)] > 0 ? sec.silica[sec.domain.grid.cell(x, y, z)] : Double.NaN;
    }

    /** Crystal fraction of the magma in the cell of a block at the field's temperature; NaN where there is none. */
    public double crystalFraction(int x, int y, int z) {
        Section sec = sectionAt(x, y, z);
        if (sec == null) return Double.NaN;
        int i = sec.domain.grid.cell(x, y, z);
        if (!(sec.m[i] > 0)) return Double.NaN;
        if ((sec.flags[i] & CUMULATE) != 0) return Math.max(Magma.MAX_PACKING, 1 - PhaseModel.meltFraction(heat.temperatureC(x, y, z), sec.silica[i], sec.h2o[i]));
        return 1 - PhaseModel.meltFraction(heat.temperatureC(x, y, z), sec.silica[i], sec.h2o[i]);
    }

    /**
     * Puts magma into the cell of a block: the volume fills what the cell has free, composition and
     * volatiles mix by volume, and the heat field receives the magma's enthalpy above what the cell
     * holds. What does not fit goes into the cell above, and so on up to {@code topY}; the displaced
     * rock is booked as deformation (the column is not moved).
     *
     * @return the volume that found no room (m³)
     */
    public double intrude(int x, int y, int z, double volumeM3, Magma magma, int topY) {
        double left = volumeM3;
        lastDisplacedJ = 0;
        for (; left > 0 && y <= topY; y++) {
            Section sec = ensure(x, y, z);
            if (sec == null) break;
            CellGrid grid = sec.domain.grid;
            int i = grid.cell(x, y, z);
            double cell = grid.volumeM3(y), free = (1 - sec.m[i]) * cell;
            double put = Math.min(left, free);
            if (!(put > 0)) continue;
            double was = sec.m[i] * cell;
            // the share is a float: book what it holds, not what was asked (a small step into a full cell rounds away)
            float share = (float) Math.min(1, (was + put) / cell);
            if (share * (double) cell - was > left) share = Math.nextDown(share);
            put = share * (double) cell - was;
            if (!(put > 0)) continue;
            double now = was + put;
            double cellC = heat.temperatureC(x, y, z);
            BlockKind law = law(magma.silicaWt());
            sec.silica[i] = (float) ((sec.silica[i] * was + magma.silicaWt() * put) / now);
            sec.h2o[i] = (float) ((sec.h2o[i] * was + magma.waterWt() * put) / now);
            sec.co2[i] = (float) ((sec.co2[i] * was + magma.co2Wt() * put) / now);
            sec.sulfur[i] = (float) ((sec.sulfur[i] * was + magma.sulfurWt() * put) / now);
            sec.mixMetals(i, was, magma.metals(), put, now);
            if (sec.m[i] == 0 && sec.sheetM[i] == 0) sec.used++;
            boolean wasMajority = sec.m[i] >= MAJORITY;
            sec.pluton[i] = 0; // molten again: what waited to be written as rock is magma
            sec.m[i] = share;
            // the cell takes the magma's law (at the temperature it has) before the magma's heat is added by that law
            if (!wasMajority && sec.m[i] >= MAJORITY) heat.material(x, y, z, law(sec.silica[i]));
            heat.addJ(x, y, z, put * (heat.enthalpyJPerM3(law, magma.temperatureC()) - heat.enthalpyJPerM3(law, cellC)));
            lastDisplacedJ += put * heat.enthalpyJPerM3(law, cellC);
            due(sec); // looked at with the next step
            displaced.at(x, y, z, put);
            touch(sec);
            left -= put;
        }
        return left;
    }

    /**
     * Sets the bulk composition of the magma a cell holds (SiO2, H2O, CO2, S), its volume as it is:
     * a coarse sprint's column mixed it as a whole. A cell of the majority takes the law of its new
     * silica, at the temperature it has. The metals stay the cell's.
     */
    public void composition(int x, int y, int z, Magma magma) {
        Section sec = sectionAt(x, y, z);
        if (sec == null) return;
        int i = sec.domain.grid.cell(x, y, z);
        if (!(sec.m[i] > 0)) return;
        sec.silica[i] = (float) magma.silicaWt();
        sec.h2o[i] = (float) magma.waterWt();
        sec.co2[i] = (float) magma.co2Wt();
        sec.sulfur[i] = (float) magma.sulfurWt();
        if (sec.m[i] >= MAJORITY) {
            BlockKind law = law(sec.silica[i]);
            if (heat.material(x, y, z) != law) heat.material(x, y, z, law);
        }
        due(sec);
        touch(sec);
    }

    /**
     * Takes magma out of the cell of a block (an eruption drew the body down, a player bucketed it).
     * The magma takes its heat above the cell's background with it (booked as taken out of the
     * ground), and what the rock part of the cell has of melt is counted as melted already, so the
     * heat left behind is not taken for new melt.
     *
     * @return the volume removed (m³)
     */
    public double remove(int x, int y, int z, double volumeM3) {
        lastTakenJ = lastRefilledJ = 0;
        Section sec = sectionAt(x, y, z);
        if (sec == null) return 0;
        CellGrid grid = sec.domain.grid;
        int i = grid.cell(x, y, z);
        double cell = grid.volumeM3(y), take = Math.min(volumeM3, sec.m[i] * cell);
        if (!(take > 0)) return 0;
        // the share is a float: book what leaves it, the rounding and a remnant cleared below 1e-6 included
        float share = (float) Math.max(0, sec.m[i] - take / cell);
        if (share < 1e-6f) share = 0;
        take = (sec.m[i] - (double) share) * cell;
        if (!(take > 0)) return 0;
        BlockKind law = heat.material(x, y, z);
        if (law != null) {
            double temperature = heat.temperatureC(x, y, z), background = heat.backgroundC(x, y, z);
            double joules = take * (heat.enthalpyJPerM3(law, temperature) - heat.enthalpyJPerM3(law, background));
            heat.takeJ(x, y, z, joules);
            lastTakenJ = joules;
            lastRefilledJ = take * heat.enthalpyJPerM3(law, background);
            double left = heat.temperatureC(x, y, z);
            int k = law.ordinal();
            double melt = left > heat.rockSolidusC(k) ? PhaseModel.meltFraction(left, heat.silicaWt(k), heat.waterWt(k)) : 0;
            sec.melted[i] = (float) Math.max(sec.melted[i], melt);
        } else {
            lastTakenJ = lastRefilledJ = 0;
        }
        boolean wasMember = sec.member(i);
        sec.m[i] = share;
        if (share == 0) {
            sec.flags[i] &= ~(MOLTEN | FROZEN | CUMULATE | POOLED);
            if (sec.sheetM[i] == 0) sec.used--;
        }
        if (wasMember && !sec.member(i)) membershipChanged = true;
        displaced.at(x, y, z, -take);
        touch(sec);
        return take;
    }

    /** Adds to (or takes from) the share of a cell that thin sheets or a conduit hold. */
    public void sheet(int x, int y, int z, double fraction, boolean conduit) {
        Section sec = fraction > 0 ? ensure(x, y, z) : sectionAt(x, y, z);
        if (sec == null) return;
        int i = sec.domain.grid.cell(x, y, z);
        boolean was = sec.m[i] > 0 || sec.sheetM[i] > 0;
        sec.sheetM[i] = (float) Math.max(0, sec.sheetM[i] + fraction);
        if (sec.sheetM[i] < 1e-6f) sec.sheetM[i] = 0;
        if (conduit) sec.flags[i] = (byte) (sec.sheetM[i] > 0 ? sec.flags[i] | CONDUIT : sec.flags[i] & ~CONDUIT);
        boolean is = sec.m[i] > 0 || sec.sheetM[i] > 0;
        if (is != was) sec.used += is ? 1 : -1;
        touch(sec);
    }

    public double sheetM(int x, int y, int z) {
        Section sec = sectionAt(x, y, z);
        return sec == null ? 0 : sec.sheetM[sec.domain.grid.cell(x, y, z)];
    }

    /** Resolved magma in the world (m³): molten, mush and plutonic. Walks every cell: for tests and reports. */
    public double volumeM3() {
        double sum = 0;
        for (Section sec : sections.values()) {
            CellGrid grid = sec.domain.grid;
            int sy = Keys.sectionY(sec.key);
            for (int j = 0; j < 16; j++) {
                double layer = 0;
                for (int i = j * grid.layer, end = i + grid.layer; i < end; i++) layer += sec.m[i];
                sum += layer * grid.volumeM3((sy << 4) + j);
            }
        }
        return sum;
    }

    /** Resolved magma in the sections of one geometry (m³). */
    public double volumeM3(ScaleDomain domain) {
        double sum = 0;
        for (Section sec : sections.values()) {
            if (sec.domain != domain) continue;
            CellGrid grid = sec.domain.grid;
            int sy = Keys.sectionY(sec.key);
            for (int j = 0; j < 16; j++) {
                double layer = 0;
                for (int i = j * grid.layer, end = i + grid.layer; i < end; i++) layer += sec.m[i];
                sum += layer * grid.volumeM3((sy << 4) + j);
            }
        }
        return sum;
    }

    /** Cells that hold magma or a sheet. */
    /** Cells of molten magma as of the last look at each section (for stats). */
    public int cellsMolten() {
        int n = 0;
        for (Section sec : sections.values()) n += sec.molten;
        return n;
    }

    public int cellsUsed() {
        int n = 0;
        for (Section sec : sections.values()) n += sec.used;
        return n;
    }

    void beforeSave() {
        beforeSave(me.alex4386.typhon.core.job.StepBudget.unlimited());
    }

    /** The next region {@link #beforeSave(me.alex4386.typhon.core.job.StepBudget)} looks at. */
    private int pruneAt;

    /** Takes out the sections that hold nothing any more, region by region within the budget; true once all are looked at. */
    boolean beforeSave(me.alex4386.typhon.core.job.StepBudget budget) {
        for (; pruneAt < regions.size(); pruneAt++) {
            if (budget.spent()) return false;
            MagmaLayer.Region region = regions.get(pruneAt);
            if (!region.dirty) continue;
            // a look at a section's cells is some microseconds
            budget.work(4 * region.sections.size());
            region.dirty = false;
            // a section that holds nothing any more is not kept
            for (var it = region.sections.int2ObjectEntrySet().iterator(); it.hasNext(); ) {
                Section sec = it.next().getValue();
                if (sec.used > 0 || holdsMelt(sec) || drawn(sec)) continue;
                it.remove();
                domains.release(sec.domain);
                sections.remove(sec.key);
                due.remove(sec.key);
                if (last == sec) last = null;
            }
            layer.markDirty(region.key);
        }
        pruneAt = 0;
        return true;
    }

    /** Whether block expression still keeps something with the section: blocks it drew, rock to write, cells to bake, booked ore. */
    private static boolean drawn(Section sec) {
        if (any(sec.shown) || any(sec.sheet)) return true;
        for (float f : sec.pluton) if (f > 0) return true;
        for (byte f : sec.flags) if ((f & (BAKE_DUE | BAKED)) != 0) return true;
        return sec.ore != null && !sec.ore.isEmpty(); // the ledger is never pruned while it holds anything
    }

    private static boolean any(long[] bits) {
        if (bits != null) for (long b : bits) if (b != 0) return true;
        return false;
    }

    private static boolean holdsMelt(Section sec) {
        for (float f : sec.melted) if (f > 0) return true;
        return false;
    }
}
