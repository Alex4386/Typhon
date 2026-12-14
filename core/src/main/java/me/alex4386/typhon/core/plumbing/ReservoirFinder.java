package me.alex4386.typhon.core.plumbing;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.field.CellGrid;
import me.alex4386.typhon.core.field.PhaseModel;
import me.alex4386.typhon.core.heat.HeatField;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.Keys;

import java.util.ArrayList;
import java.util.List;

/**
 * Finds the reservoirs: the connected components (6 neighbours) of cells that are mostly magma and
 * below lock-up. Labelling runs only when a cell joined or left that set, as one flood fill over
 * the member cells; a component keeps the id most of its cells had before, so a reservoir keeps its
 * identity (and its pressure) while it grows, shrinks, merges or splits.
 */
final class ReservoirFinder {
    private final MagmaCells cells;
    private final HeatField heat;
    private final Int2ObjectOpenHashMap<Reservoir> byId = new Int2ObjectOpenHashMap<>();
    final ArrayList<Reservoir> reservoirs = new ArrayList<>();
    private int nextId = 1;
    long relabels, cellsLabelled;
    /** Id of each reservoir the last relabels removed, to the id of the one most of its cells joined; read and cleared by the world's step. */
    final Int2IntOpenHashMap heirs = new Int2IntOpenHashMap();
    /** Reservoirs the last relabels removed that merged into none and left floor masses; read and cleared by the world's step. */
    final ArrayList<Reservoir> ended = new ArrayList<>();

    ReservoirFinder(MagmaCells cells) {
        this.cells = cells;
        this.heat = cells.heat;
    }

    Reservoir byId(int id) {
        return byId.get(id);
    }

    /**
     * Magma arriving in a reservoir: its volume and composition go to the pool, and the heat it holds
     * above the same volume at the pool's temperature (latent heat included) waits in
     * {@link Reservoir#pendingJ} for the next refresh to put it into the cells.
     */
    void recharge(Reservoir to, double m3, Magma in) {
        if (!(m3 > 0)) return;
        boolean held = to.holdPressurePa == to.holdPressurePa;
        if (!held && !to.holdState) {
            BlockKind law = MagmaCells.law(in.silicaWt());
            to.pendingJ += m3 * (heat.enthalpyJPerM3(law, in.temperatureC()) - heat.enthalpyJPerM3(law, to.magma.temperatureC()));
        }
        to.give(m3, in);
        to.stale = true;
    }

    /**
     * Magma arriving in place of the same volume that just left (a manual eruption's influx): its
     * composition and heat mix into the pool as recharge does, and the volume stays.
     */
    void replace(Reservoir to, double m3, Magma in) {
        if (!(m3 > 0) || to.holdState) return;
        // what came in replaces pool magma: at most the whole pool is flushed
        double pool = to.volumeM3 + Math.max(0, to.excessM3), v = Math.min(m3, pool);
        if (to.volumeM3 > 0) {
            // the heat of the cells and what waits for them, less the share that left, plus what came in
            double share = Math.min(1, m3 / to.volumeM3);
            BlockKind law = MagmaCells.law(in.silicaWt());
            to.pendingJ = to.pendingJ * (1 - share)
                    + share * to.volumeM3 * (heat.enthalpyJPerM3(law, in.temperatureC()) - heat.enthalpyJPerM3(law, to.magma.temperatureC()));
        }
        to.magma = Reservoir.blend(to.magma, pool - v, in, v);
        to.changed();
        to.stale = true;
    }

    /** Drops a reservoir whose state a volcano's file is about to replace. */
    void forget(Reservoir r) {
        byId.remove(r.id);
        reservoirs.remove(r);
        cells.membershipChanged = true;
    }

    /** A reservoir read from a volcano's file: it takes up its cells at the first labelling. */
    void restore(Reservoir r) {
        byId.put(r.id, r);
        reservoirs.add(r);
        nextId = Math.max(nextId, r.id + 1);
    }

