package me.alex4386.typhon.fabric.client;

import me.alex4386.typhon.core.inspect.InspectLayer;
import me.alex4386.typhon.core.inspect.InspectSample;
import me.alex4386.typhon.core.inspect.Inspector;
import me.alex4386.typhon.core.visual.InspectControl;
import me.alex4386.typhon.core.visual.InspectState;
import me.alex4386.typhon.core.visual.VisualProtocol;
import me.alex4386.typhon.fabric.TyphonMod;
import me.alex4386.typhon.fabric.VisualPayload;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;

/**
 * The inspect panel of a client with the mod: every layer's line for the sampled block at once (the
 * one in use marked), and the pins as rows with a sparkline of their last values. The numbers come
 * in {@code INSPECT} messages; the lines are the core's, so they read as the vanilla action bar does.
 * Keys (unbound until the player binds them) send {@code INSPECT_CONTROL}: next layer, pin the looked-at
 * block, overlay on/off, probe deeper and shallower. Scrolling while sneaking with the tool is handled
 * by the server for every client alike.
 */
public final class InspectHud {
    private InspectHud() {}

    /** A message older than this many client ticks is not drawn: inspect was turned off, or the player left its world. */
    private static final long STALE_TICKS = 40;

    /** The last message and the client tick it arrived at. Client thread only. */
    static InspectState state;
    static long stateTick;
    static final ClientOverlayHook.Keep overlay = new ClientOverlayHook.Keep();
    private static final InspectSample sample = new InspectSample();

    private static final KeyMapping.Category CATEGORY = KeyMapping.Category.register(Identifier.fromNamespaceAndPath(TyphonMod.MOD_ID, "inspect"));
    private static KeyMapping layer, pin, overlayKey, deeper, shallower;

    static void registerKeys() {
        layer = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.typhon.inspect.layer", InputConstants.UNKNOWN.getValue(), CATEGORY));
        pin = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.typhon.inspect.pin", InputConstants.UNKNOWN.getValue(), CATEGORY));
        overlayKey = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.typhon.inspect.overlay", InputConstants.UNKNOWN.getValue(), CATEGORY));
        deeper = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.typhon.inspect.deeper", InputConstants.UNKNOWN.getValue(), CATEGORY));
        shallower = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.typhon.inspect.shallower", InputConstants.UNKNOWN.getValue(), CATEGORY));
    }

    /** Sends a control for each key pressed; only to a server that answered the hello. */
    static void keys(long tick) {
        boolean live = TyphonClient.serverSoftware != null;
        while (layer.consumeClick()) if (live) control(InspectControl.LAYER_NEXT, 0);
        while (pin.consumeClick()) if (live) control(InspectControl.PIN, 0);
        while (overlayKey.consumeClick()) if (live) control(state != null && state.overlay() ? InspectControl.OVERLAY_OFF : InspectControl.OVERLAY_ON, 0);
        while (deeper.consumeClick()) if (live) control(InspectControl.DEPTH, (state == null ? 0 : state.probeDepth()) + 1);
        while (shallower.consumeClick()) if (live) control(InspectControl.DEPTH, Math.max(0, (state == null ? 0 : state.probeDepth()) - 1));
        if (state != null && tick - stateTick > STALE_TICKS) {
            state = null;
            overlay.clear();
        }
    }

    private static void control(int op, int arg) {
        ClientPlayNetworking.send(new VisualPayload(new InspectControl(op, arg)));
    }

    static void received(InspectState message, long tick) {
        state = message;
        stateTick = tick;
        if (!message.overlay()) overlay.clear();
    }

    static void clear() {
        state = null;
        overlay.clear();
    }

    static void draw(GuiGraphicsExtractor graphics, DeltaTracker delta) {
        Minecraft client = Minecraft.getInstance();
        InspectState s = state;
        if (s == null || client.player == null || client.getDebugOverlay().showDebugScreen()) return;
        InspectLayer shown = InspectLayer.of(s.layer());
        if (shown == null) return;
        var font = client.font;
        int width = 0, x = 4, y = 4;
        String title = "Inspect: " + Inspector.title(shown) + (s.hasTarget() ? " at " + s.x() + " " + s.y() + " " + s.z() : ", look at a block")
                + (s.probeDepth() > 0 ? " (" + s.probeDepth() + " blocks down)" : "") + (s.overlay() ? ", overlay" : "");
        java.util.List<String> lines = new java.util.ArrayList<>();
        lines.add(title);
        if (s.hasTarget()) {
            sample.slots(s.values(), s.x(), s.y(), s.z(), s.kind(), s.probeDepth(), s.volcano(), s.reservoirId());
            for (InspectLayer l : InspectLayer.values()) lines.add((l == shown ? "> " : "  ") + Inspector.line(l, sample));
        }
        for (InspectState.Pin p : s.pins()) lines.add(String.format(java.util.Locale.ROOT, "pin %s (%d %d %d): %s", p.label(), p.x(), p.y(), p.z(),
                Inspector.value(shown, p.last())));
        for (String line : lines) width = Math.max(width, font.width(line));
        int sparkX = x + width + 6, sparkW = 4 * 16, rowH = 10;
        int x2 = (s.pins().isEmpty() ? x + width : sparkX + sparkW) + 4;
        int x1 = Math.max(4, client.getWindow().getGuiScaledWidth() - x2 - 4);
        int shift = x1 - x;
        graphics.fill(x1 - 3, y - 3, x2 + shift + 3, y + lines.size() * rowH + 1, 0x90000000);
        for (int i = 0; i < lines.size(); i++) graphics.text(font, lines.get(i), x1, y + i * rowH, i == 0 ? 0xFFFFD27F : 0xFFFFFFFF, true);
        // the pins' sparklines, each scaled to its own range
        int first = lines.size() - s.pins().size();
        for (int i = 0; i < s.pins().size(); i++) {
            float[] h = s.pins().get(i).history();
            float lo = Float.POSITIVE_INFINITY, hi = Float.NEGATIVE_INFINITY;
            for (float v : h) if (v == v) {
                lo = Math.min(lo, v);
                hi = Math.max(hi, v);
            }
            if (!(hi >= lo)) continue;
            int top = y + (first + i) * rowH, base = top + rowH - 2;
            for (int j = 0; j < h.length; j++) {
                if (!(h[j] == h[j])) continue;
                int bar = hi > lo ? 1 + Math.round((h[j] - lo) / (hi - lo) * (rowH - 4)) : 1;
                int bx = sparkX + shift + j * 4;
                graphics.fill(bx, base - bar, bx + 3, base, 0xFF7FD4FF);
            }
        }
    }

    /** Whether the panel has something to draw, for tests. */
    static boolean shown() {
        return state != null;
    }

    /** The protocol version this client speaks. */
    static int version() {
        return VisualProtocol.VERSION;
    }
}
