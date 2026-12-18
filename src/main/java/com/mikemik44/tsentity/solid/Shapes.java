package com.mikemik44.tsentity.solid;

import java.util.ArrayList;
import java.util.List;

import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Collision boxes for a display's model (/tsentity shift and settle), from the same model data the culling fit reads.
 * <p>
 * A model's corners come from {@code culling.Models} as whole elements: every element (each cube in the model file,
 * after its own rotation) adds exactly 8 corners in {@code Models.box} order, and so do the stand-in shapes for
 * vanilla items and blocks. So every 8 corners in a list are one element.
 * <p>
 * <b>Simplified boxes.</b> Each element could be its own box, but a prop with 80 cubes would then cost 80 boxes in
 * every overlap test. A model with at most {@code max} elements (default 6, config collision.max-boxes) keeps them all
 * exactly, each as the parallelepiped its corners make (turned elements stay turned). A bigger model is simplified in
 * model space: each element becomes the axis-aligned box around its corners, and the two boxes whose merger adds the
 * least empty room are merged, again and again, until {@code max} are left. A table (top and four legs) stays exact;
 * a detailed chair becomes a seat, a back and leg blocks. Merged boxes are never smaller than what they hold, so a
 * settled prop can rest slightly high (by the empty room a merge added), never sunk.
 */
public final class Shapes {

    private Shapes() {
    }

    /** One part of a drawn model: its corners (model units, whole elements of 8) and the matrix to blocks. */
    public record Part(List<Vector3f> corners, Matrix4f matrix) {}

    /** How many elements a corner list holds (8 corners each); -1 when it isn't whole elements. */
    public static int elementCount(List<Vector3f> corners) {
        return corners.size() % 8 == 0 ? corners.size() / 8 : -1;
    }

    /**
     * The collision boxes (in blocks, in the matrix's frame: from the entity for a display) for these parts, at most
     * {@code max} in all (every part keeps at least one).
     */
    public static List<Box> boxes(List<Part> parts, int max) {
        int total = 0;
        for (Part p : parts) total += Math.max(1, elementCount(p.corners()));
        List<Box> out = new ArrayList<>();
        for (Part p : parts) {
            if (p.corners().isEmpty()) continue;
            int els = elementCount(p.corners());
            if (els > 0 && total <= max) {
                for (int e = 0; e < els; e++) out.add(exact(p.corners(), e, p.matrix()));
                continue;
            }
            // a share of the budget by size, at least one box each
            int budget = Math.max(1, (int) Math.floor((double) max * Math.max(1, els) / total));
            List<float[]> aabbs = els > 0 ? elementAabbs(p.corners()) : List.of(aabb(p.corners(), 0, p.corners().size()));
            for (float[] b : simplify(aabbs, budget)) out.add(Box.of(p.matrix(), b[0], b[1], b[2], b[3], b[4], b[5]));
        }
        return out;
    }

    /** Element e of a corner list, exactly: the parallelepiped its 8 corners make, through the matrix. */
    static Box exact(List<Vector3f> corners, int e, Matrix4f m) {
        double[][] c = new double[8][];
        Vector3f v = new Vector3f();
        for (int i = 0; i < 8; i++) {
            m.transformPosition(corners.get(e * 8 + i), v);
            c[i] = new double[] {v.x, v.y, v.z};
        }
        return Box.fromCorners(c);
    }

    /** Each element's axis-aligned box in model units: {x0, y0, z0, x1, y1, z1}. */
    public static List<float[]> elementAabbs(List<Vector3f> corners) {
        List<float[]> out = new ArrayList<>();
        for (int i = 0; i + 8 <= corners.size(); i += 8) out.add(aabb(corners, i, i + 8));
        return out;
    }

    static float[] aabb(List<Vector3f> corners, int from, int to) {
        float[] b = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
        for (int i = from; i < to; i++) {
            Vector3f c = corners.get(i);
            b[0] = Math.min(b[0], c.x); b[1] = Math.min(b[1], c.y); b[2] = Math.min(b[2], c.z);
            b[3] = Math.max(b[3], c.x); b[4] = Math.max(b[4], c.y); b[5] = Math.max(b[5], c.z);
        }
        return b;
    }