    private static final int[] DX = {-1, 1, 0, 0, 0, 0}, DY = {0, 0, -1, 1, 0, 0}, DZ = {0, 0, 0, 0, -1, 1};

    /**
     * A labelling in progress. The flood fill goes a budget's worth of cells per call: the scan over
     * the sections as they were when it began, then the cells the open component reaches. Labels go
     * to a scratch array ({@code Section.label}, cleared per section when the job first touches it),
     * so the reservoirs and the cells' body ids stay as they are until the whole fill is done and is
     * taken over in one call ({@link #commit}).
     */
    private final class Labelling {
        final MagmaCells.Section[] secs;
        final int gen;
        int si, i0;
        final ArrayList<IntArrayList> indices = new ArrayList<>();
        final ArrayList<ArrayList<MagmaCells.Section>> owners = new ArrayList<>();
        final ArrayList<Int2IntOpenHashMap> overlaps = new ArrayList<>();
        final ArrayList<MagmaCells.Section> stackSec = new ArrayList<>();
        final IntArrayList stackIdx = new IntArrayList();
        /** Cells that held a body id when the scan passed them: those no component takes are cleared on commit. */
        final ArrayList<MagmaCells.Section> oldSec = new ArrayList<>();
        final IntArrayList oldIdx = new IntArrayList();

        Labelling(int gen) {
            this.gen = gen;
            ArrayList<MagmaCells.Section> list = new ArrayList<>();
            for (MagmaCells.Section sec : cells.sections()) list.add(sec);
            secs = list.toArray(new MagmaCells.Section[0]);
        }

        short[] labels(MagmaCells.Section sec) {
            if (sec.label == null) sec.label = new short[sec.m.length];
            else if (sec.labelGen != gen) java.util.Arrays.fill(sec.label, (short) 0);
            sec.labelGen = gen;
            return sec.label;
        }

        short label(MagmaCells.Section sec, int i) {
            return sec.label == null || sec.labelGen != gen ? 0 : sec.label[i];
        }

        /** @return true once every cell is labelled */
        boolean step(StepBudget budget) {
            int least = StepBudget.SAMPLE;
            while (true) {
                if (least <= 0 && budget.spent()) return false;
                if (!stackSec.isEmpty()) {
                    // the open component spreads
                    MagmaCells.Section sec = stackSec.remove(stackSec.size() - 1);
                    int i = stackIdx.removeInt(stackIdx.size() - 1);
                    int tag = indices.size();
                    indices.get(tag - 1).add(i);
                    owners.get(tag - 1).add(sec);
                    cellsLabelled++;
                    if (sec.body[i] != 0) overlaps.get(tag - 1).addTo(sec.body[i] & 0xffff, 1);
                    CellGrid grid = sec.domain.grid;
                    int n = grid.side, j = i / grid.layer, zc = i % grid.layer / n, xc = i % n;
                    for (int d = 0; d < 6; d++) {
                        int x = xc + DX[d], y = j + DY[d], z = zc + DZ[d];
                        MagmaCells.Section nb = sec;
                        if (x < 0 || x >= n || y < 0 || y >= 16 || z < 0 || z >= n) {
                            nb = cells.section(Keys.section(Keys.sectionX(sec.key) + Math.floorDiv(x, n),
                                    Keys.sectionY(sec.key) + Math.floorDiv(y, 16), Keys.sectionZ(sec.key) + Math.floorDiv(z, n)));
                            if (nb == null || nb.domain.grid.shift != grid.shift) continue; // cells of another geometry do not join
                            x = Math.floorMod(x, n);
                            y = Math.floorMod(y, 16);
                            z = Math.floorMod(z, n);
                        }
                        int k = (y * n + z) * n + x;
                        short[] nl = labels(nb);
                        if (nl[k] != 0 || !nb.member(k)) continue;
                        nl[k] = (short) tag;
                        stackSec.add(nb);
                        stackIdx.add(k);
                    }
                    budget.work(6);
                    least -= 6;
                    continue;
                }
                if (si == secs.length) return true;
                // the scan for the next unlabelled member
                MagmaCells.Section start = secs[si];
                short[] sl = labels(start);
                int i = i0++;
                if (i0 >= start.m.length) {
                    si++;
                    i0 = 0;
                }
                budget.work(1);
                least--;
                if (start.body[i] != 0) {
                    oldSec.add(start);
                    oldIdx.add(i);
                }
                if (sl[i] != 0 || !start.member(i)) continue;
                indices.add(new IntArrayList());
                owners.add(new ArrayList<>());
                overlaps.add(new Int2IntOpenHashMap());
                sl[i] = (short) indices.size();
                stackSec.add(start);
                stackIdx.add(i);
            }
        }
    }

