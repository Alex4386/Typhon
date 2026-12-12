package me.alex4386.typhon.core.world;

import me.alex4386.typhon.core.lava.LavaConfig;
import me.alex4386.typhon.core.plumbing.Plumbing;
import me.alex4386.typhon.core.plumbing.PlumbingEvent;
import me.alex4386.typhon.core.store.VolcanoRecord;
import me.alex4386.typhon.core.testing.RuntimeRig;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A flank vent's record follows its conduit: a fissure becomes a crater, a dead monogenetic vent retires. */
class VentRetirementTest {
    private static List<PlumbingEvent> drain(Plumbing p) {
        List<PlumbingEvent> events = new ArrayList<>();
        p.drainEvents(events::add);
        return events;
    }

    @Test
    void aFissureThatFocusedIsACraterAtItsLastSegment() throws Exception {
        try (RuntimeRig rig = new RuntimeRig(64)) {
            WorldVolcano v = rig.volcano;
            v.plumbing.onFlank.accept(new PlumbingEvent.FlankBreakout(40, 99, 0, Math.PI / 2, 30, "flank-1"));
            assertEquals(VolcanoRecord.Vent.FISSURE, v.vent("flank-1").shape());
            v.plumbing.onFocused.accept(new PlumbingEvent.FissureFocused("flank-1", 40, 99, 6));
            WorldVolcano.Vent now = v.vent("flank-1");
            assertEquals(VolcanoRecord.Vent.CRATER, now.shape());
            assertEquals(6, now.z());
            assertEquals(VolcanoRecord.Vent.FLANK, now.origin());
        }
    }

    @Test
    void aDeadFlankVentWithNoReservoirUnderItRetires() throws Exception {
        try (RuntimeRig rig = new RuntimeRig(64)) {
            WorldVolcano v = rig.volcano;
            v.plumbing.onFlank.accept(new PlumbingEvent.FlankBreakout(40, 99, 0, 0, 1, "flank-1"));
            v.addVent("east", -40, 100, 0, VolcanoRecord.Vent.CRATER, 0, 0);
            assertNotNull(v.lava("flank-1", new LavaConfig(), 40, 0));
            drain(v.plumbing);
            assertNull(v.reservoirUnder(v.vent("flank-1")));

            v.plumbing.onDead.accept("flank-1");
            assertNull(v.vent("flank-1"), "the record is gone");
            assertTrue(drain(v.plumbing).contains(new PlumbingEvent.VentRetired("flank-1")), "the hosts are told");
            v.sync();
            assertNull(v.lava("flank-1"), "its empty lava field is forgotten at the next save");

            // only flank vents a dike opened retire: the main vent and a vent a user added stay
            v.plumbing.onDead.accept(v.mainVent().name());
            v.plumbing.onDead.accept("east");
            assertNotNull(v.vent(v.mainVent().name()));
            assertNotNull(v.vent("east"));
            assertTrue(drain(v.plumbing).isEmpty());
        }
    }

    @Test
    void aRetiredVentKeepsItsFieldWhileLavaWaitsAtTheVent() throws Exception {
        try (RuntimeRig rig = new RuntimeRig(64)) {
            WorldVolcano v = rig.volcano;
            v.plumbing.onFlank.accept(new PlumbingEvent.FlankBreakout(40, 99, 0, 0, 1, "flank-1"));
            var field = v.lava("flank-1", new LavaConfig(), 40, 0);
            // erupted where no column is read yet: the volume waits at the vent, no cell holds it
            field.add(4000, 4000, 25, new me.alex4386.typhon.core.physics.Magma(50, 1150, 0.1, 0));
            drain(v.plumbing);
            v.plumbing.onDead.accept("flank-1");
            assertNull(v.vent("flank-1"));
            v.sync();
            assertNotNull(v.lava("flank-1"), "the waiting volume is not dropped with the field");
            assertTrue(v.lava("flank-1").stats().pendingM3() > 0);
        }
    }

    @Test
    void aDeadFlankVentOverAReservoirStays() throws Exception {
        try (RuntimeRig rig = new RuntimeRig(64)) {
            WorldVolcano v = rig.volcano;
            v.plumbing.intrude(Plumbing.Intrusion.SILL, 1.5e7, 300);
            for (int i = 0; i < 4000 && v.plumbing.reservoirs().isEmpty(); i++) rig.tick(20);
            assertEquals(1, v.plumbing.reservoirs().size(), "the sill became a reservoir");
            v.plumbing.onFlank.accept(new PlumbingEvent.FlankBreakout(5, 99, 0, 0, 1, "flank-1"));
            assertNotNull(v.reservoirUnder(v.vent("flank-1")));
            v.plumbing.onDead.accept("flank-1");
            assertNotNull(v.vent("flank-1"), "polygenetic: its conduit can open again");
        }
    }
}
