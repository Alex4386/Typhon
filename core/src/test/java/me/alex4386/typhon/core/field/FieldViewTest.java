package me.alex4386.typhon.core.field;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The view publishes what changed, and a write of what is published already is no change. */
class FieldViewTest {
    @Test
    void aWriteOfThePublishedValueIsNoChange() {
        FieldView view = new FieldView();
        view.groundC(5, 5, 100);
        view.publish();
        assertEquals(100, view.groundC(5, 5));
        view.groundC(5, 5, 100.01f); // within the quantum
        view.publish();
        assertEquals(100, view.groundC(5, 5), "a step smaller than the quantum is not published");
        view.groundC(5, 5, 100.2f);
        view.publish();
        assertEquals(100.2f, view.groundC(5, 5));
        view.groundC(5, 5, Float.NaN);
        view.publish();
        assertTrue(Float.isNaN(view.groundC(5, 5)), "back to nothing");
        assertEquals(0, view.chunks(), "an empty chunk is not kept");
        view.setGasLevel(1, 1, 0);
        view.acidDose(1, 1, 0);
        view.publish();
        assertEquals(0, view.chunks(), "writing nothing over nothing makes no chunk");
    }
}
