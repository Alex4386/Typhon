package me.alex4386.typhon.core.visual;

import static org.junit.jupiter.api.Assertions.*;

import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.testing.RuntimeRig;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.UUID;

/** What each player is sent: by range, by subscription, once per change, within the byte budget. */
class VisualFeedTest {
    private static final int[] SUBSURFACE = {VisualProtocol.PLUMBING, VisualProtocol.MAGMA_CELLS, VisualProtocol.HEAT_SLICE, VisualProtocol.GAS};

    private static Viewer player(RuntimeRig rig, UUID id, double x, double z, int version) {
        Viewer v = rig.runtime.feed.viewer(id);
        v.mod(version);
        v.at(x, 101, z, 160);
        rig.runtime.feed.seen(v);
        return v;
    }

    /** Ticks the world and drains every player once a tick, as a host does. */
    private static void run(RuntimeRig rig, int ticks, RuntimeRig.Received[] into, Viewer... viewers) {
        for (int t = 0; t < ticks; t++) {
            for (Viewer v : viewers) rig.runtime.feed.seen(v);
            rig.tick(1);
            for (int i = 0; i < viewers.length; i++) rig.drain(viewers[i].id, into[i]);
        }
    }

    private static long subsurfaceBytes(Viewer v) {
        long n = 0;
        for (int type : SUBSURFACE) n += v.bytes(type);
        return n;
    }

    /** A message dropped from a full outbox was never delivered: its content is not counted as sent, so it is planned again. */
    @Test
    void aDroppedMessageIsNotCountedAsSent() {
        Viewer v = new Viewer(UUID.randomUUID());
        byte[] bytes = {(byte) VisualProtocol.HEAT_SLICE, 1, 2, 3};
        for (int k = 0; k <= Viewer.MAX_PENDING; k++) {
            v.sent.put(k, 42);
            v.queue(k, k, bytes); // the last key is the least urgent
        }
        assertEquals(Viewer.MAX_PENDING, v.waitingKeys().size());
        assertFalse(v.sent.containsKey(Viewer.MAX_PENDING), "the dropped key is forgotten");
        assertTrue(v.sent.containsKey(0));
    }

    @Test
    void onlyWhatIsInRangeGoesAndSubsurfaceOnlyToSubscribers() throws IOException {
        try (RuntimeRig rig = new RuntimeRig(24)) {
            rig.magma(-4, 40, -4, 3, 45, 3, 1, RuntimeRig.BASALT);
            rig.global.set(Settings.VISUAL_BYTES_PER_TICK, 1 << 20);
            UUID nearId = UUID.randomUUID(), farId = UUID.randomUUID(), plainId = UUID.randomUUID(), vanillaId = UUID.randomUUID();
            Viewer near = player(rig, nearId, 10, 10, VisualProtocol.VERSION), far = player(rig, farId, 20_000, 0, VisualProtocol.VERSION),
                    plain = player(rig, plainId, 5, 5, VisualProtocol.VERSION), vanilla = player(rig, vanillaId, 0, 0, 0);
            rig.runtime.inspect.toggle(nearId, true);
            rig.runtime.inspect.toggle(farId, true);
            rig.runtime.inspect.toggle(vanillaId, true);
            RuntimeRig.Received[] got = new RuntimeRig.Received[4];
            for (int i = 0; i < 4; i++) got[i] = new RuntimeRig.Received();
            run(rig, 2 * VisualFeed.SUBSURFACE_TICKS, got, near, far, plain, vanilla);

            assertTrue(near.bytes(VisualProtocol.STATE) > 0 && plain.bytes(VisualProtocol.STATE) > 0, "players near the volcano get its state");
            assertTrue(near.bytes(VisualProtocol.PLUMBING) > 0 && near.bytes(VisualProtocol.MAGMA_CELLS) > 0 && near.bytes(VisualProtocol.HEAT_SLICE) > 0,
                    "an inspecting player near it gets the subsurface streams");
            assertEquals(0, far.bytes(VisualProtocol.STATE), "a far player gets no state");
            assertEquals(0, subsurfaceBytes(far), "a player far from every volcano receives no subsurface bytes");
            assertTrue(far.bytes(VisualProtocol.INSPECT) > 0, "but its own inspect display");
            assertEquals(0, subsurfaceBytes(plain), "a player who does not inspect pays nothing for the subsurface");
            assertEquals(0, vanilla.bytes(), "a vanilla client gets no bytes");
            assertNotNull(got[3].view, "it gets the view");
            for (byte[] m : got[0].messages) VisualProtocol.decode(m); // everything sent decodes
        }
    }

