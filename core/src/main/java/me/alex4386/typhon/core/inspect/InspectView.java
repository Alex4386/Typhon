package me.alex4386.typhon.core.inspect;

import java.util.List;

/**
 * What a host shows an inspecting player without the mod: the line above the hotbar, the boss bar
 * and dust marking the sampled block and the pins. Built by the core; the host only draws it.
 *
 * @param barColour boss-bar colour in the order both hosts' enums have: 0 pink, 1 blue, 2 red,
 *                  3 green, 4 yellow, 5 purple, 6 white
 * @param markers x, y, z, rgb of each marked block (the sampled one first, then the pins)
 * @param panel every layer's line and the pins, for a host that has room for more than one line
 */
public record InspectView(String actionBar, String barTitle, float barFraction, int barColour, int[] markers, List<String> panel) {
    public static final int PINK = 0, BLUE = 1, RED = 2, GREEN = 3, YELLOW = 4, PURPLE = 5, WHITE = 6;

    public InspectView {
        panel = List.copyOf(panel);
    }
}
