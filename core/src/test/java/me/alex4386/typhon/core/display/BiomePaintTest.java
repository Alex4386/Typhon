package me.alex4386.typhon.core.display;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** The ash-fog biomes a player is sent: what changed, nearest first, within the shared visual credit. */
class BiomePaintTest {
    private final SettingsLayer settings = new SettingsLayer(SettingsLayer.Level.GLOBAL, "test", null, WorldProfile.NONE);
    static final int BYTES = 300;

    private static FieldView.Air fog(int level) {
        return new FieldView.Air(level, 1e-6f, 1e-7f, 1e-6f, 100);
    }

    private final List<String> sent = new ArrayList<>();
    private final BiomePaint.Out out = (cx, cz, level) -> {
        sent.add(cx + "," + cz + ":" + level);
        return BYTES;
    };

    /** A player whose displays drained: the credit is the tick's. */
    private DisplayViewer drained(Displays d, UUID id) {
        DisplayViewer v = d.viewer(id);
        d.drain(id, new DisplaysTest.Log());
        return v;
    }

    @Test
    void changedChunksAreSentNearestFirstWithinTheCredit() {
        settings.set(Settings.VISUAL_BYTES_PER_TICK, 1000);
        Displays d = new Displays(settings);
        UUID id = new UUID(0, 7);
        FieldView view = new FieldView();
        for (int cz = -2; cz <= 2; cz++) for (int cx = -2; cx <= 2; cx++) view.air(cx, cz, fog(Math.abs(cx) + 1));
        view.publish();
        BiomePaint paint = new BiomePaint();
        paint.tick(view, 0, 0, 2, true, drained(d, id), out);
        assertEquals(4, sent.size(), "1000 bytes take four chunks of 300 (the last overdraws)");
        assertEquals("0,0:1", sent.getFirst(), "the player's own chunk first");
        for (int i = 0; i < 20; i++) paint.tick(view, 0, 0, 2, true, drained(d, id), out);
        assertEquals(25, paint.shown(), "all of the view is painted in the end");
        assertEquals(3, paint.level(2, 0));
        int before = sent.size();
        paint.tick(view, 0, 0, 2, true, drained(d, id), out);
        assertEquals(before, sent.size(), "nothing is sent again while nothing changes");
        view.air(1, 0, null);
        view.publish();
        paint.tick(view, 0, 0, 2, true, drained(d, id), out);
        assertEquals("1,0:0", sent.getLast(), "a chunk whose ash is gone gets its real biomes back");
        assertTrue(d.viewer(id).bytes() >= (long) BYTES * 25, "the bytes count against the player's visual budget");
    }

    @Test
    void turningTheFogOffRestoresEverythingAndLeavingTheViewForgets() {
        settings.set(Settings.VISUAL_BYTES_PER_TICK, 1 << 20);
        Displays d = new Displays(settings);
        UUID id = new UUID(0, 8);
        FieldView view = new FieldView();
        for (int cz = -1; cz <= 1; cz++) for (int cx = -1; cx <= 1; cx++) view.air(cx, cz, fog(2));
        view.publish();
        BiomePaint paint = new BiomePaint();
        paint.tick(view, 0, 0, 1, true, drained(d, id), out);
        assertEquals(9, paint.shown());
        paint.tick(view, 0, 0, 1, false, drained(d, id), out);
        assertEquals(0, paint.shown(), "with ash.fog off every chunk is restored");
        paint.tick(view, 0, 0, 1, true, drained(d, id), out);
        for (int i = 0; i < BiomePaint.FORGET_TICKS; i++) paint.tick(view, 100, 100, 1, true, drained(d, id), out);
        assertEquals(0, paint.shown(), "chunks far out of the view are forgotten");
    }
}