    @Test
    void unchangedDataIsNotSentAgainUntilTheClientSaysHelloAgain() throws IOException {
        try (RuntimeRig rig = new RuntimeRig(24)) {
            rig.global.set(Settings.VISUAL_BYTES_PER_TICK, 1 << 20);
            UUID id = UUID.randomUUID();
            Viewer v = player(rig, id, 0, 0, VisualProtocol.VERSION);
            rig.runtime.inspect.toggle(id, true);
            RuntimeRig.Received[] got = {new RuntimeRig.Received()};
            run(rig, VisualFeed.SUBSURFACE_TICKS, got, v);
            long plumbing = v.bytes(VisualProtocol.PLUMBING), states = v.bytes(VisualProtocol.STATE);
            assertTrue(plumbing > 0);
            run(rig, 3 * VisualFeed.SUBSURFACE_TICKS, got, v);
            assertEquals(plumbing, v.bytes(VisualProtocol.PLUMBING), "a quiet volcano's plumbing is sent once");
            assertTrue(v.bytes(VisualProtocol.STATE) > states, "states go every period: they carry the tick");
            v.mod(VisualProtocol.VERSION); // a new hello: the client starts empty
            run(rig, VisualFeed.SUBSURFACE_TICKS, got, v);
            assertEquals(2 * plumbing, v.bytes(VisualProtocol.PLUMBING), "and is sent everything again");
        }
    }

    @Test
    void anUnchangedDensityCurrentIsSentAgainBeforeTheModTakesItForStale() throws IOException {
        try (RuntimeRig rig = new RuntimeRig(24)) {
            rig.global.set(Settings.VISUAL_BYTES_PER_TICK, 1 << 20);
            Viewer v = player(rig, UUID.randomUUID(), 0, 0, VisualProtocol.VERSION);
            // a surge passing a cell near the player for a long time: its state does not change
            double now = rig.runtime.clockS();
            rig.runtime.pdcDisplay.passage(now, 0, 0, 64, 10, new me.alex4386.typhon.core.field.FieldView.Current(Double.NaN, Double.NaN, 0, 0, 0, 0,
                    0, 0, now, now + 1e7, 5, 20, 100, 20, 0, 0.1f, 0.6f, 2200, 0.3f, 600, 1e-4f), now);
            RuntimeRig.Received[] got = {new RuntimeRig.Received()};
            int ticks = 4 * VisualFeed.STALE_TICKS;
            long[] after = new long[ticks];
            for (int t = 0; t < ticks; t++) {
                run(rig, 1, got, v);
                after[t] = v.bytes(VisualProtocol.PDC);
            }
            assertTrue(after[ticks - 1] > 0, "the current is sent");
            // never longer than the mod's stale time without a PDC message once the first went
            int last = -1;
            for (int t = 0; t < ticks; t++) {
                if (t > 0 && after[t] > after[t - 1] || t == 0 && after[t] > 0) {
                    if (last >= 0) assertTrue(t - last < VisualFeed.STALE_TICKS, "sent at " + last + " and then at " + t);
                    last = t;
                }
            }
            assertTrue(ticks - 1 - last < VisualFeed.STALE_TICKS, "the last one at " + last);
        }
    }

    @Test
    void aPlayerGetsAtMostTheBudgetATick() throws IOException {
        try (RuntimeRig rig = new RuntimeRig(24)) {
            int budget = 512;
            rig.global.set(Settings.VISUAL_BYTES_PER_TICK, budget);
            UUID id = UUID.randomUUID();
            Viewer v = player(rig, id, 0, 0, VisualProtocol.VERSION);
            // a 100 kB message waits in the outbox: it goes in parts, the credit paces them
            v.queue(VisualFeed.key(VisualProtocol.STATE, 1), 0, VisualProtocol.encode(new FeaturesState(java.util.Collections.nCopies(7000,
                    new FeaturesState.Feature(1, 0, 1, 2, 3)))));
            RuntimeRig.Received got = new RuntimeRig.Received();
            int ticks = 400;
            long[] after = new long[ticks];
            for (int t = 0; t < ticks; t++) {
                rig.drain(id, got);
                after[t] = got.bytes;
            }
            assertTrue(got.bytes >= 98_000, "everything went in the end: " + got.bytes);
            for (int t = 0; t < ticks; t++)
                assertTrue(after[t] <= (long) (t + 1) * budget + VisualProtocol.PART_BYTES, "within the budget after " + (t + 1) + " ticks: " + after[t]);
            Reassembler r = new Reassembler();
            VisualMessage whole = null;
            for (byte[] m : got.messages) {
                VisualMessage done = r.accept(m, 0);
                if (done != null) whole = done;
            }
            assertEquals(7000, ((FeaturesState) whole).features().size(), "and it is put together again");
        }
    }

