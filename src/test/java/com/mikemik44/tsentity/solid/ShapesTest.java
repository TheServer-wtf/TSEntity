package com.mikemik44.tsentity.solid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import com.mikemik44.tsentity.culling.Models;

/** Collision boxes from model elements: exact when few, merged (never smaller) when many. */
class ShapesTest {

    private static final Matrix4f PX = new Matrix4f().scale(1 / 16f);   // model pixels to blocks

    private static List<Vector3f> elements(float[]... boxes) {
        List<Vector3f> out = new ArrayList<>();
        for (float[] b : boxes) out.addAll(Models.box(b[0], b[1], b[2], b[3], b[4], b[5]));
        return out;
    }

    @Test
    void elementCount() {
        assertEquals(2, Shapes.elementCount(elements(new float[] {0, 0, 0, 1, 1, 1}, new float[] {2, 2, 2, 3, 3, 3})));
        assertEquals(-1, Shapes.elementCount(new ArrayList<>(List.of(new Vector3f(), new Vector3f()))));
    }

    /** A table: a top and four legs, 5 elements, under the default 6: every element exactly. */
    @Test
    void fewElementsStayExact() {
        List<Vector3f> table = elements(new float[] {0, 14, 0, 16, 16, 16}, new float[] {1, 0, 1, 3, 14, 3},
                new float[] {13, 0, 1, 15, 14, 3}, new float[] {1, 0, 13, 3, 14, 15}, new float[] {13, 0, 13, 15, 14, 15});
        List<Box> boxes = Shapes.boxes(List.of(new Shapes.Part(table, PX)), 6);
        assertEquals(5, boxes.size());
        double[] leg = boxes.get(1).bounds();
        assertEquals(1 / 16.0, leg[0], 1e-6);
        assertEquals(0, leg[1], 1e-6);
        assertEquals(14 / 16.0, leg[4], 1e-6);
    }

    /** A turned element (as Models turns it in place) stays turned: its box has exactly its corners. */
    @Test
    void turnedElementIsExact() {
        List<Vector3f> cs = new ArrayList<>(Models.box(4, 0, 4, 12, 2, 12));
        Matrix4f turn = new Matrix4f().translate(8, 1, 8).rotateZ((float) Math.toRadians(22.5)).translate(-8, -1, -8);
        for (Vector3f c : cs) turn.transformPosition(c);
        Box b = Shapes.boxes(List.of(new Shapes.Part(cs, PX)), 6).get(0);
        double[][] got = b.corners();
        for (int i = 0; i < 8; i++) {
            assertEquals(cs.get(i).x / 16, got[i][0], 1e-5);
            assertEquals(cs.get(i).y / 16, got[i][1], 1e-5);
            assertEquals(cs.get(i).z / 16, got[i][2], 1e-5);
        }
    }

    /** Many elements merge down to the budget, and every element is still inside some box. */
    @Test
    void manyElementsMergeAndHoldEverything() {
        for (int n : new int[] {20, 300}) {
            Random r = new Random(n);
            float[][] els = new float[n][];
            for (int i = 0; i < n; i++) {
                float x = r.nextInt(14), y = r.nextInt(14), z = r.nextInt(14);
                els[i] = new float[] {x, y, z, x + 1 + r.nextInt(2), y + 1 + r.nextInt(2), z + 1 + r.nextInt(2)};
            }
            List<Box> boxes = Shapes.boxes(List.of(new Shapes.Part(elements(els), PX)), 4);
            assertTrue(boxes.size() <= 4 && !boxes.isEmpty(), n + " elements: " + boxes.size() + " boxes");
            for (float[] e : els) {
                boolean held = false;
                for (Box b : boxes) {
                    double[] bb = b.bounds();
                    held |= bb[0] <= e[0] / 16 + 1e-5 && bb[1] <= e[1] / 16 + 1e-5 && bb[2] <= e[2] / 16 + 1e-5
                            && bb[3] >= e[3] / 16 - 1e-5 && bb[4] >= e[4] / 16 - 1e-5 && bb[5] >= e[5] / 16 - 1e-5;
                }
                assertTrue(held, "element " + java.util.Arrays.toString(e) + " is outside every box");
            }
        }
    }

    /** Merging keeps far-apart parts apart: two legs far from each other and a top become top + leg + leg. */
    @Test
    void mergesTheCheapestPairFirst() {
        List<float[]> out = Shapes.simplify(List.of(new float[] {0, 0, 0, 1, 10, 1}, new float[] {0, 10, 0, 16, 11, 16},
                new float[] {15, 0, 15, 16, 10, 16}, new float[] {0, 0, 1, 1, 10, 2}), 3);
        assertEquals(3, out.size());
        // the two touching legs at x 0..1 merged; the far leg is alone
        boolean merged = false;
        for (float[] b : out) merged |= b[0] == 0 && b[2] == 0 && b[5] == 2 && b[4] == 10;
        assertTrue(merged);
    }

    @Test
    void cornersGoThroughTheMatrix() {
        float[] c = Shapes.corners(List.of(new Shapes.Part(elements(new float[] {0, 0, 0, 16, 16, 16}), PX)));
        assertEquals(24, c.length);
        assertEquals(1, c[3 * 7], 1e-6);                     // corner 7 is (16, 16, 16) px = (1, 1, 1)
        assertEquals(1, c[3 * 7 + 1], 1e-6);
    }

    /** A leg leaning by 22.5 degrees rests on its bottom face's higher corners, not on its lowest edge. */
    @Test
    void feetSinkReachesTheHigherBottomCorners() {
        List<Vector3f> leg = new ArrayList<>(Models.box(0, 0, 0, 2, 10, 2));
        Matrix4f lean = new Matrix4f().rotateZ((float) Math.toRadians(22.5));
        for (Vector3f c : leg) lean.transformPosition(c);
        float[] corners = Shapes.corners(List.of(new Shapes.Part(leg, PX)));
        assertEquals(2 / 16.0 * Math.sin(Math.toRadians(22.5)), Shapes.feetSink(corners), 1e-5);
        assertEquals(0, Shapes.feetSink(Shapes.corners(List.of(new Shapes.Part(Models.box(0, 0, 0, 2, 10, 2), PX)))), 1e-6);
    }
}
