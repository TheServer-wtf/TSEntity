package com.mikemik44.tsentity.solid;

import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.joml.Vector3f;

/**
 * A solid box for /tsentity shift and settle: a parallelepiped in blocks, given by its centre and three half-edge vectors. A
 * block's collision box is the plain axis-aligned case; a model element turned by its own rotation, the display's
 * yaw/pitch and its transformation (which may also scale it unevenly) becomes any parallelepiped, so nothing here
 * assumes the edges are square to each other. Immutable and pure (no Bukkit), so it is unit tested directly.
 *
 * <h2>The separating axis test</h2>
 * Two convex solids don't overlap exactly when some direction exists along which their shadows (projections) don't
 * overlap. For two parallelepipeds only 15 directions need checking: each one's three face normals (6), and the cross
 * product of every edge direction of one with every edge direction of the other (9). The shadow of a box on a unit
 * direction n is its centre's projection plus or minus its "radius" r = |a0·n| + |a1·n| + |a2·n|. The overlap along n
 * is r_p + r_q - |(c_q - c_p)·n|; the boxes overlap when that is positive along all 15 ({@link #depth} is the smallest
 * of them). A cross product of two parallel edges is zero and is skipped: the face normals already cover that case.
 * <p>
 * Every half-edge is at least {@link #MIN_HALF} long: model elements are often flat (a sign's face, a leaf plane) and
 * a box with a zero edge has missing face normals, which would make the test report overlaps that aren't there.
 */
public final class Box {

    /** The thinnest a box gets, in blocks (a flat element becomes this thick on each side). */
    public static final double MIN_HALF = 1e-3;

    public final double cx, cy, cz;
    /** The three half-edge vectors: the box is centre + s0*a0 + s1*a1 + s2*a2 with every s in -1..1. */
    private final double[][] a;
    /** Unit normals of the three face pairs (a1 x a2, a2 x a0, a0 x a1). */
    private final double[][] n;

    public Box(double cx, double cy, double cz, double[] a0, double[] a1, double[] a2) {
        this.cx = cx;
        this.cy = cy;
        this.cz = cz;
        this.a = thick(new double[][] {a0.clone(), a1.clone(), a2.clone()});
        this.n = new double[3][];
        for (int i = 0; i < 3; i++) n[i] = unit(cross(a[(i + 1) % 3], a[(i + 2) % 3]));
    }

    /** An axis-aligned box from its corners. */
    public static Box aabb(double x0, double y0, double z0, double x1, double y1, double z1) {
        return new Box((x0 + x1) / 2, (y0 + y1) / 2, (z0 + z1) / 2, new double[] {(x1 - x0) / 2, 0, 0},
                new double[] {0, (y1 - y0) / 2, 0}, new double[] {0, 0, (z1 - z0) / 2});
    }

    /**
     * The image of an axis-aligned box (in the matrix's own units, e.g. model pixels) through an affine matrix (to
     * blocks): its centre goes through the whole matrix, its half-edges through the linear part only.
     */
    public static Box of(Matrix4f m, float x0, float y0, float z0, float x1, float y1, float z1) {
        Vector3f c = m.transformPosition(new Vector3f((x0 + x1) / 2, (y0 + y1) / 2, (z0 + z1) / 2));
        Vector3f h0 = m.transformDirection(new Vector3f((x1 - x0) / 2, 0, 0));
        Vector3f h1 = m.transformDirection(new Vector3f(0, (y1 - y0) / 2, 0));
        Vector3f h2 = m.transformDirection(new Vector3f(0, 0, (z1 - z0) / 2));
        return new Box(c.x, c.y, c.z, new double[] {h0.x, h0.y, h0.z}, new double[] {h1.x, h1.y, h1.z},
                new double[] {h2.x, h2.y, h2.z});
    }