    /**
     * Merge axis-aligned boxes down to at most {@code max}: each round merges the pair whose merger adds the least
     * volume (the merged box's volume minus both boxes'). Flat boxes count as a hundredth of a unit thick so merging two
     * far-apart planes still costs what it should. Every input box ends up inside some output box.
     * <p>
     * Each round looks at every pair, so a model with hundreds of elements is first binned: elements whose middles fall
     * in the same cell of a 4x4x4 grid over the model become one box (at most 64 left), then merged as above.
     */
    public static List<float[]> simplify(List<float[]> boxes, int max) {
        List<float[]> bs = boxes.size() > PREBIN ? binned(boxes) : new ArrayList<>();
        if (bs.isEmpty()) for (float[] b : boxes) bs.add(b.clone());
        max = Math.max(1, max);
        while (bs.size() > max) {
            int bi = 0, bj = 1;
            double best = Double.MAX_VALUE;
            for (int i = 0; i < bs.size(); i++) {
                for (int j = i + 1; j < bs.size(); j++) {
                    float[] m = merge(bs.get(i), bs.get(j));
                    double cost = volume(m) - volume(bs.get(i)) - volume(bs.get(j));
                    if (cost < best) {
                        best = cost;
                        bi = i;
                        bj = j;
                    }
                }
            }
            float[] m = merge(bs.get(bi), bs.get(bj));
            bs.remove(bj);
            bs.set(bi, m);
        }
        return bs;
    }

    /** Above this many boxes, {@link #simplify} bins them first. */
    static final int PREBIN = 64;

    /** Boxes merged per cell of a 4x4x4 grid over all of them (by each box's middle). */
    static List<float[]> binned(List<float[]> boxes) {
        float[] all = boxes.get(0).clone();
        for (float[] b : boxes) all = merge(all, b);
        float[][] cells = new float[64][];
        for (float[] b : boxes) {
            int k = 0;
            for (int ax = 0; ax < 3; ax++) {
                float size = all[ax + 3] - all[ax];
                int c = size <= 0 ? 0 : (int) Math.min(3, Math.max(0, ((b[ax] + b[ax + 3]) / 2 - all[ax]) / size * 4));
                k = k * 4 + c;
            }
            cells[k] = cells[k] == null ? b.clone() : merge(cells[k], b);
        }
        List<float[]> out = new ArrayList<>();
        for (float[] c : cells) if (c != null) out.add(c);
        return out;
    }

    static float[] merge(float[] a, float[] b) {
        return new float[] {Math.min(a[0], b[0]), Math.min(a[1], b[1]), Math.min(a[2], b[2]),
                Math.max(a[3], b[3]), Math.max(a[4], b[4]), Math.max(a[5], b[5])};
    }

    static double volume(float[] b) {
        return Math.max(0.01, b[3] - b[0]) * Math.max(0.01, b[4] - b[1]) * Math.max(0.01, b[5] - b[2]);
    }

    /**
     * How far a model standing on tilted feet may sink into what it stands on (blocks): its lowest point is a leaning
     * leg's corner, so resting that on the floor leaves the flat feet floating. The feet are flat on the floor when
     * each leg's highest bottom corner is on it: every element's fourth-lowest corner, the lowest of them all. The same
     * rule as FramePlacement.flush, for models Culling.feet names. {@code corners}: whole elements, as x, y, z triples.
     */
    public static double feetSink(float[] corners) {
        if (corners.length < 24) return 0;
        double low = Double.MAX_VALUE, rest = Double.MAX_VALUE;
        float[] ys = new float[8];
        for (int e = 0; e + 24 <= corners.length; e += 24) {
            for (int i = 0; i < 8; i++) ys[i] = corners[e + i * 3 + 1];
            java.util.Arrays.sort(ys);
            low = Math.min(low, ys[0]);
            rest = Math.min(rest, ys[3]);
        }
        return Math.max(0, rest - low);
    }

    /** Every corner of these parts through their matrices, as x, y, z triples (in blocks). */
    public static float[] corners(List<Part> parts) {
        int n = 0;
        for (Part p : parts) n += p.corners().size();
        float[] out = new float[n * 3];
        Vector3f v = new Vector3f();
        int k = 0;
        for (Part p : parts) {
            for (Vector3f c : p.corners()) {
                p.matrix().transformPosition(c, v);
                out[k++] = v.x;
                out[k++] = v.y;
                out[k++] = v.z;
            }
        }
        return out;
    }
}
