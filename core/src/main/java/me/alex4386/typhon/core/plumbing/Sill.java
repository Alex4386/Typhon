package me.alex4386.typhon.core.plumbing;

import com.google.gson.JsonObject;
import me.alex4386.typhon.core.field.CellGrid;
import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.store.Json;

import java.io.IOException;

/** A sill: a penny-shaped crack at the level where a dike stalled, fed through that dike. Molten only; frozen it is cells. */
public final class Sill extends Sheet {
    /** Centre in blocks, level as elevation over the datum (m). */
    public double x, z, elevationM;
    public double radiusM;
    /** Depth below the surface when it opened (m): a sill as wide as it is deep bends its roof instead of spreading. */
    public double depthM;
    /** The rim froze: further magma thickens the sill. */
    public boolean rimFrozen;

    Sill(int id, Magma composition) {
        super(id, composition);
    }

    /** Overpressure the sill holds at its volume and radius (Pa). */
    public double overpressurePa(double shearModulusPa, double poisson) {
        return volumeM3 / compliance(shearModulusPa, poisson);
    }

    public double compliance(double shearModulusPa, double poisson) {
        double c = DikeMechanics.sillCompliance(radiusM, shearModulusPa, poisson);
        // a sill as wide as it is deep also lifts its roof as a plate
        return radiusM >= depthM ? c + DikeMechanics.roofCompliance(radiusM, depthM, shearModulusPa, poisson) : c;
    }

    @Override
    public void forEachCell(MagmaCells cells, CellVisitor visitor) {
        ScaleDomain domain = Plumbing.domainOf(cells, x, z);
        if (domain == null) return;
        CellGrid grid = domain.grid;
        int size = 1 << grid.shift, y = (int) Math.floor(domain.scale.yAtElevation(elevationM));
        double r = radiusM / domain.scale.horizontalMetresPerBlock();
        int x0 = Math.floorDiv((int) Math.floor(x - r), size), x1 = Math.floorDiv((int) Math.floor(x + r), size);
        int z0 = Math.floorDiv((int) Math.floor(z - r), size), z1 = Math.floorDiv((int) Math.floor(z + r), size);
        int count = 0;
        for (int pass = 0; pass < 2; pass++) {
            for (int cz = z0; cz <= z1; cz++) {
                for (int cx = x0; cx <= x1; cx++) {
                    double dx = (cx + 0.5) * size - x, dz = (cz + 0.5) * size - z;
                    if (dx * dx + dz * dz > r * r && !(cx == Math.floorDiv((int) Math.floor(x), size) && cz == Math.floorDiv((int) Math.floor(z), size))) continue;
                    if (pass == 0) count++;
                    else visitor.cell(cx * size, y, cz * size, 1.0 / count);
                }
            }
        }
    }

    /** The same cells as {@link #forEachCell}, in its order, counted and then visited a piece at a time. */
    @Override
    FootprintBuilder footprintBuilder(MagmaCells cells) {
        Footprint f = new Footprint();
        ScaleDomain domain = Plumbing.domainOf(cells, x, z);
        if (domain == null) return work -> f;
        CellGrid grid = domain.grid;
        int size = 1 << grid.shift, y = (int) Math.floor(domain.scale.yAtElevation(elevationM));
        double x = this.x, z = this.z, r = radiusM / domain.scale.horizontalMetresPerBlock();
        int x0 = Math.floorDiv((int) Math.floor(x - r), size), x1 = Math.floorDiv((int) Math.floor(x + r), size);
        int z0 = Math.floorDiv((int) Math.floor(z - r), size), z1 = Math.floorDiv((int) Math.floor(z + r), size);
        int cx0 = Math.floorDiv((int) Math.floor(x), size), cz0 = Math.floorDiv((int) Math.floor(z), size), nx = x1 - x0 + 1;
        long box = (long) nx * (z1 - z0 + 1);
        int[] count = {0};
        return builder(2 * box, i -> {
            long k = i % box;
            int cz = z0 + (int) (k / nx), cx = x0 + (int) (k % nx);
            double dx = (cx + 0.5) * size - x, dz = (cz + 0.5) * size - z;
            if (dx * dx + dz * dz > r * r && !(cx == cx0 && cz == cz0)) return false;
            if (i < box) count[0]++;
            else f.add(cx * size, y, cz * size, 1.0 / count[0]);
            return true;
        }, f);
    }

    @Override
    public double cellFraction(MagmaCells cells) {
        ScaleDomain domain = Plumbing.domainOf(cells, x, z);
        if (domain == null) return 0;
        return Math.min(1, thicknessM() / domain.grid.dyM((int) Math.floor(domain.scale.yAtElevation(elevationM))));
    }

    JsonObject toJson() {
        JsonObject o = new JsonObject();
        write(o);
        o.addProperty("x", x);
        o.addProperty("z", z);
        o.addProperty("elevationM", elevationM);
        o.addProperty("radiusM", radiusM);
        o.addProperty("depthM", depthM);
        o.addProperty("rimFrozen", rimFrozen);
        return o;
    }

    static Sill fromJson(JsonObject o) throws IOException {
        double owed = takeOwed(o);
        Json.keys(o, "sill", "id", "magma", "volumeM3", "areaM2", "enthalpyJ", "ageS", "deliveredToS", "x", "z", "elevationM", "radiusM",
                "depthM", "rimFrozen", "deformedM3");
        Sill s = new Sill(Json.int32(o, "id"), Plumbing.magma(Json.object(o, "magma")));
        s.read(o);
        s.owedJ = owed;
        s.x = Json.number(o, "x");
        s.z = Json.number(o, "z");
        s.elevationM = Json.number(o, "elevationM");
        s.radiusM = Json.number(o, "radiusM");
        s.depthM = Json.number(o, "depthM");
        s.rimFrozen = Json.bool(o, "rimFrozen");
        return s;
    }
}
