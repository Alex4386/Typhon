package me.alex4386.typhon.core.field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.settings.GeoScale;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** What the fields know of the surface without the world, and the table of geometries. */
class SurfaceModelTest {
    /** Reading regions nothing was seen in makes no patch; the first observation makes one, and the others still read as nothing. */
    @Test
    void readingAnUnseenRegionMakesNoPatch() {
        SurfaceModel surface = new SurfaceModel(null);
        for (int r = -5; r <= 5; r++) {
            assertFalse(surface.observed(r * 256 + 10, 10));
            assertEquals(63, surface.topY(r * 256 + 10, 10, 63));
            assertFalse(surface.wet(r * 256 + 10, 10));
            assertFalse(surface.climateKnown(r * 256 + 10, 10));
            assertEquals(SurfaceModel.STANDARD_AIR_C, surface.climateC(r * 256 + 10, 10));
            assertTrue(Double.isNaN(surface.downfall(r * 256 + 10, 10)));
        }
        assertEquals(0, surface.loaded());
        surface.observe(10, 10, 80, true);
        assertEquals(1, surface.loaded());
        assertEquals(80, surface.topY(10, 10, 63));
        assertTrue(surface.wet(10, 10));
        assertEquals(63, surface.topY(266, 10, 63), "the next region: still nothing seen");
        assertFalse(surface.wet(266, 10));
        assertEquals(1, surface.loaded());
    }

    /**
     * Asking whether patches are on disk takes up each read that is in: reads that nobody took filled the reads in flight,
     * and every patch asked after them was on disk for good (review of step reopen-reads).
     */
    @Test
    void askingWhetherPatchesAreOnDiskLeavesNoReadUntaken(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws IOException {
        me.alex4386.typhon.core.store.StoreIo io = me.alex4386.typhon.core.store.StoreIo.inline((level, message) -> {});
        int regions = 8;
        try (me.alex4386.typhon.core.store.WorldStore store = me.alex4386.typhon.core.store.WorldStore.open(dir, io)) {
            SurfaceModel surface = new SurfaceModel(store);
            for (int r = 0; r < regions; r++) surface.observe(r * 256 + 10, 10, 80 + r, false);
            store.save();
        }
        try (me.alex4386.typhon.core.store.WorldStore store = me.alex4386.typhon.core.store.WorldStore.open(dir, io)) {
            SurfaceModel surface = new SurfaceModel(store);
            for (int round = 0; round < 2; round++) {
                for (int r = 0; r < regions; r++) assertFalse(surface.onDisk(r * 256 + 10, 10), "region " + r + ", round " + round);
            }
            for (int r = 0; r < regions; r++) assertEquals(80 + r, surface.topY(r * 256 + 10, 10, 63));
        }
    }

    @Test
    void theSurfaceIsWhatWasObservedElseTheNearestElseTheFallback() {
        SurfaceModel surface = new SurfaceModel(null);
        assertFalse(surface.observed(10, 10));
        assertEquals(63, surface.topY(10, 10, 63), "nothing seen: the fallback");
        List<String> events = new ArrayList<>();
        surface.listen(new SurfaceModel.Listener() {
            @Override
            public void surfaceChanged(int x, int z, int oldTopY, int topY) {
                events.add(x + "," + z + ":" + oldTopY + ">" + topY);
            }

            @Override
            public void climateChanged(int chunkX, int chunkZ) {
                events.add("climate " + chunkX + "," + chunkZ);
            }
        });
        surface.observe(9, 10, 80, false);
        assertFalse(surface.observed(10, 10), "only the representative column of a 4-block cell counts");
        surface.observe(10, 10, 80, false);
        assertTrue(surface.observed(10, 10) && surface.observed(8, 11), "one observation for the cell");
        assertEquals(80, surface.topY(9, 9, 63));
        assertEquals(80, surface.topY(30, 10, 63), "an unobserved column takes the nearest observed one");
        surface.observe(230, 10, 120, true);
        assertEquals(120, surface.topY(226, 14, 63));
        assertEquals(100, surface.topY(120, 200, 63), "far from both: the mean of the region");
        assertEquals(63, surface.topY(-600, 10, 63), "another region, nothing seen");
        assertTrue(surface.wet(231, 9) && !surface.wet(10, 10));
        surface.observe(10, 10, 80, false);
        surface.observe(10, 10, HostWorld.UNKNOWN, false);
        assertEquals(List.of("10,10:80>80", "230,10:80>120"), events, "said once, with what was assumed before");
        surface.observe(10, 10, 70, false);
        assertEquals("10,10:80>70", events.get(2));

        assertEquals(SurfaceModel.STANDARD_AIR_C, surface.climateC(0, 0), "no biome seen anywhere: the standard atmosphere");
        assertTrue(Double.isNaN(surface.downfall(0, 0)));
        surface.climate(0, 0, 26f, 0.9f);
        surface.climate(5, 5, 4f, 0.2f);
        assertTrue(surface.climateKnown(15, 15) && !surface.climateKnown(16, 0));
        assertEquals(26, surface.climateC(3, 3));
        assertEquals(0.2f, (float) surface.downfall(85, 85));
        assertEquals(15, surface.climateC(700, 700), 1e-9, "elsewhere: the mean of what was seen in this world");
        assertEquals(5, events.size());
        assertEquals("climate 5,5", events.get(4));
    }

    @Test
    void domainsOutliveTheirVolcanoWhileSectionsReferToThem() throws IOException {
        Domains domains = new Domains();
        GeoScale vanilla = new GeoScale(10, 5000.0 / 117, 63, 1), fine = new GeoScale(5, 5, 63, 1);
        ScaleDomain etna = domains.create(0xABCL, vanilla), world = domains.create(0, fine);
        assertEquals(2, etna.shift);
        assertEquals(0, world.shift);
        assertSame(etna, domains.of(0xABCL));
        assertSame(world, domains.ownerless(fine));
        assertNull(domains.ownerless(vanilla));
        // a re-scaled volcano gets a new domain; sections stay in the one they were claimed with
        domains.retain(etna);
        domains.retain(etna);
        ScaleDomain rescaled = domains.create(0xABCL, fine);
        assertNotSame(etna, rescaled);
        assertSame(rescaled, domains.of(0xABCL));
        assertTrue(domains.dirty());

        JsonArray json = domains.toJson();
        assertFalse(domains.dirty());
        Domains read = new Domains();
        read.load(json);
        assertEquals(3, read.all().size());
        ScaleDomain again = read.byId(etna.id);
        assertEquals(vanilla, again.scale);
        assertEquals(0xABCL, again.ownerUid());
        assertEquals(2, again.sections());
        assertEquals(rescaled.id + 1, read.create(7, fine).id, "ids are never used twice");
        assertThrows(IOException.class, () -> read.load(json), "the same id twice");

        // the volcano is deleted: the domain with sections stays, the one without goes
        domains.clearOwner(0xABCL);
        assertSame(etna, domains.byId(etna.id));
        assertEquals(0, etna.ownerUid());
        assertNull(domains.byId(rescaled.id));
        domains.release(etna);
        assertSame(etna, domains.byId(etna.id));
        domains.release(etna);
        assertNull(domains.byId(etna.id), "the last section is freed: the geometry is forgotten");
        assertEquals(1, domains.all().size());

        // sigma: speed.heatConduction × speed.plumbing of the layer the domain follows
        assertEquals(1, world.conductionSpeed());
        world.conductionSpeed(250);
        assertEquals(250, world.conductionSpeed());
    }
}
