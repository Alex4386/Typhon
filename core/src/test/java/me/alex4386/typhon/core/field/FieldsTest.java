package me.alex4386.typhon.core.field;

import static org.junit.jupiter.api.Assertions.*;

import me.alex4386.typhon.core.inspect.InspectLayer;
import me.alex4386.typhon.core.inspect.InspectSample;
import me.alex4386.typhon.core.inspect.Inspector;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.plumbing.DeformationWriter;
import me.alex4386.typhon.core.testing.RuntimeRig;
import org.junit.jupiter.api.Test;

import java.io.IOException;

/** The read facade: what the ground's deformation wrote to blocks and still owes (products P20f). */
class FieldsTest {
    @Test
    void theSampleReadsTheWrittenAndOwedBlocks() throws IOException {
        try (RuntimeRig rig = new RuntimeRig(24)) {
            var plumbing = rig.runtime.plumbing;
            DeformationWriter w = plumbing.written;
            // a shallow dike under the volcano: the ground round it moves by whole blocks
            plumbing.deformation.dike(0, 0, 0, 2000, 100, 3000, 60, 0.25, 10);
            plumbing.deformation.drain(StepBudget.unlimited());
            w.scan(StepBudget.unlimited());
            assertTrue(w.owedColumns() > 0, "the dike owes moves");
            java.util.List<int[]> columns = new java.util.ArrayList<>();
            w.forEachOwed((x, z, up, east, north) -> {
                if (columns.size() < 64) columns.add(new int[] {x, z});
            });
            for (int x = -40; x <= 40; x += 8) for (int z = -40; z <= 40; z += 8) columns.add(new int[] {x, z});

            FieldSample f = new FieldSample();
            int[] blocks = new int[3];
            double[] step = new double[3];
            for (int[] at : columns) {
                int x = at[0], z = at[1];
                rig.runtime.fields.sample(x, 50, z, f);
                w.written(x, z, blocks);
                assertEquals(blocks[0], f.writtenUp);
                assertEquals(blocks[1], f.writtenEast);
                assertEquals(blocks[2], f.writtenNorth);
                w.owed(x, z, blocks);
                assertEquals(blocks[0], f.owedUp, "owed at " + x + ", " + z);
                w.step(x, z, step);
                assertEquals(step[2], f.stepUpM);
                assertEquals(Math.hypot(step[0], step[1]), f.stepSideM);
                assertEquals(w.crackDepth(x, z), f.crackDepth);
                assertEquals(w.ridge(x, z), f.ridge);
            }
            int ox = columns.get(0)[0], oz = columns.get(0)[1];
            rig.runtime.fields.sample(ox, 50, oz, f);
            int owing = f.owedUp;
            assertNotEquals(0, owing, "the first owing column owes blocks up");

            // the column writer pays the debt: the sample shows it written and nothing owed
            int writtenBefore = f.writtenUp;
            w.wrote(ox, oz, owing, 0, 0);
            rig.runtime.fields.sample(ox, 50, oz, f);
            assertEquals(writtenBefore + owing, f.writtenUp);
            assertEquals(0, f.owedUp);

            InspectSample s = rig.runtime.inspect.sample(ox, 50, oz);
            assertEquals(f.writtenUp, s.f.writtenUp);
            String line = Inspector.line(InspectLayer.GROUND, s);
            assertTrue(line.contains(String.format(java.util.Locale.ROOT, "written %+d up", f.writtenUp)), line);
            assertEquals(s.f.upM, InspectLayer.GROUND.value(s));
            InspectSample back = new InspectSample().slots(s.slots(), ox, 50, oz, 0, 0, s.volcano, s.reservoirId);
            assertEquals(line, Inspector.line(InspectLayer.GROUND, back), "a client with the mod shows the same line");
        }
    }
}
