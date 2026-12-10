package me.alex4386.typhon.core.plumbing;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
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

    ReservoirFinder(MagmaCells cells) {
        this.cells = cells;
        this.heat = cells.heat;
    }

    Reservoir byId(int id) {
        return byId.get(id);
    }

    /** A reservoir read from a volcano's file: it takes up its cells at the first labelling. */
    void restore(Reservoir r) {
        byId.put(r.id, r);
        reservoirs.add(r);
        nextId = Math.max(nextId, r.id + 1);
    }

    private static final int[] DX = {-1, 1, 0, 0, 0, 0}, DY = {0, 0, -1, 1, 0, 0}, DZ = {0, 0, 0, 0, -1, 1};

    /**
     * Labels every member cell again.
     *
     * @param orphaned receives the excess volume (and magma) of a reservoir that no longer exists and
     *     merged into no other: it is intruded where its roof was
     */
    void relabel(List<Reservoir> orphaned) {
        relabels++;
        cells.membershipChanged = false;
        for (MagmaCells.Section sec : cells.sections()) {
            if (sec.label == null) sec.label = new short[sec.m.length];
            else java.util.Arrays.fill(sec.label, (short) 0);
        }
        ArrayList<IntArrayList> indices = new ArrayList<>();
        ArrayList<ArrayList<MagmaCells.Section>> owners = new ArrayList<>();
        ArrayList<Int2IntOpenHashMap> overlaps = new ArrayList<>();
        ArrayList<MagmaCells.Section> stackSec = new ArrayList<>();
        IntArrayList stackIdx = new IntArrayList();
        for (MagmaCells.Section start : cells.sections()) {
            for (int i0 = 0; i0 < start.m.length; i0++) {
                if (start.label[i0] != 0 || !start.member(i0)) continue;
                short tag = (short) (indices.size() + 1);
                IntArrayList idx = new IntArrayList();
                ArrayList<MagmaCells.Section> own = new ArrayList<>();
                Int2IntOpenHashMap overlap = new Int2IntOpenHashMap();
                indices.add(idx);
                owners.add(own);
                overlaps.add(overlap);
                start.label[i0] = tag;
                stackSec.add(start);
                stackIdx.add(i0);
                while (!stackSec.isEmpty()) {
                    MagmaCells.Section sec = stackSec.remove(stackSec.size() - 1);
                    int i = stackIdx.removeInt(stackIdx.size() - 1);
                    idx.add(i);
                    own.add(sec);
                    cellsLabelled++;
                    if (sec.body[i] != 0) overlap.addTo(sec.body[i] & 0xffff, 1);
                    CellGrid grid = sec.domain.grid;
                    int n = grid.side, j = i / grid.layer, zc = i % grid.layer / n, xc = i % n;
                    for (int d = 0; d < 6; d++) {
                        int x = xc + DX[d], y = j + DY[d], z = zc + DZ[d];
                        MagmaCells.Section nb = sec;
                        if (x < 0 || x >= n || y < 0 || y >= 16 || z < 0 || z >= n) {
                            nb = cells.section(Keys.section(Keys.sectionX(sec.key) + Math.floorDiv(x, n),
                                    Keys.sectionY(sec.key) + Math.floorDiv(y, 16), Keys.sectionZ(sec.key) + Math.floorDiv(z, n)));
                            if (nb == null || nb.domain.grid.shift != grid.shift) continue; // cells of another geometry do not join
                            if (nb.label == null) nb.label = new short[nb.m.length];
                            x = Math.floorMod(x, n);
                            y = Math.floorMod(y, 16);
                            z = Math.floorMod(z, n);
                        }
                        int k = (y * n + z) * n + x;
                        if (nb.label[k] != 0 || !nb.member(k)) continue;
                        nb.label[k] = tag;
                        stackSec.add(nb);
                        stackIdx.add(k);
                    }
                }
            }
        }
        // the largest components choose their ids first
        Integer[] order = new Integer[indices.size()];
        for (int c = 0; c < order.length; c++) order[c] = c;
        java.util.Arrays.sort(order, (a, b) -> indices.get(b).size() - indices.get(a).size());
        Int2ObjectOpenHashMap<Reservoir> now = new Int2ObjectOpenHashMap<>();
        int[] idOf = new int[indices.size()];
        for (int c : order) {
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
            r.sections = owners.get(c).toArray(new MagmaCells.Section[0]);
            r.cells = indices.get(c).toIntArray();
            r.stale = true;
        }
        // a reservoir that is gone hands what it stored elastically to the one most of its cells joined
        for (Reservoir old : reservoirs) {
            if (now.containsKey(old.id)) continue;
            int heir = 0, most = 0;
            for (int c = 0; c < idOf.length; c++) {
                int shared = overlaps.get(c).get(old.id);
                if (shared > most) {
                    most = shared;
                    heir = idOf[c];
                }
            }
            if (heir != 0 && old.excessM3 > 0) {
                now.get(heir).give(old.excessM3, old.magma);
            } else if (heir != 0 && old.excessM3 < 0) {
                // a body that was drawn below what its cells hold passes the deficit on
                Reservoir to = now.get(heir);
                to.excessM3 += old.excessM3;
                to.changed();
            } else if (old.excessM3 != 0) {
                orphaned.add(old);
            }
        }
        for (MagmaCells.Section sec : cells.sections()) {
            for (int i = 0; i < sec.m.length; i++) {
                short id = sec.label[i] == 0 ? 0 : (short) idOf[sec.label[i] - 1];
                if (sec.body[i] != id) {
                    sec.body[i] = id;
                    cells.touch(sec);
                }
                if (id == 0) sec.flags[i] &= ~MagmaCells.POOLED;
            }
        }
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
     * has stepped its sections or its membership changed, never per tick.
     */
    void refresh(Reservoir r, double lockUp) {
        r.stale = false;
        double volume = 0, sx = 0, sz = 0, sm = 0, top = Double.NEGATIVE_INFINITY, bottom = Double.POSITIVE_INFINITY;
        double silica = 0, h2o = 0, co2 = 0, sulfur = 0, enthalpy = 0, weight = 0, minC = Double.POSITIVE_INFINITY, maxC = Double.NEGATIVE_INFINITY;
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE, roofY = Integer.MIN_VALUE;
        BlockKind law = MagmaCells.law(r.magma.silicaWt());
        for (int c = 0; c < r.cellCount; c++) {
            MagmaCells.Section sec = r.sections[c];
            int i = r.cells[c];
            CellGrid grid = sec.domain.grid;
            int n = grid.side, size = 1 << grid.shift, j = i / grid.layer;
            int x = (Keys.sectionX(sec.key) << 4) + (i % n) * size, y = (Keys.sectionY(sec.key) << 4) + j, z = (Keys.sectionZ(sec.key) << 4) + (i % grid.layer / n) * size;
            double cell = grid.volumeM3(y), v = sec.m[i] * cell, t = heat.temperatureC(x, y, z);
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
            enthalpy += cell * heat.enthalpyJPerM3(law, t);
            weight += cell;
            minC = Math.min(minC, t);
            maxC = Math.max(maxC, t);
            minX = Math.min(minX, x);
            maxX = Math.max(maxX, x + size);
            minZ = Math.min(minZ, z);
            maxZ = Math.max(maxZ, z + size);
            if (y > roofY || y == roofY && Math.abs(x - r.centreX) + Math.abs(z - r.centreZ) < Math.abs(r.roofX - r.centreX) + Math.abs(r.roofZ - r.centreZ)) {
                roofY = y;
                r.roofX = x;
                r.roofZ = z;
            }
        }
        if (!(volume > 0)) {
            r.volumeM3 = 0;
            return;
        }
        r.roofY = roofY;
        r.volumeM3 = volume;
        r.centreX = sx / volume;
        r.centreZ = sz / volume;
        r.centreM = sm / volume;
        r.topM = top;
        r.bottomM = bottom;
        double block = r.sections[0].domain.scale.horizontalMetresPerBlock();
        r.breadthM = Math.max(maxX - minX, maxZ - minZ) * block;
        double meanC = heat.temperatureOf(law, enthalpy / weight);
        if (r.holdState) {
            if (r.heldC != r.heldC) r.heldC = meanC;
            meanC = r.heldC;
        } else {
            r.heldC = Double.NaN;
            silica /= volume;
            h2o /= volume;
            r.magma = new Magma(silica, meanC, h2o, co2 / volume, sulfur / volume, 1 - PhaseModel.meltFraction(meanC, silica, h2o));
        }
        r.magma = r.magma.withTemperature(meanC, 1 - PhaseModel.meltFraction(meanC, r.magma.silicaWt(), r.magma.waterWt()));
        // Ra = g α ΔT L³ / (κ ν) above 1e3: the interior convects and is one pool
        double height = Math.max(1, top - bottom), nu = r.magma.viscosity(r.magma.waterWt()) / r.magma.density();
        double rayleigh = 9.81 * 5e-5 * Math.max(maxC - minC, 1) * height * height * height / (1e-6 * nu);
        r.convecting = rayleigh > 1e3 && r.magma.crystalFraction() < lockUp;
        if (r.convecting || r.holdState) {
            for (int c = 0; c < r.cellCount; c++) {
                MagmaCells.Section sec = r.sections[c];
                int i = r.cells[c];
                CellGrid grid = sec.domain.grid;
                int n = grid.side, size = 1 << grid.shift;
                int x = (Keys.sectionX(sec.key) << 4) + (i % n) * size, y = (Keys.sectionY(sec.key) << 4) + i / grid.layer, z = (Keys.sectionZ(sec.key) << 4) + (i % grid.layer / n) * size;
                double t = heat.temperatureC(x, y, z);
                if (Math.abs(t - meanC) > 0.05) {
                    BlockKind kind = heat.material(x, y, z);
                    double joules = grid.volumeM3(y) * (heat.enthalpyJPerM3(kind, meanC) - heat.enthalpyJPerM3(kind, t));
                    heat.addJ(x, y, z, joules);
                    if (r.holdState && r.budget != null) r.budget.add(joules > 0 ? MagmaBudget.HELD_IN : MagmaBudget.HELD_OUT, 0, 0, Math.abs(joules), 0, 0, 0);
                }
                sec.silica[i] = (float) r.magma.silicaWt();
                sec.h2o[i] = (float) r.magma.waterWt();
                sec.co2[i] = (float) r.magma.co2Wt();
                sec.sulfur[i] = (float) r.magma.sulfurWt();
                sec.flags[i] |= MagmaCells.POOLED;
                sec.seenStepS = Double.NaN;
            }
        }
        r.changed();
    }

    /** Block coordinates of member cell {@code c} of a reservoir into {@code out} (x, y, z). */
    static void position(Reservoir r, int c, int[] out) {
        MagmaCells.Section sec = r.sections[c];
        int i = r.cells[c];
        CellGrid grid = sec.domain.grid;
        int n = grid.side, size = 1 << grid.shift;
        out[0] = (Keys.sectionX(sec.key) << 4) + (i % n) * size;
        out[1] = (Keys.sectionY(sec.key) << 4) + i / grid.layer;
        out[2] = (Keys.sectionZ(sec.key) << 4) + (i % grid.layer / n) * size;
    }
}
