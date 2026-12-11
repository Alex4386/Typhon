package me.alex4386.typhon.core.visual;

import static org.junit.jupiter.api.Assertions.*;

import me.alex4386.typhon.core.palette.PaletteCells;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.platform.Palette.SilicaClass;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.testing.RuntimeRig;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** {@code PALETTE}: the wire, what the store gives a client, what the feed sends, and the client's swap bookkeeping. */
class PaletteSectionTest {
    private static final PaletteSection.Entry RHYOLITE = new PaletteSection.Entry("minecraft:granite", "typhon:rhyolite"),
            SCORIA = new PaletteSection.Entry("minecraft:blackstone", "typhon:scoria"),
            ASH = new PaletteSection.Entry("minecraft:gray_concrete_powder", "typhon:ash");

    private static PaletteSection section(long key, List<PaletteSection.Entry> entries, int... localIndex) {
        byte[] indices = new byte[4096];
        for (int i = 0; i < localIndex.length; i += 2) indices[localIndex[i]] = (byte) localIndex[i + 1];
        return PaletteSection.of(key, entries, indices);
    }

    @Test
    void sectionsSurviveTheWireAtEveryWidth() throws IOException {
        long key = Keys.section(-3, 4, 1_000_000);
        for (int n : new int[] {0, 1, 2, 3, 7, 15, 31, 200, 255}) {
            List<PaletteSection.Entry> entries = new ArrayList<>();
            for (int i = 0; i < n; i++) entries.add(new PaletteSection.Entry("minecraft:v" + i, "typhon:m" + i));
            byte[] indices = new byte[4096];
            for (int i = 0; i < 4096; i++) indices[i] = (byte) (n == 0 ? 0 : (i * 31 + 7) % (n + 1));
            PaletteSection s = PaletteSection.of(key, entries, indices);
            byte[] bytes = VisualProtocol.encode(s);
            PaletteSection back = (PaletteSection) VisualProtocol.decode(bytes);
            assertEquals(key, back.sectionKey());
            assertEquals(entries, back.entries());
            for (int i = 0; i < 4096; i++) assertEquals(indices[i] & 0xFF, back.index(i), "block " + i + " of " + n);
            assertArrayEquals(bytes, VisualProtocol.encode(back));
        }
        // one entry packs a bit a block: 512 bytes for the section
        assertEquals(64, PaletteSection.words(1));
        assertEquals(1 + 8 + 1 + 4096 / 8 + 2 * 2 + "minecraft:granite".length() + "typhon:rhyolite".length(),
                VisualProtocol.encode(section(key, List.of(RHYOLITE), 5, 1)).length);
    }

    @Test
    void aBrokenSectionIsRefused() {
        byte[] bytes = VisualProtocol.encode(section(1, List.of(RHYOLITE, SCORIA, ASH), 0, 3));
        assertThrows(IOException.class, () -> VisualProtocol.decode(java.util.Arrays.copyOf(bytes, bytes.length - 1)), "cut short");
        // three entries and two take 2 bits a block alike: the same words with the count at 2 hold an index past the entries
        assertThrows(IllegalArgumentException.class, () -> PaletteSection.of(1, List.of(RHYOLITE), indicesWith(0, 2)));
        assertThrows(IOException.class, () -> VisualProtocol.decode(withCount(bytes, 2)), "an index past the entries");
    }

    private static byte[] indicesWith(int local, int index) {
        byte[] b = new byte[4096];
        b[local] = (byte) index;
        return b;
    }

    /** The message of three entries re-written with fewer: the last entry is dropped, the packed words stay (2 bits a block either way). */
    private static byte[] withCount(byte[] bytes, int n) throws IOException {
        java.io.DataInputStream in = new java.io.DataInputStream(new java.io.ByteArrayInputStream(bytes));
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        java.io.DataOutputStream o = new java.io.DataOutputStream(out);
        o.writeByte(in.readUnsignedByte());
        o.writeLong(in.readLong());
        int had = in.readUnsignedByte();
        o.writeByte(n);
        for (int i = 0; i < had; i++) {
            String v = in.readUTF(), m = in.readUTF();
            if (i < n) {
                o.writeUTF(v);
                o.writeUTF(m);
            }
        }
        o.write(in.readAllBytes());
        return out.toByteArray();
    }

