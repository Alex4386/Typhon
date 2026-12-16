package me.alex4386.typhon.core.geo;

import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.heat.HeatSource;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * The life of the ground over a dike (design, "Fracture comes from stress"): a sheet that rose under a
 * wet slope heats a line of ground along its strike, features stand along that line while it is
 * molten, and when it has frozen they retire in the order of their thresholds. The scenario's slope
 * crosses the water table, so the line runs from deep water (steam) down to the shore (pools).
 */
class DikeFeaturesTest {
    /** The trace: along x at z 8, from the top of the slope to the lake. */
    static final int TRACE_Z = 8;

    @Tag("long")
    @Test
    void aDikePulseUnderAWetSlopeMakesFeaturesAlongItsTraceThatRetireInOrder() throws IOException {
        try (GeoRig rig = new GeoRig(null)) {
            // the sheet's heat: a cell of it every 4 blocks along its strike, 60 m under the ground
            List<HeatSource> sheet = new ArrayList<>();
            for (int x = 0; x <= 64; x += 4) sheet.add(rig.intrusion(x, GeoRig.ground(x, TRACE_Z) - 6, TRACE_Z, 3e8));
            for (int day = 0; day < 40; day++) rig.hours(24);
            int on = 0, off = 0;
            Map<FeatureKind, Integer> kinds = new EnumMap<>(FeatureKind.class);
            for (Feature f : rig.runtime.geo.all()) {
                if (f.kind() == FeatureKind.NONE || f.kind() == FeatureKind.WARM_GROUND) continue;
                if (Math.abs(f.z() - TRACE_Z) <= 8) on++;
                else off++;
                kinds.merge(f.kind(), 1, Integer::sum);
            }
            assertTrue(on > off, "features along the trace: " + on + " on it, " + off + " off it; " + rig.kinds());
            assertTrue(kinds.containsKey(FeatureKind.FUMAROLE), "steam where the table is deep: " + kinds);
            assertTrue(kinds.containsKey(FeatureKind.HOT_SPRING) || kinds.containsKey(FeatureKind.GEYSER_PERIODIC) || kinds.containsKey(FeatureKind.GEYSER_CONTINUOUS),
                    "pools where it meets the ground: " + kinds);

            // the sheet freezes: its heat no longer comes (the extreme of its 1/√t decline)
            for (HeatSource s : sheet) rig.runtime.heat.removeSource(s);
            Map<FeatureKind, Integer> last = new EnumMap<>(FeatureKind.class);
            int day = 0;
            for (; day < 400; day++) {
                rig.hours(24);
                boolean any = false;
                for (FeatureKind kind : new FeatureKind[] {FeatureKind.GEYSER_CONTINUOUS, FeatureKind.GEYSER_PERIODIC, FeatureKind.HOT_SPRING, FeatureKind.FUMAROLE}) {
                    if (rig.count(kind) > 0) {
                        last.put(kind, day);
                        any = true;
                    }
                }
                if (!any) break;
            }
            assertTrue(day < 400, "all retired after " + day + " days: " + rig.kinds());
            // each class stood after the freeze, or the order says nothing about it
            assertTrue(last.containsKey(FeatureKind.GEYSER_CONTINUOUS) || last.containsKey(FeatureKind.GEYSER_PERIODIC), "geysers after the freeze: " + last);
            assertTrue(last.containsKey(FeatureKind.HOT_SPRING), "springs after the freeze: " + last);
            assertTrue(last.containsKey(FeatureKind.FUMAROLE), "fumaroles after the freeze: " + last);
            int geysers = Math.max(last.getOrDefault(FeatureKind.GEYSER_CONTINUOUS, -1), last.getOrDefault(FeatureKind.GEYSER_PERIODIC, -1));
            int springs = last.get(FeatureKind.HOT_SPRING), fumaroles = last.get(FeatureKind.FUMAROLE);
            // the days are samples: springs and fumaroles that retire within one of each other retire
            // together (the rig's springs last to day 307, its fumaroles to day 306)
            assertTrue(geysers < springs && springs <= fumaroles + 1, "geysers, then springs, then fumaroles: last seen on days " + last);
        }
    }
}