    /**
     * A box from 8 corners in {@code Models.box} order (bit 0 of the index picks x, bit 1 y, bit 2 z), as they come
     * out of an element after its own rotation and any affine matrix: corner 0 plus the edges to corners 1, 2 and 4.
     */
    public static Box fromCorners(double[][] c) {
        double[] e0 = sub(c[1], c[0]), e1 = sub(c[2], c[0]), e2 = sub(c[4], c[0]);
        return new Box(c[0][0] + (e0[0] + e1[0] + e2[0]) / 2, c[0][1] + (e0[1] + e1[1] + e2[1]) / 2,
                c[0][2] + (e0[2] + e1[2] + e2[2]) / 2, scale(e0, 0.5), scale(e1, 0.5), scale(e2, 0.5));
    }

    public double[] half(int i) {
        return a[i].clone();
    }

    /** This box moved by an offset. */
    public Box moved(double dx, double dy, double dz) {
        return new Box(cx + dx, cy + dy, cz + dz, a[0], a[1], a[2]);
    }

    /** This box through a rigid motion. */
    public Box moved(Rigid r) {
        Vector3d c = r.apply(new Vector3d(cx, cy, cz));
        return new Box(c.x, c.y, c.z, r.turn(a[0]), r.turn(a[1]), r.turn(a[2]));
    }

    /** This box with every face pushed out by g (roughly: each half-edge grows by g along itself). */
    public Box grown(double g) {
        double[][] b = new double[3][];
        for (int i = 0; i < 3; i++) {
            double len = len(a[i]);
            b[i] = scale(a[i], (len + g) / len);
        }
        return new Box(cx, cy, cz, b[0], b[1], b[2]);
    }

    /** How far the box reaches from its centre along a unit direction. */
    double radius(double[] dir) {
        return Math.abs(dot(a[0], dir)) + Math.abs(dot(a[1], dir)) + Math.abs(dot(a[2], dir));
    }

    public double minY() {
        return cy - (Math.abs(a[0][1]) + Math.abs(a[1][1]) + Math.abs(a[2][1]));
    }

    public double maxY() {
        return cy + (Math.abs(a[0][1]) + Math.abs(a[1][1]) + Math.abs(a[2][1]));
    }

    /** The axis-aligned box around it: {minX, minY, minZ, maxX, maxY, maxZ}. */
    public double[] bounds() {
        double rx = Math.abs(a[0][0]) + Math.abs(a[1][0]) + Math.abs(a[2][0]);
        double ry = Math.abs(a[0][1]) + Math.abs(a[1][1]) + Math.abs(a[2][1]);
        double rz = Math.abs(a[0][2]) + Math.abs(a[1][2]) + Math.abs(a[2][2]);
        return new double[] {cx - rx, cy - ry, cz - rz, cx + rx, cy + ry, cz + rz};
    }

    /** The 8 corners, in {@code Models.box} order. */
    public double[][] corners() {
        double[][] out = new double[8][];
        for (int i = 0; i < 8; i++) {
            double s0 = (i & 1) == 0 ? -1 : 1, s1 = (i & 2) == 0 ? -1 : 1, s2 = (i & 4) == 0 ? -1 : 1;
            out[i] = new double[] {cx + s0 * a[0][0] + s1 * a[1][0] + s2 * a[2][0],
                    cy + s0 * a[0][1] + s1 * a[1][1] + s2 * a[2][1], cz + s0 * a[0][2] + s1 * a[1][2] + s2 * a[2][2]};
        }
        return out;
    }

    /** Its volume in cubic blocks (8 times the triple product of the half-edges). */
    public double volume() {
        return 8 * Math.abs(dot(a[0], cross(a[1], a[2])));
    }

    /** The unit normal of face pair i (the faces spanned by the other two half-edges). */
    public double[] normal(int i) {
        return n[i].clone();
    }

    // the separating axis test ---------------------------------------------------------------------------------------