    private Labelling labelling;
    private int labelGen;

    /** A labelling is under way. */
    boolean labelling() {
        return labelling != null;
    }

    /**
     * Labels every member cell again, in budgeted pieces: the fill goes on while the budget lasts and
     * is taken over once it is complete ({@code commit} false holds the take-over back, the fill
     * still goes on). A cell that joins or leaves while the fill is under way sets
     * {@code membershipChanged} again, and the next labelling sees it.
     *
     * @param orphaned receives the excess volume (and magma) of a reservoir that no longer exists and
     *     merged into no other: it is intruded where its roof was
     * @return true when a labelling was taken over in this call
     */
    boolean relabel(List<Reservoir> orphaned, StepBudget budget, boolean commit) {
        if (labelling == null) {
            if (!cells.membershipChanged) return false;
            cells.membershipChanged = false;
            labelling = new Labelling(++labelGen == 0 ? ++labelGen : labelGen);
        }
        if (!labelling.step(budget) || !commit) return false;
        Labelling job = labelling;
        labelling = null;
        commit(job, orphaned, budget);
        return true;
    }

    /** Labels every member cell again, in one call. */
    void relabel(List<Reservoir> orphaned) {
        cells.membershipChanged = true;
        labelling = null;
        relabel(orphaned, StepBudget.unlimited(), true);
    }

