package com.mikemik44.tsentity.solid;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Moving a model straight up or down among blocks and other props (pure maths: no Bukkit, so it is unit tested). Used
 * by /tsentity settle.
 * <p>
 * Everything works on intervals: for each box of the model and each obstacle, the range of heights (dy) at which the two
 * overlap ({@link Box#interval}). Where a model lands and how far it must rise to be clear are read straight off those,
 * so a move is exact and can't jump through something thin.
 */
public final class Sweep {

    private Sweep() {
    }

    /** Something in a model's way: a block's collision box, or a box of another prop. */
    public record Obstacle(Box box, boolean prop) {}

    /**
     * One box of the model against one obstacle: the open range of heights (dy) at which they overlap. {@code box}: the
     * model's box where it is now; {@code model}: the whole model's lowest point now.
     */
    public record Iv(double lo, double hi, Box box, double model, Obstacle o) {

        /** Whether they overlap with the model moved up by d. */
        public boolean at(double d) {
            return lo < d - EPS && d < hi - EPS;
        }

        /**
         * Whether the model box is sunk INTO the obstacle at d: its bottom is inside it. Otherwise the obstacle only cuts
         * through it higher up (a chair pushed under a table, a ceiling), and rising doesn't get it out. For something it
         * only meets on the way up, the whole model's lowest point counts: the next block of a floor it is deep in is
         * ground, one that just the seat of a chair comes up against is a ceiling.
         */
        public boolean ground(double d) {
            return o.box().minY() <= (lo < -TOL ? box.minY() : model) + d + 1e-3;
        }
    }

    /** Overlaps up to this deep (blocks) count as touching. */
    public static final double TOL = 1e-4;
    /**
     * A model box pressed into the side of an obstacle by up to this much (blocks) only touches it, at every height:
     * builders push props a pixel into walls.
     */
    static final double SIDE = 1 / 16.0;
    static final double EPS = 1e-7;

    /**
     * Every box of the model against every obstacle it could meet moving straight up or down.
     *
     * @param sink how far the model may sink into what it stands on ({@link Shapes#feetSink}; 0 for most)
     */
    public static List<Iv> intervals(List<Box> body, double sink, List<Obstacle> obs) {
        List<Iv> out = new ArrayList<>();
        double model = bounds(body)[1];
        for (Box b : body) {
            double[] bb = b.bounds();
            for (Obstacle o : obs) {
                double[] ob = o.box().bounds();
                // apart on x or z: no height brings them together
                if (ob[0] >= bb[3] || ob[3] <= bb[0] || ob[2] >= bb[5] || ob[5] <= bb[2]) continue;
                // exact contact (no tolerance): it comes to rest touching, not a hair into, what it lands on
                double[] iv = Box.interval(b, o.box(), 0);
                if (iv == null || iv[1] - sink <= iv[0] || pressed(b, o.box())) continue;
                out.add(new Iv(iv[0], iv[1] - sink, b, model, o));
            }
        }
        return out;
    }

    /** True if the box is pressed into the side of the obstacle by a little (at most SIDE) at every height. */
    public static boolean pressed(Box b, Box o) {
        double side = Box.sideDepth(b, o);
        return side > 0 && side <= SIDE;
    }

    /** What is under the model: the move that rests it on that (from where it is now), and what it is. */
    public record Contact(double dy, Obstacle on) {}

    /** The first thing under the model once it is moved up by d, or null. */
    public static Contact under(List<Iv> ivs, double d) {
        Contact best = null;
        for (Iv iv : ivs) if (iv.hi <= d + EPS && (best == null || iv.hi > best.dy)) best = new Contact(iv.hi, iv.o);
        return best;
    }

    // small helpers --------------------------------------------------------------------------------------------------

    /** The lowest of corners given as offsets (x y z triples): its y. */
    public static double lowest(float[] corners) {
        double low = Double.MAX_VALUE;
        for (int i = 1; i < corners.length; i += 3) low = Math.min(low, corners[i]);
        return low;
    }

    public static List<Box> moved(List<Box> boxes, Rigid w) {
        List<Box> out = new ArrayList<>(boxes.size());
        for (Box b : boxes) out.add(b.moved(w));
        return out;
    }

    /** The axis-aligned box around them all: {minX, minY, minZ, maxX, maxY, maxZ}. */
    public static double[] bounds(List<Box> boxes) {
        double[] r = {Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
        for (Box b : boxes) {
            double[] x = b.bounds();
            for (int i = 0; i < 3; i++) {
                r[i] = Math.min(r[i], x[i]);
                r[i + 3] = Math.max(r[i + 3], x[i + 3]);
            }
        }
        return r;
    }

    public static String what(Obstacle o) {
        return o == null ? "something" : o.prop() ? "another prop" : "a block";
    }

    public static String fmt(double d) {
        return String.format(Locale.ROOT, "%.2f", d);
    }
}
