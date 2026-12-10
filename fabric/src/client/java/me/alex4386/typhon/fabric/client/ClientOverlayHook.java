package me.alex4386.typhon.fabric.client;

import me.alex4386.typhon.core.visual.InspectCells;

/**
 * Where the inspect overlay goes: the square of cells around the looked-at block that the server
 * sends while the overlay is on. Drawing them as translucent quads on the blocks' top faces belongs to
 * the rendering stage; until then the client keeps the last square ({@link #last}) and draws nothing.
 */
public interface ClientOverlayHook {
    /** A new square arrived. Client thread. */
    void cells(InspectCells cells);

    /** The overlay was turned off or the session ended. */
    void clear();

    /** The hook in use: keeps the last square for the HUD and debugging, and draws nothing. */
    final class Keep implements ClientOverlayHook {
        public InspectCells last;

        @Override
        public void cells(InspectCells cells) {
            last = cells;
        }

        @Override
        public void clear() {
            last = null;
        }
    }
}