    /** The 15 candidate axes for two boxes (unit vectors; parallel-edge cross products left out). */
    static double[][] axes(Box p, Box q) {
        double[][] out = new double[15][];
        int k = 0;
        for (int i = 0; i < 3; i++) out[k++] = p.n[i];
        for (int i = 0; i < 3; i++) out[k++] = q.n[i];
        for (int i = 0; i < 3; i++) {
            for (int j = 0; j < 3; j++) {
                double[] c = cross(p.a[i], q.a[j]);
                // parallel edges give no new direction (relative to the edges' lengths, so tiny boxes still count)
                if (len(c) > 1e-9 * len(p.a[i]) * len(q.a[j])) out[k++] = unit(c);
            }
        }
        return k == 15 ? out : java.util.Arrays.copyOf(out, k);
    }

    /**
     * How deep two boxes overlap: the smallest overlap of their shadows over the separating axes, in blocks. Positive:
     * they overlap (by at least this along some direction); zero: they touch; negative: they are apart, by at least
     * this much along that axis.
     */
    public static double depth(Box p, Box q) {
        double best = Double.MAX_VALUE;
        double[] d = {q.cx - p.cx, q.cy - p.cy, q.cz - p.cz};
        for (double[] ax : axes(p, q)) {
            double o = p.radius(ax) + q.radius(ax) - Math.abs(dot(d, ax));
            if (o < best) best = o;
        }
        return best;
    }

    /**
     * How deep two boxes overlap sideways: the smallest shadow overlap over the level separating axes only (those with
     * no vertical part, which moving straight up or down doesn't change), or +infinity when there is no level axis.
     * Positive and small: one is pressed a little into the side of the other, at every height (a prop pushed a pixel
     * into a wall). The sweep counts that as touching the wall, not as being sunk in it.
     */
    public static double sideDepth(Box p, Box q) {
        double best = Double.POSITIVE_INFINITY;
        double[] d = {q.cx - p.cx, q.cy - p.cy, q.cz - p.cz};
        for (double[] ax : axes(p, q)) {
            if (Math.abs(ax[1]) >= 1e-12) continue;
            double o = p.radius(ax) + q.radius(ax) - Math.abs(dot(d, ax));
            if (o < best) best = o;
        }
        return best;
    }

    /** Whether they overlap by more than {@code tol} (touching, or overlapping by up to tol, doesn't count). */
    public static boolean overlaps(Box p, Box q, double tol) {
        return depth(p, q) > tol;
    }

    /**
     * For a body box moved straight up by dy (negative: down): the dy at which it overlaps the obstacle by more than
     * {@code tol}, as an open interval {lo, hi}, or null when it never does at any height (the obstacle is beside it).
     * Moving down from above, the body first touches the obstacle at dy = hi; from below, at lo.
     * <p>
     * The maths: moving along y doesn't change the boxes' axes, only the centre offset along each one: along axis n the
     * offset is d0 - dy*n_y (d0 the offset now), and the shadows overlap while |d0 - dy*n_y| < R - tol (R both radii).
     * For an axis with n_y = 0 that either always or never holds; otherwise it is an open interval of dy. The boxes
     * overlap where every axis' interval does, i.e. in their intersection.
     */
    public static double[] interval(Box body, Box obstacle, double tol) {
        double lo = Double.NEGATIVE_INFINITY, hi = Double.POSITIVE_INFINITY;
        double[] d = {obstacle.cx - body.cx, obstacle.cy - body.cy, obstacle.cz - body.cz};
        for (double[] ax : axes(body, obstacle)) {
            double r = body.radius(ax) + obstacle.radius(ax) - tol;
            double d0 = dot(d, ax);
            if (Math.abs(ax[1]) < 1e-12) {
                if (Math.abs(d0) >= r) return null;    // apart along a level axis: no height brings them together
                continue;
            }
            double a = (d0 - r) / ax[1], b = (d0 + r) / ax[1];
            lo = Math.max(lo, Math.min(a, b));
            hi = Math.min(hi, Math.max(a, b));
            if (lo >= hi) return null;
        }
        return new double[] {lo, hi};
    }