    private void commit(Labelling job, List<Reservoir> orphaned, StepBudget budget) {
        relabels++;
        ArrayList<IntArrayList> indices = job.indices;
        // a cell that left the members, or a section that went, while the fill was under way leaves its component; the
        // next labelling finds how what is left connects
        for (int c = 0; c < indices.size(); c++) {
            IntArrayList idx = indices.get(c);
            ArrayList<MagmaCells.Section> own = job.owners.get(c);
            int kept = 0;
            for (int e = 0; e < idx.size(); e++) {
                MagmaCells.Section sec = own.get(e);
                int i = idx.getInt(e);
                if (sec.member(i) && cells.section(sec.key) == sec) {
                    idx.set(kept, i);
                    own.set(kept++, sec);
                } else {
                    sec.label[i] = 0;
                    cells.membershipChanged = true;
                }
            }
            idx.size(kept);
            while (own.size() > kept) own.remove(own.size() - 1);
            budget.work(idx.size() >> 4);
        }
        // the largest components choose their ids first
        Integer[] order = new Integer[indices.size()];
        for (int c = 0; c < order.length; c++) order[c] = c;
        java.util.Arrays.sort(order, (a, b) -> indices.get(b).size() - indices.get(a).size());
        ArrayList<Int2IntOpenHashMap> overlaps = job.overlaps;
        Int2ObjectOpenHashMap<Reservoir> now = new Int2ObjectOpenHashMap<>();
        int[] idOf = new int[indices.size()];
        for (int c : order) {
            if (indices.get(c).isEmpty()) continue;
            int best = 0, most = 0;
            for (var e : overlaps.get(c).int2IntEntrySet()) {
                if (now.containsKey(e.getIntKey())) continue;
                if (e.getIntValue() > most || e.getIntValue() == most && e.getIntKey() < best) {
                    most = e.getIntValue();
                    best = e.getIntKey();
                }
            }
            Reservoir r = best == 0 ? null : byId.get(best);
            if (r == null) {
                while (nextId == 0 || nextId > 0xfffe || byId.containsKey(nextId) || now.containsKey(nextId)) nextId = nextId >= 0xfffe ? 1 : nextId + 1;
                r = best == 0 ? new Reservoir(nextId++) : new Reservoir(best);
            }
            now.put(r.id, r);
            idOf[c] = r.id;
            r.cellCount = indices.get(c).size();
            r.sections = job.owners.get(c).toArray(new MagmaCells.Section[0]);
            r.cells = indices.get(c).toIntArray();
            r.stale = true;
        }
        // a reservoir that is gone hands what it stored elastically to the one most of its cells joined
        for (Reservoir old : reservoirs) {
            if (now.containsKey(old.id)) continue;
            int heir = 0, most = 0;
            for (int c = 0; c < idOf.length; c++) {
                if (idOf[c] == 0) continue;
                int shared = overlaps.get(c).get(old.id);
                if (shared > most) {
                    most = shared;
                    heir = idOf[c];
                }
            }
            if (heir != 0) {
                heirs.put(old.id, heir);
                now.get(heir).pendingJ += old.pendingJ;
                old.pendingJ = 0;
                now.get(heir).inherit(old);
            } else if (!old.sulfide.empty() || !old.oxide.empty() || !old.sulfideSuspended.empty() || !old.oxideSuspended.empty()) {
                ended.add(old);
            }
            if (heir != 0 && old.excessM3 > 0) {
                recharge(now.get(heir), old.excessM3, old.magma);
            } else if (heir != 0 && old.excessM3 < 0) {
                // a body that was drawn below what its cells hold passes the deficit on
                Reservoir to = now.get(heir);
                to.excessM3 += old.excessM3;
                to.changed();
            } else if (old.excessM3 != 0) {
                orphaned.add(old);
            }
        }
        // the cells take their ids: those of the components, and 0 where a cell held an id no component took
        for (int c = 0; c < indices.size(); c++) {
            if (idOf[c] == 0) continue;
            short id = (short) idOf[c];
            IntArrayList idx = indices.get(c);
            ArrayList<MagmaCells.Section> own = job.owners.get(c);
            for (int e = 0; e < idx.size(); e++) {
                MagmaCells.Section sec = own.get(e);
                int i = idx.getInt(e);
                if (sec.body[i] != id) {
                    sec.body[i] = id;
                    cells.touch(sec);
                }
            }
            budget.work(idx.size() >> 4);
        }
        for (int e = 0; e < job.oldSec.size(); e++) {
            MagmaCells.Section sec = job.oldSec.get(e);
            int i = job.oldIdx.getInt(e);
            if (job.label(sec, i) != 0) continue;
            if (sec.body[i] != 0) {
                sec.body[i] = 0;
                cells.touch(sec);
            }
            sec.flags[i] &= ~MagmaCells.POOLED;
        }
        budget.work(job.oldSec.size() >> 4);
        byId.clear();
        reservoirs.clear();
        for (Reservoir r : now.values()) {
            byId.put(r.id, r);
            reservoirs.add(r);
        }
        reservoirs.sort((a, b) -> a.id - b.id);
    }

    /**
     * Brings a reservoir's totals up to date from its cells, and mixes a convecting one to its mean
     * (composition and temperature): the pool. O(cells of the reservoir); called when the heat field
     * has stepped its sections or its membership changed, never per tick. In one call: see
     * {@link Refreshing} for the same in budgeted pieces.
     */
    void refresh(Reservoir r, double lockUp) {
        Refreshing job = new Refreshing(r, lockUp);
        job.step(StepBudget.unlimited());
    }