    @Test
    void theStoreGivesTheClientEachStandInWithItsModBlock() {
        PaletteCells cells = new PaletteCells(null);
        cells.book(1, 70, 2, BlockKind.RHYOLITE, SilicaClass.NONE, "minecraft:granite");
        cells.book(2, 70, 2, BlockKind.RHYOLITE, SilicaClass.NONE, "minecraft:granite");
        cells.book(3, 71, 2, BlockKind.ASH, SilicaClass.INTERMEDIATE, "minecraft:gray_concrete_powder");
        cells.book(4, 71, 2, BlockKind.ASH, SilicaClass.MAFIC, "minecraft:black_concrete_powder");
        long key = Keys.sectionOf(1, 70, 2);
        List<Long> seen = new ArrayList<>();
        cells.sectionsNear(0, 0, 32, (k, stamp) -> seen.add(k));
        assertEquals(List.of(key), seen);

        PaletteSection s = cells.clientSection(key);
        assertEquals(3, s.entries().size(), "the two ash classes are two vanilla blocks shown as one mod block");
        assertEquals(RHYOLITE, s.entry(Keys.local(1, 70, 2)));
        assertEquals(RHYOLITE, s.entry(Keys.local(2, 70, 2)));
        assertEquals(ASH, s.entry(Keys.local(3, 71, 2)));
        assertEquals(new PaletteSection.Entry("minecraft:black_concrete_powder", "typhon:ash"), s.entry(Keys.local(4, 71, 2)));
        assertNull(s.entry(Keys.local(0, 70, 2)));

        long[] stamp = new long[1];
        cells.sectionsNear(0, 0, 32, (k, st) -> stamp[0] = st);
        cells.drop(1, 70, 2);
        cells.drop(2, 70, 2);
        cells.drop(3, 71, 2);
        cells.drop(4, 71, 2);
        long[] after = new long[1];
        cells.sectionsNear(0, 0, 32, (k, st) -> after[0] = st);
        assertTrue(after[0] > stamp[0], "a change stamps the section anew");
        assertTrue(cells.clientSection(key).entries().isEmpty(), "and an emptied section is still visited, to clear the client");
        List<Long> far = new ArrayList<>();
        cells.sectionsNear(10_000, 0, 32, (k, st) -> far.add(k));
        assertTrue(far.isEmpty());
    }

    @Test
    void theFeedSendsStandInsNearAPlayerOncePerChange() throws IOException {
        try (RuntimeRig rig = new RuntimeRig(24)) {
            rig.global.set(Settings.VISUAL_BYTES_PER_TICK, 1 << 20);
            UUID id = UUID.randomUUID(), vanillaId = UUID.randomUUID();
            Viewer v = rig.runtime.feed.viewer(id), vanilla = rig.runtime.feed.viewer(vanillaId);
            v.mod(VisualProtocol.VERSION);
            v.at(0, 70, 0, 160);
            vanilla.at(0, 70, 0, 160);
            rig.world.setPaletteId(1, 70, 2, "minecraft:granite"); // the store's checks find the stand-in there
            rig.runtime.cells.book(1, 70, 2, BlockKind.RHYOLITE, SilicaClass.NONE, "minecraft:granite");
            RuntimeRig.Received got = new RuntimeRig.Received(), none = new RuntimeRig.Received();
            Runnable run = () -> {
                for (int t = 0; t < 2 * VisualFeed.PALETTE_TICKS; t++) {
                    rig.runtime.feed.seen(v);
                    rig.runtime.feed.seen(vanilla);
                    rig.tick(1);
                    rig.drain(id, got);
                    rig.drain(vanillaId, none);
                }
            };
            run.run();
            List<PaletteSection> sent = palettes(got);
            assertEquals(1, sent.size());
            assertEquals(RHYOLITE, sent.getFirst().entry(Keys.local(1, 70, 2)));
            assertEquals(0, vanilla.bytes(), "a vanilla client gets none");

            run.run();
            assertEquals(1, palettes(got).size(), "unchanged: not sent again");

            rig.runtime.cells.drop(1, 70, 2);
            run.run();
            sent = palettes(got);
            assertEquals(2, sent.size());
            assertTrue(sent.getLast().entries().isEmpty(), "the emptied section clears the client");

            UUID lateId = UUID.randomUUID();
            Viewer late = rig.runtime.feed.viewer(lateId);
            late.mod(VisualProtocol.VERSION);
            late.at(0, 70, 0, 160);
            RuntimeRig.Received lateGot = new RuntimeRig.Received();
            for (int t = 0; t < 2 * VisualFeed.PALETTE_TICKS; t++) {
                rig.runtime.feed.seen(late);
                rig.tick(1);
                rig.drain(lateId, lateGot);
            }
            assertTrue(palettes(lateGot).isEmpty(), "a section with nothing in it is not sent to a client that never had entries there");
        }
    }

