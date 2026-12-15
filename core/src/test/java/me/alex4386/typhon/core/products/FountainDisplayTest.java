package me.alex4386.typhon.core.products;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.display.DisplayLook;
import me.alex4386.typhon.core.display.Displays;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

/** Lava fountains as glowing displays for players without the mod (products P10d). */
class FountainDisplayTest {
    static final double STRIKE = Math.atan2(3, 4);

    /** {@code n} segments of 4 blocks along the strike, centred on (0, 0). */
    static List<FountainDisplay.Part> fissure(int n) {
        List<FountainDisplay.Part> parts = new ArrayList<>();
        for (int i = n - 1; i >= 0; i--) {
            double along = (i - (n - 1) / 2.0) * 4;
            parts.add(new FountainDisplay.Part(along * 0.8, along * 0.6, 4, 0.1 * (i + 1)));
        }
        return parts;
    }

    @Test
    void aCurtainIsOnePiecePerSegmentAlongTheStrikeAndMergesPastTheCap() {
        List<FountainDisplay.Piece> each = FountainDisplay.curtain(fissure(5), STRIKE, 70, 30, 16);
        assertEquals(5, each.size());
        for (int i = 0; i < 5; i++) {
            FountainDisplay.Piece p = each.get(i);
            // in order along the strike, whatever order the segments came in
            assertEquals((i - 2) * 4 * 0.8, p.x(), 1e-9);
            assertEquals((i - 2) * 4 * 0.6, p.z(), 1e-9);
            assertEquals(4, p.length(), 1e-6);
            assertEquals(FountainDisplay.MIN_THICKNESS_BLOCKS, p.thickness(), 1e-6, "a thin slot is drawn a block thick");
            assertEquals(30, p.height(), 1e-6);
            assertEquals(70, p.footY(), 1e-9);
        }
        // past the cap, neighbours merge: two runs covering the whole fissure, end to end
        List<FountainDisplay.Piece> two = FountainDisplay.curtain(fissure(5), STRIKE, 70, 30, 2);
        assertEquals(2, two.size());
        assertEquals(20, two.get(0).length() + two.get(1).length(), 1e-6);
        double a0 = two.get(0).x() * 0.8 + two.get(0).z() * 0.6, a1 = two.get(1).x() * 0.8 + two.get(1).z() * 0.6;
        assertEquals(two.get(0).length() / 2 + two.get(1).length() / 2, a1 - a0, 1e-9, "the runs touch");
        assertEquals(-10, a0 - two.get(0).length() / 2, 1e-9, "from the fissure's start");
        assertTrue(FountainDisplay.curtain(fissure(5), STRIKE, 70, 30, 0).isEmpty(), "0 draws none");
    }

    @Test
    void aPieceIsAGlowingBoxTurnedToTheStrike() {
        FountainDisplay.Piece p = FountainDisplay.curtain(fissure(1), STRIKE, 70, 30, 16).get(0);
        DisplayLook look = FountainDisplay.look(p);
        assertEquals(15, look.brightness());
        assertEquals(FountainDisplay.BLOCK, look.id());
        assertEquals(4, look.sx(), 1e-6);
        assertEquals(30, look.sy(), 1e-6);
        assertEquals(1, look.sz(), 1e-6);
        // the model's x axis goes along the strike: q · (1, 0, 0) · q⁻¹ = (cos, 0, sin)
        double qy = look.qy(), qw = look.qw();
        double x = 1 - 2 * qy * qy, z = -2 * qw * qy;
        assertEquals(0.8, x, 1e-6);
        assertEquals(0.6, z, 1e-6);
        FountainDisplay.Piece pipe = FountainDisplay.pipe(0.5, 70, 0.5, 3, 12);
        assertEquals(3, FountainDisplay.look(pipe).sx(), 1e-6);
        assertEquals(3, FountainDisplay.look(pipe).sz(), 1e-6);
    }

    @Test
    void displaysFollowTheFountainAndGoWithIt() {
        SettingsLayer settings = new SettingsLayer(SettingsLayer.Level.GLOBAL, "test", null, WorldProfile.NONE);
        Displays displays = new Displays(settings);
        FountainDisplay draw = new FountainDisplay(displays, settings);
        assertEquals(16, draw.cap());
        draw.fountain("v/main", FountainDisplay.curtain(fissure(5), STRIKE, 70, 30, draw.cap()), 1);
        draw.end();
        assertEquals(5, displays.size());
        // the same fountain a block taller: the same displays, looked at again
        draw.fountain("v/main", FountainDisplay.curtain(fissure(5), STRIKE, 70, 31, draw.cap()), 2);
        draw.end();
        assertEquals(5, displays.size());
        assertEquals(5, draw.displays());
        // fewer pieces allowed: drawn again with three
        settings.set(Settings.DISPLAY_FOUNTAIN_PIECES, 3);
        draw.fountain("v/main", FountainDisplay.curtain(fissure(5), STRIKE, 70, 31, draw.cap()), 3);
        draw.end();
        assertEquals(3, displays.size());
        // the eruption stopped: no fountain given, its displays go
        draw.end();
        assertEquals(0, displays.size());
        assertEquals(0, draw.fountains());
    }
}