    /**
     * A refresh in budgeted pieces, each pass a cursor over the reservoir's cells: the heat recharge
     * left ({@link Reservoir#pendingJ}) goes into the cells, then the totals are summed, then the
     * cells are mixed to the pool. Each cell's temperature and law are kept as summed, and the mix
     * moves each cell by the enthalpy between those and the pool's mean: so the mix makes no heat
     * however long the passes take, and a cell that conducted in between keeps what it conducted.
     * In one call this is exactly the refresh as it always was.
     */
    final class Refreshing {
        final Reservoir r;
        private final double lockUp;
        private final MagmaCells.Section[] sections;
        private final int[] cellIdx;
        private final int count;
        private int phase, c;
        private double spreadJ, total, totalB, delivered;
        private double volume, sx, sz, sm, top = Double.NEGATIVE_INFINITY, bottom = Double.POSITIVE_INFINITY;
        private double feo, ni, cr, cu, au;
        private double silica, h2o, co2, sulfur, enthalpy, minC = Double.POSITIVE_INFINITY, maxC = Double.NEGATIVE_INFINITY;
        private int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE, roofY = Integer.MIN_VALUE;
        private int floorY = Integer.MAX_VALUE, floorX, floorZ, roofX, roofZ;
        private final double[] kindVolume = new double[KINDS.length];
        /** Per cell as summed: the temperature, and the law (1 + ordinal; 0 where the field has none). */
        private double[] t;
        private byte[] law;
        private double meanC, skippedJ, mixedM3;
        private boolean mix;
        private byte grain;
        private final int[] at = new int[3];

        private static final int SPREAD_TOTAL = 0, SPREAD = 1, SUM = 2, SKIP = 3, WRITE = 4, DONE = 5;

        Refreshing(Reservoir r, double lockUp) {
            this.r = r;
            this.lockUp = lockUp;
            this.sections = r.sections;
            this.cellIdx = r.cells;
            this.count = r.cellCount;
            r.stale = false;
            roofX = r.roofX;
            roofZ = r.roofZ;
            phase = r.pendingJ != 0 && count > 0 ? SPREAD_TOTAL : SUM;
        }

        /** The reservoir's cells were labelled again since this began. */
        boolean outdated() {
            return r.sections != sections || r.cells != cellIdx;
        }

        /** The cells were written to (a mix under way): it must end before the cells are labelled again. */
        boolean mixing() {
            return phase == WRITE && mix && c > 0 || phase == SPREAD && c > 0;
        }

        /** @return true when the refresh is done */
        boolean step(StepBudget budget) {
            int least = 4;
            while (phase != DONE) {
                if (least <= 0 && budget.spent()) return false;
                if (c == count) {
                    finish(phase);
                    c = 0;
                    continue;
                }
                cell(phase, c++);
                budget.work(4);
                least--;
            }
            return true;
        }

        private void cell(int phase, int c) {
            MagmaCells.Section sec = sections[c];
            int i = cellIdx[c];
            switch (phase) {
                case SPREAD_TOTAL -> {
                    position(sections, cellIdx, c, at);
                    total += sec.m[i] * sec.domain.grid.volumeM3(at[1]);
                }
                case SPREAD -> {
                    position(sections, cellIdx, c, at);
                    double w = sec.m[i] * sec.domain.grid.volumeM3(at[1]), j = spreadJ * w / total;
                    totalB += w;
                    delivered += j;
                    heat.addJ(at[0], at[1], at[2], j);
                }
                case SUM -> sum(sec, i, c);
                case SKIP -> {
                    BlockKind kind = law[c] == 0 ? null : KINDS[law[c] - 1];
                    if (kind == null) return;
                    position(sections, cellIdx, c, at);
                    double v = sec.domain.grid.volumeM3(at[1]);
                    if (Math.abs(t[c] - meanC) > MIX_SKIP_K) mixedM3 += v;
                    else skippedJ += v * (heat.enthalpyJPerM3(kind, meanC) - heat.enthalpyJPerM3(kind, t[c]));
                }
                case WRITE -> write(sec, i, c);
                default -> {}
            }
        }

