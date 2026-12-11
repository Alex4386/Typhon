package me.alex4386.typhon.core.visual;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import me.alex4386.typhon.core.platform.Keys;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * The client's side of {@code PALETTE}: the last {@link PaletteSection} of each section, and which
 * block a position shows. The client keeps a section until it leaves the world (or dimension), as the
 * server does not send a section again that it sent unchanged. Ids resolve to the client's blocks
 * ({@code B}) once per entry; an id the client does not know (no such block) is treated as no entry.
 * One thread only (the client's).
 */
public final class PaletteOverlay<B> {
    private final Long2ObjectOpenHashMap<PaletteSection> sections = new Long2ObjectOpenHashMap<>();
    private final Function<String, B> blocks;
    private final Map<String, B> resolved = new HashMap<>();

    /** @param blocks the client's block of an id, or null where it has none */
    public PaletteOverlay(Function<String, B> blocks) {
        this.blocks = blocks;
    }

    /** Takes a section's message; answers what was kept for the section before, or null. A section with no entries is dropped. */
    public PaletteSection put(PaletteSection section) {
        return section.entries().isEmpty() ? sections.remove(section.sectionKey()) : sections.put(section.sectionKey(), section);
    }

    public PaletteSection section(long sectionKey) {
        return sections.get(sectionKey);
    }

    public int size() {
        return sections.size();
    }

    public void clear() {
        sections.clear();
    }

    /** The client's block of an id, or null. */
    public B block(String id) {
        if (id == null) return null;
        if (resolved.containsKey(id)) return resolved.get(id); // null too: a block the client lacks
        B block = blocks.apply(id);
        resolved.put(id, block);
        return block;
    }

    /** The vanilla block of the entry of a block in a section, or null for none (or an entry whose blocks the client lacks). */
    public B vanilla(PaletteSection section, int local) {
        PaletteSection.Entry e = section == null ? null : section.entry(local);
        return e == null || block(e.modId()) == null ? null : block(e.vanillaId());
    }

    /** The mod block of the entry of a block in a section, or null. */
    public B mod(PaletteSection section, int local) {
        PaletteSection.Entry e = section == null ? null : section.entry(local);
        return e == null || block(e.vanillaId()) == null ? null : block(e.modId());
    }

    /**
     * What a block the server just sent ({@code block}) is shown as: the mod block where the section
     * has an entry for it with that vanilla block, else the block itself.
     */
    public B shown(int x, int y, int z, B block) {
        if (sections.isEmpty()) return block;
        PaletteSection section = sections.get(Keys.sectionOf(x, y, z));
        if (section == null) return block;
        int local = Keys.local(x, y, z);
        B vanilla = vanilla(section, local);
        return vanilla != null && vanilla == block ? mod(section, local) : block;
    }

    /**
     * The block to set where the client shows {@code current} and the section's entries went from
     * {@code before} to {@code after} (either may be null: none), or null for no change. A block that
     * shows an earlier entry's mod block which the new entries no longer ask for goes back to that
     * entry's vanilla block (what the server holds there); then a block that is an entry's vanilla
     * block becomes its mod block.
     */
    public B swap(B current, PaletteSection before, PaletteSection after, int local) {
        B was = current;
        B oldVanilla = vanilla(before, local), oldMod = mod(before, local);
        B vanilla = vanilla(after, local), mod = mod(after, local);
        if (oldMod != null && current == oldMod && (oldMod != mod || oldVanilla != vanilla)) current = oldVanilla;
        if (vanilla != null && current == vanilla) current = mod;
        return current == was ? null : current;
    }
}
