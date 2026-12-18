package com.mikemik44.tsentity.solid;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Moving a model straight up or down among blocks and other props (pure maths: no Bukkit, so it is unit tested). Shared
 * by /tsentity shift and /tsentity settle.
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
    /** How far (blocks) a model may be pushed into a wall and still count as standing beside it ({@link #offWalls}). */
    public static final double NUDGE = 0.25;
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

    /**
     * How far up a model has to go.
     *
     * @param dy      the move up (0: none needed)
     * @param from    what it was sunk into (null: nothing)
     * @param blocked a block above that it would run into on the way (then it can't go up); null when free
     */
    public record Rise(double dy, Obstacle from, Obstacle blocked) {}

    /**
     * Up by at least {@code atLeast}, and from there out of what the model is (or would be) sunk into ({@link Iv#ground}),
     * however many blocks deep: one hanging under a floor comes out on top of it, not inside it. A block it would newly
     * run into on the way and not get over (a ceiling) stops it. Other props above don't: things standing on a sunk table
     * shouldn't keep it there.
     */
    public static Rise rise(List<Iv> ivs, double atLeast) {
        double d = Math.max(0, atLeast);
        Obstacle from = null;
        for (boolean again = true; again; ) {
            again = false;
            for (Iv iv : ivs) {
                if (iv.at(d) && iv.ground(d)) {
                    d = iv.hi;
                    from = iv.o;
                    again = true;
                }
            }
        }
        for (Iv iv : ivs) {
            // newly met: clear of it now (not something it is already in), and overlapped on the way
            if (!iv.o.prop() && iv.lo >= -TOL && iv.lo < d - TOL && !iv.ground(d)) return new Rise(d, from, iv.o);
        }
        return new Rise(d, from, null);
    }

    /**
     * The model's boxes to sweep with, moved sideways off any wall it is pushed into (by at most {@link #NUDGE}).
     * <p>
     * A chair sunk 0.2 into the floor and pushed 0.1 into a wall is in the ground by 0.2; the wall must not count, or
     * rising "out of it" would put the chair on top of the wall. What tells them apart: from the wall, a short push
     * sideways gets the whole model free; from the floor it doesn't, because the floor goes on. So at each height the
     * model would stop at on its way up, this looks for the shortest sideways push (along x, z or both, for a corner)
     * that frees it from everything it is still sunk into. If that push is shorter than the rise it saves, what is left
     * is a wall, and the sweep is done from there. Only the sweep: the model itself never moves sideways.
     *
     * @param atLeast how far up the model goes in any case (see {@link #rise})
     */
    public static List<Box> offWalls(List<Box> body, double sink, List<Obstacle> obs, double atLeast) {
        List<Iv> ivs = intervals(body, sink, obs);
        double d = Math.max(0, atLeast);
        for (int level = 0; level < 64; level++) {
            double next = Double.MAX_VALUE;
            List<double[]> in = new ArrayList<>();             // {model box bounds, obstacle bounds} it is still sunk into
            for (Iv iv : ivs) {
                if (!iv.at(d) || !iv.ground(d)) continue;
                next = Math.min(next, iv.hi);
                double[] bb = iv.box.bounds(), ob = iv.o.box().bounds();
                in.add(new double[] {bb[0], bb[2], bb[3], bb[5], ob[0], ob[2], ob[3], ob[5]});
            }
            if (in.isEmpty()) return body;
            double best = Double.MAX_VALUE;
            List<Box> off = null;
            for (int sx = -1; sx <= 1; sx += 2) {
                for (int sz = -1; sz <= 1; sz += 2) {
                    double x = 0, z = 0;                       // the push that clears each of them its shorter way
                    for (double[] q : in) {
                        double ex = sx > 0 ? q[6] - q[0] : q[2] - q[4], ez = sz > 0 ? q[7] - q[1] : q[3] - q[5];
                        if (ex <= ez) x = Math.max(x, ex);
                        else z = Math.max(z, ez);
                    }
                    if (Math.max(x, z) > Math.min(NUDGE, next - d) || x + z >= best) continue;
                    List<Box> pushed = new ArrayList<>();
                    for (Box b : body) pushed.add(b.moved(sx * x, 0, sz * z));
                    if (!free(intervals(pushed, sink, obs), d)) continue;
                    best = x + z;
                    off = pushed;
                }
            }
            if (off != null) return off;
            d = next;
        }
        return body;
    }

    private static boolean free(List<Iv> ivs, double d) {
        for (Iv iv : ivs) if (iv.at(d) && iv.ground(d)) return false;
        return true;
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