        private void sum(MagmaCells.Section sec, int i, int c) {
            CellGrid grid = sec.domain.grid;
            int n = grid.side, size = 1 << grid.shift, j = i / grid.layer;
            int x = (Keys.sectionX(sec.key) << 4) + (i % n) * size, y = (Keys.sectionY(sec.key) << 4) + j, z = (Keys.sectionZ(sec.key) << 4) + (i % grid.layer / n) * size;
            double cell = grid.volumeM3(y), v = sec.m[i] * cell, tc = heat.temperatureC(x, y, z);
            if (t == null) {
                t = new double[count];
                law = new byte[count];
            }
            t[c] = tc;
            volume += v;
            sx += v * (x + size / 2.0);
            sz += v * (z + size / 2.0);
            double elevation = sec.domain.scale.elevationM(y + 0.5);
            sm += v * elevation;
            top = Math.max(top, sec.domain.scale.elevationM(y + 1));
            bottom = Math.min(bottom, sec.domain.scale.elevationM(y));
            // a cell already mixed into the pool has the pool's composition, which changes between refreshes
            // (settling, outgassing, inflow) without the cells being rewritten
            boolean pooled = (sec.flags[i] & MagmaCells.POOLED) != 0;
            silica += v * (pooled ? r.magma.silicaWt() : sec.silica[i]);
            h2o += v * (pooled ? r.magma.waterWt() : sec.h2o[i]);
            co2 += v * (pooled ? r.magma.co2Wt() : sec.co2[i]);
            sulfur += v * (pooled ? r.magma.sulfurWt() : sec.sulfur[i]);
            Magma.Metals mt = pooled ? r.magma.metals() : sec.metals(i, r.magma.metals());
            feo += v * mt.feoWt();
            ni += v * mt.niPpm();
            cr += v * mt.crPpm();
            cu += v * mt.cuPpm();
            au += v * mt.auPpb();
            // each cell by the law the field steps it with, so mixing to the mean moves heat and makes none
            BlockKind kind = heat.material(x, y, z);
            law[c] = kind == null ? 0 : (byte) (kind.ordinal() + 1);
            if (kind == null) kind = MagmaCells.law(sec.silica[i]);
            enthalpy += cell * heat.enthalpyJPerM3(kind, tc);
            kindVolume[kind.ordinal()] += cell;
            minC = Math.min(minC, tc);
            maxC = Math.max(maxC, tc);
            minX = Math.min(minX, x);
            maxX = Math.max(maxX, x + size);
            minZ = Math.min(minZ, z);
            maxZ = Math.max(maxZ, z + size);
            if (y < floorY || y == floorY && Math.abs(x - r.centreX) + Math.abs(z - r.centreZ) < Math.abs(floorX - r.centreX) + Math.abs(floorZ - r.centreZ)) {
                floorY = y;
                floorX = x;
                floorZ = z;
            }
            if (y > roofY || y == roofY && Math.abs(x - r.centreX) + Math.abs(z - r.centreZ) < Math.abs(roofX - r.centreX) + Math.abs(roofZ - r.centreZ)) {
                roofY = y;
                roofX = x;
                roofZ = z;
            }
        }