    @Test
    void aViewerTheHostStoppedReportingIsNotPlannedFor() throws IOException {
        try (RuntimeRig rig = new RuntimeRig(24)) {
            UUID id = UUID.randomUUID();
            Viewer v = player(rig, id, 0, 0, VisualProtocol.VERSION);
            rig.tick(VisualFeed.STALE_TICKS + 2 * VisualFeed.STATE_TICKS);
            long before = v.queuedBytes() + v.bytes();
            rig.tick(2 * VisualFeed.STATE_TICKS);
            assertEquals(before, v.queuedBytes() + v.bytes(), "nothing new is queued for a player nobody reports");
            rig.runtime.feed.remove(id);
            assertNull(rig.runtime.feed.find(id));
        }
    }

    /** A vent whose column is not open (lava stands on it) has no floor in the reads: it is drawn at its own height, not near Y = -2^31. */
    @Test
    void aVentWhoseColumnIsNotOpenIsDrawnAtItsOwnHeight() throws IOException {
        try (RuntimeRig rig = new RuntimeRig(24)) {
            var vent = rig.volcano.mainVent();
            rig.world.closed.add(me.alex4386.typhon.core.platform.Keys.column(vent.x(), vent.z()));
            assertEquals(me.alex4386.typhon.core.platform.HostWorld.UNKNOWN, rig.runtime.reads.floorY(vent.x(), vent.z(), vent.y()),
                    "the column is read and is not open");
            assertTrue(rig.runtime.reads.cached(vent.x(), vent.z()));
            assertEquals(vent.y(), rig.volcano.ventFloor(vent));
            VentVisual drawn = rig.runtime.feed.state(rig.volcano, 0, 0, 1).vents().get(0);
            assertEquals(vent.y() + 1, drawn.y(), 1e-9, "the vent is drawn on its own height");
        }
    }

    /** A fissure's fountain lists its segments (P10d): each one's middle from the vent, share, half length and the strike; a pipe's none. */
    @Test
    void aFissureVentsFountainListsItsSegments() throws IOException {
        try (RuntimeRig rig = new RuntimeRig(24)) {
            var vent = rig.volcano.mainVent();
            rig.tick(20);
            rig.volcano.startGuided(vent.name(), me.alex4386.typhon.core.physics.EruptionClassifier.Style.HAWAIIAN, Double.NaN, 3600);
            me.alex4386.typhon.core.plumbing.ConduitState c = rig.volcano.plumbing.conduit(vent.name());
            for (int i = 0; i < 400 && (c.lastOutput == null || !(c.lastOutput.fountainHeightM > 0)); i++) rig.tick(1);
            assertTrue(c.system.erupting && c.lastOutput.fountainHeightM > 0, "a Hawaiian fountain");
            VentVisual.Fountain pipe = rig.runtime.feed.state(rig.volcano, 0, 0, 1).vents().get(0).fountain();
            assertNotNull(pipe);
            assertTrue(pipe.segments().isEmpty(), "a pipe's fountain has no segments");

            double strike = Math.atan2(3, 4), mpb = rig.volcano.scale().horizontalMetresPerBlock();
            me.alex4386.typhon.core.plumbing.FissureSegments.lay(c, strike, 4 * mpb, 4, 0.5, 1, 0.5);
            VentVisual drawn = rig.runtime.feed.state(rig.volcano, 0, 0, 1).vents().get(0);
            java.util.List<VentVisual.CurtainSegment> segments = drawn.fountain().segments();
            assertEquals(3, segments.size());
            double shares = 0;
            for (int i = 0; i < 3; i++) {
                VentVisual.CurtainSegment s = segments.get(i);
                assertEquals((i - 1) * 4 * 0.8, s.dx(), 1e-5, "segment " + i + " along the strike, from the vent's top centre");
                assertEquals((i - 1) * 4 * 0.6, s.dz(), 1e-5);
                assertEquals(2, s.halfLength(), 1e-5);
                assertEquals(strike, s.strike(), 1e-6);
                shares += s.share();
            }
            assertEquals(1, shares, 1e-6);
            // the flow splits as w³: the middle slot, twice as wide, carries eight times as much
            assertEquals(8, segments.get(1).share() / segments.get(0).share(), 1e-4);
            assertEquals(drawn, ((VolcanoVisual) VisualProtocol.decode(VisualProtocol.encode(new VolcanoVisual("v", 1, java.util.List.of(drawn)))))
                    .vents().get(0), "and on the wire");
        }
    }
}