    /**
     * The top of the box along the vertical line through (x, z): the highest y on that line inside the box, or NaN
     * when the line misses it. Each face pair is a slab |(p - c)·m| <= |a·m| (m the pair's normal); on the line that is
     * an interval of y, and the line is inside the box where all three intervals overlap.
     */
    public double topAt(double x, double z) {
        double lo = Double.NEGATIVE_INFINITY, hi = Double.POSITIVE_INFINITY;
        for (int i = 0; i < 3; i++) {
            double[] m = n[i];
            double w = Math.abs(dot(a[i], m));
            double k = (x - cx) * m[0] + (z - cz) * m[2];     // the slab's offset on the line, apart from y
            if (Math.abs(m[1]) < 1e-12) {
                if (Math.abs(k) > w) return Double.NaN;
                continue;
            }
            // |k + (y - cy) * m_y| <= w
            double y0 = cy + (-w - k) / m[1], y1 = cy + (w - k) / m[1];
            lo = Math.max(lo, Math.min(y0, y1));
            hi = Math.min(hi, Math.max(y0, y1));
        }
        return lo <= hi ? hi : Double.NaN;
    }

    @Override
    public String toString() {
        double[] b = bounds();
        return String.format(java.util.Locale.ROOT, "Box[%.3f..%.3f, %.3f..%.3f, %.3f..%.3f]", b[0], b[3], b[1], b[4], b[2], b[5]);
    }

    // small vector helpers -------------------------------------------------------------------------------------------

    /** Give every zero (or nearly zero) half-edge a direction square to the others and the minimum thickness. */
    private static double[][] thick(double[][] a) {
        for (int i = 0; i < 3; i++) {
            if (len(a[i]) >= MIN_HALF) continue;
            double[] other1 = a[(i + 1) % 3], other2 = a[(i + 2) % 3];
            double[] dir = cross(other1, other2);
            if (len(dir) < 1e-12) {
                // the others are short or parallel too: take the world axis least along them
                double[][] world = {{1, 0, 0}, {0, 1, 0}, {0, 0, 1}};
                double best = Double.MAX_VALUE;
                for (double[] w : world) {
                    double along = Math.abs(dot(w, unitOr(other1))) + Math.abs(dot(w, unitOr(other2)));
                    if (along < best && notAlong(w, a, i)) {
                        best = along;
                        dir = w;
                    }
                }
            }
            double[] u = unit(dir);
            // keep its own direction if it had one, so a flat element stays flat the same way
            if (len(a[i]) > 1e-15 && dot(u, a[i]) < 0) u = scale(u, -1);
            a[i] = scale(u, MIN_HALF);
        }
        return a;
    }

    /** True if w isn't (nearly) parallel to any other half-edge already fixed. */
    private static boolean notAlong(double[] w, double[][] a, int skip) {
        for (int j = 0; j < 3; j++) {
            if (j == skip || len(a[j]) < MIN_HALF) continue;
            if (len(cross(w, unit(a[j]))) < 1e-6) return false;
        }
        return true;
    }

    private static double[] unitOr(double[] v) {
        double l = len(v);
        return l < 1e-15 ? new double[] {0, 0, 0} : scale(v, 1 / l);
    }

    public static double dot(double[] u, double[] v) {
        return u[0] * v[0] + u[1] * v[1] + u[2] * v[2];
    }

    static double[] cross(double[] u, double[] v) {
        return new double[] {u[1] * v[2] - u[2] * v[1], u[2] * v[0] - u[0] * v[2], u[0] * v[1] - u[1] * v[0]};
    }

    static double len(double[] v) {
        return Math.sqrt(dot(v, v));
    }

    static double[] unit(double[] v) {
        double l = len(v);
        return l < 1e-300 ? new double[] {0, 1, 0} : scale(v, 1 / l);
    }

    static double[] scale(double[] v, double s) {
        return new double[] {v[0] * s, v[1] * s, v[2] * s};
    }

    static double[] sub(double[] u, double[] v) {
        return new double[] {u[0] - v[0], u[1] - v[1], u[2] - v[2]};
    }
}