        private void write(MagmaCells.Section sec, int i, int c) {
            sec.grain[i] = grain;
            if (!mix) return;
            // a cell within MIX_SKIP_K of the mean is not written (a write keeps its section awake); the heat it would
            // have given or taken goes to the cells that are written, by volume, so that mixing makes none
            CellGrid grid = sec.domain.grid;
            int n = grid.side, size = 1 << grid.shift;
            int x = (Keys.sectionX(sec.key) << 4) + (i % n) * size, y = (Keys.sectionY(sec.key) << 4) + i / grid.layer, z = (Keys.sectionZ(sec.key) << 4) + (i % grid.layer / n) * size;
            BlockKind kind = law[c] == 0 ? null : KINDS[law[c] - 1];
            if (Math.abs(t[c] - meanC) > MIX_SKIP_K && kind != null) {
                double joules = grid.volumeM3(y) * (heat.enthalpyJPerM3(kind, meanC) - heat.enthalpyJPerM3(kind, t[c]));
                if (mixedM3 > 0) joules += skippedJ * grid.volumeM3(y) / mixedM3;
                heat.addJ(x, y, z, joules);
                if (r.holdState && r.budget != null) r.budget.add(joules > 0 ? MagmaBudget.HELD_IN : MagmaBudget.HELD_OUT, 0, 0, Math.abs(joules), 0, 0, 0);
            }
            // the cell takes the pool's composition, and with it the pool's law (the change is booked as a material correction)
            BlockKind pool = MagmaCells.law(r.magma.silicaWt());
            if (heat.material(x, y, z) != pool && sec.m[i] >= MagmaCells.MAJORITY) heat.material(x, y, z, pool);
            sec.silica[i] = (float) r.magma.silicaWt();
            sec.h2o[i] = (float) r.magma.waterWt();
            sec.co2[i] = (float) r.magma.co2Wt();
            sec.sulfur[i] = (float) r.magma.sulfurWt();
            sec.setMetals(i, r.magma.metals());
            sec.flags[i] |= MagmaCells.POOLED;
            cells.due(sec);
        }

        private void finish(int done) {
            switch (done) {
                case SPREAD_TOTAL -> {
                    if (total > 0) {
                        // the heat recharge brought goes into the cells by their volume
                        spreadJ = r.pendingJ;
                        r.pendingJ = 0;
                        phase = SPREAD;
                    } else {
                        phase = SUM;
                    }
                }
                case SPREAD -> {
                    // cells that changed volume while the heat went in: what did not go in waits for the next refresh
                    if (totalB != total) r.pendingJ += spreadJ - delivered;
                    phase = SUM;
                }
                case SUM -> sums();
                case SKIP -> phase = WRITE;
                case WRITE -> {
                    r.changed();
                    phase = DONE;
                }
                default -> phase = DONE;
            }
        }

        private void sums() {
            r.roofX = roofX;
            r.roofZ = roofZ;
            if (!(volume > 0)) {
                r.volumeM3 = 0;
                phase = DONE;
                return;
            }
            r.roofY = roofY;
            r.floorX = floorX;
            r.floorY = floorY;
            r.floorZ = floorZ;
            r.volumeM3 = volume;
            r.centreX = sx / volume;
            r.centreZ = sz / volume;
            r.centreM = sm / volume;
            r.topM = top;
            r.bottomM = bottom;
            double block = sections[0].domain.scale.horizontalMetresPerBlock();
            r.breadthM = Math.max(maxX - minX, maxZ - minZ) * block;
            // the grain its cells freeze with, should they freeze as members of it
            grain = MagmaCells.grainCode(MagmaCells.grain(r));
            meanC = meanC(enthalpy, minC, maxC, kindVolume);
            // the elastic excess is magma of the pool, held at the pool's enthalpy: what it gains or loses as the pool changes, its cells give or take
            double excessJ = r.excessM3 != 0 ? r.excessM3 * cells.enthalpyJPerM3(r.magma) : 0;
            if (r.holdState) {
                if (r.heldC != r.heldC) r.heldC = meanC;
                meanC = r.heldC;
            } else {
                r.heldC = Double.NaN;
                silica /= volume;
                h2o /= volume;
                r.magma = new Magma(silica, meanC, h2o, co2 / volume, sulfur / volume, 1 - PhaseModel.meltFraction(meanC, silica, h2o),
                        r.magma.metals().withCellMetals(feo / volume, ni / volume, cr / volume, cu / volume, au / volume));
            }
            r.magma = r.magma.withTemperature(meanC, 1 - PhaseModel.meltFraction(meanC, r.magma.silicaWt(), r.magma.waterWt()));
            if (r.excessM3 != 0) r.pendingJ += excessJ - r.excessM3 * cells.enthalpyJPerM3(r.magma);
            r.convecting = convects(r.magma, maxC - minC, top - bottom, lockUp);
            mix = r.convecting || r.holdState;
            phase = mix && !r.holdState ? SKIP : WRITE;
        }
    }