    private static List<PaletteSection> palettes(RuntimeRig.Received got) throws IOException {
        List<PaletteSection> out = new ArrayList<>();
        Reassembler r = new Reassembler();
        for (byte[] m : got.messages) {
            VisualMessage whole = r.accept(m, 0);
            if (whole instanceof PaletteSection p) out.add(p);
        }
        return out;
    }

    // ---- the client's bookkeeping, with strings for blocks ----

    private static PaletteOverlay<String> overlay(String... missing) {
        return new PaletteOverlay<>(id -> List.of(missing).contains(id) ? null : id);
    }

    @Test
    void aBlockTheServerSendsIsShownAsTheModBlockOfItsEntry() {
        PaletteOverlay<String> o = overlay();
        long key = Keys.sectionOf(17, 64, -1);
        int local = Keys.local(17, 64, -1);
        assertEquals("minecraft:granite", o.shown(17, 64, -1, "minecraft:granite"), "nothing known yet");
        o.put(section(key, List.of(RHYOLITE), local, 1));
        assertEquals("typhon:rhyolite", o.shown(17, 64, -1, "minecraft:granite"));
        assertEquals("minecraft:stone", o.shown(17, 64, -1, "minecraft:stone"), "the block changed: the entry does not apply");
        assertEquals("minecraft:granite", o.shown(18, 64, -1, "minecraft:granite"), "no entry there");
        assertEquals(1, o.size());
        o.put(new PaletteSection(key, List.of(), new long[0]));
        assertEquals(0, o.size(), "an empty section is dropped");
        assertEquals("minecraft:granite", o.shown(17, 64, -1, "minecraft:granite"));
    }

    @Test
    void anUpdateSwapsInNewEntriesAndRevertsTheOnesThatWent() {
        PaletteOverlay<String> o = overlay();
        long key = Keys.section(0, 4, 0);
        PaletteSection before = section(key, List.of(RHYOLITE, ASH), 0, 1, 1, 2, 2, 1);
        assertNull(o.put(before));
        // the chunk arrives: every block is fresh from the server
        assertEquals("typhon:rhyolite", o.swap("minecraft:granite", null, before, 0));
        assertEquals("typhon:ash", o.swap("minecraft:gray_concrete_powder", null, before, 1));
        assertNull(o.swap("minecraft:stone", null, before, 2), "the block is no longer the stand-in");
        assertNull(o.swap("typhon:rhyolite", before, before, 0), "already swapped");

        PaletteSection after = section(key, List.of(new PaletteSection.Entry("minecraft:black_concrete_powder", "typhon:ash"), SCORIA), 1, 1, 3, 2);
        assertSame(before, o.put(after));
        assertEquals("minecraft:granite", o.swap("typhon:rhyolite", before, after, 0), "its entry went: back to what the server holds");
        assertEquals("minecraft:gray_concrete_powder", o.swap("typhon:ash", before, after, 1),
                "same mod block, but the entry is for another vanilla block: the server's block is not that one");
        assertEquals("typhon:scoria", o.swap("minecraft:blackstone", before, after, 3), "a new entry");
        assertNull(o.swap("minecraft:dirt", before, after, 4));
    }

    @Test
    void anEntryWhoseBlockTheClientLacksIsNone() {
        PaletteOverlay<String> o = overlay("typhon:rhyolite");
        long key = Keys.section(0, 0, 0);
        PaletteSection s = section(key, List.of(RHYOLITE), 0, 1);
        o.put(s);
        assertEquals("minecraft:granite", o.shown(0, 0, 0, "minecraft:granite"));
        assertNull(o.swap("minecraft:granite", null, s, 0));
    }
}