    private static final BlockKind[] KINDS = BlockKind.values();

    /** Thermal expansion of silicate melt (1/K): 3-6e-5 for basalt to rhyolite (Lange & Carmichael 1990, verify); 5e-5 taken (flag). */
    static final double MELT_EXPANSION_PER_K = 5e-5;
    /** Thermal diffusivity of silicate melt (m²/s): about 1e-6 (Spera 2000, Encyclopedia of Volcanoes, verify). */
    static final double MELT_DIFFUSIVITY = 1e-6;
    /**
     * Critical Rayleigh number of a layer heated from below between rigid boundaries, 1708
     * (Chandrasekhar 1961): a body's roof and floor are solid rock, which the melt cannot slip along.
     */
    static final double CRITICAL_RAYLEIGH = 1708;

    /**
     * Least temperature difference (K) taken to drive a body: its cells' spread misses the cold boundary
     * layer under its roof, which a body in cooler rock always has; a closure, not a measured value (flag).
     */
    static final double MIN_DRIVING_K = 1;

    /**
     * Whether a body's interior convects and is one pool: Ra = g α ΔT L³ / (κ ν) above the critical
     * {@link #CRITICAL_RAYLEIGH}, and the pool under lock-up. The same test for the cells' bodies and the
     * coarse sprint's.
     *
     * @param rangeK the spread of its cells' temperatures (K), taken as the ΔT that drives it, at least {@link #MIN_DRIVING_K}
     * @param heightM the height from its lowest cell's floor to its highest cell's top (m; at least 1)
     */
    static boolean convects(Magma pool, double rangeK, double heightM, double lockUp) {
        double height = Math.max(1, heightM), nu = pool.viscosity(pool.waterWt()) / pool.density();
        double rayleigh = 9.81 * MELT_EXPANSION_PER_K * Math.max(rangeK, MIN_DRIVING_K) * height * height * height / (MELT_DIFFUSIVITY * nu);
        return rayleigh > CRITICAL_RAYLEIGH && pool.crystalFraction() < lockUp;
    }

    /** A cell this close (K) to its pool's mean is not written when the pool mixes. */
    static final double MIX_SKIP_K = 0.05;

    /** The temperature at which the cells, each by its own law, hold {@code enthalpyJ}: bisection between the coldest and the hottest. */
    private double meanC(double enthalpyJ, double minC, double maxC, double[] kindVolume) {
        if (!(maxC > minC)) return minC;
        BlockKind[] kinds = KINDS;
        double lo = minC, hi = maxC;
        for (int it = 0; it < 60 && hi - lo > 1e-6; it++) {
            double mid = 0.5 * (lo + hi), h = 0;
            for (int k = 0; k < kinds.length; k++) if (kindVolume[k] > 0) h += kindVolume[k] * heat.enthalpyJPerM3(kinds[k], mid);
            if (h < enthalpyJ) lo = mid;
            else hi = mid;
        }
        return 0.5 * (lo + hi);
    }

    /** Block coordinates of member cell {@code c} of a reservoir into {@code out} (x, y, z). */
    static void position(Reservoir r, int c, int[] out) {
        position(r.sections, r.cells, c, out);
    }

    private static void position(MagmaCells.Section[] sections, int[] cells, int c, int[] out) {
        MagmaCells.Section sec = sections[c];
        int i = cells[c];
        CellGrid grid = sec.domain.grid;
        int n = grid.side, size = 1 << grid.shift;
        out[0] = (Keys.sectionX(sec.key) << 4) + (i % n) * size;
        out[1] = (Keys.sectionY(sec.key) << 4) + i / grid.layer;
        out[2] = (Keys.sectionZ(sec.key) << 4) + (i % grid.layer / n) * size;
    }
}
