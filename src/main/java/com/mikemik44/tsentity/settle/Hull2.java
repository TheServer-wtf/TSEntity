package com.mikemik44.tsentity.settle;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Flat geometry seen from above (x, z), for the withphysics slope fit: the outline of a prop's base, and what of a
 * support face lies under it. Points are {x, z}.
 */
final class Hull2 {

    private Hull2() {
    }

    /**
     * The convex outline of these points, counter-clockwise (Andrew's monotone chain). One point or two (a segment)
     * when that is all they span: a base that touches with a single corner or edge.
     */
    static List<double[]> hull(List<double[]> pts) {
        List<double[]> p = new ArrayList<>();
        for (double[] q : pts) {
            boolean dup = false;
            for (double[] r : p) dup |= Math.abs(r[0] - q[0]) < 1e-9 && Math.abs(r[1] - q[1]) < 1e-9;
            if (!dup) p.add(q);
        }
        if (p.size() < 3) return p;
        p.sort(Comparator.<double[]>comparingDouble(a -> a[0]).thenComparingDouble(a -> a[1]));
        double[][] h = new double[2 * p.size()][];
        int k = 0;
        for (double[] q : p) {
            while (k >= 2 && cross(h[k - 2], h[k - 1], q) <= 1e-12) k--;
            h[k++] = q;
        }
        for (int i = p.size() - 2, t = k + 1; i >= 0; i--) {
            double[] q = p.get(i);
            while (k >= t && cross(h[k - 2], h[k - 1], q) <= 1e-12) k--;
            h[k++] = q;
        }
        List<double[]> out = new ArrayList<>();
        for (int i = 0; i < k - 1; i++) out.add(h[i]);
        if (out.size() < 3) {
            // all on a line: its two ends
            out = new ArrayList<>(List.of(p.get(0), p.get(p.size() - 1)));
        }
        return out;
    }

    /** {minX, minZ, maxX, maxZ}. */
    static double[] bounds(List<double[]> pts) {
        double[] b = {Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
        for (double[] p : pts) {
            b[0] = Math.min(b[0], p[0]);
            b[1] = Math.min(b[1], p[1]);
            b[2] = Math.max(b[2], p[0]);
            b[3] = Math.max(b[3], p[1]);
        }
        return b;
    }

    /**
     * The corners of what a convex polygon (a support face) and a region (a base outline: a polygon, a segment or a
     * point) have in common. Polygons: Sutherland-Hodgman, cutting the face by each edge of the region.
     */
    static List<double[]> clip(List<double[]> face, List<double[]> region) {
        List<double[]> poly = ccw(face);
        if (poly.size() < 3) return List.of();
        if (region.size() == 1) {
            return inside(poly, region.get(0)) ? List.of(region.get(0)) : List.of();
        }
        if (region.size() == 2) return clipSegment(poly, region.get(0), region.get(1));
        List<double[]> out = poly;
        List<double[]> reg = ccw(region);
        for (int i = 0; i < reg.size() && !out.isEmpty(); i++) {
            double[] a = reg.get(i), b = reg.get((i + 1) % reg.size());
            List<double[]> in = out;
            out = new ArrayList<>();
            for (int j = 0; j < in.size(); j++) {
                double[] p = in.get(j), q = in.get((j + 1) % in.size());
                boolean pin = cross(a, b, p) >= -1e-12, qin = cross(a, b, q) >= -1e-12;
                if (pin) out.add(p);
                if (pin != qin) out.add(cut(a, b, p, q));
            }
        }
        return out;
    }

    /** The part of segment a-b inside a convex counter-clockwise polygon, as its two ends (or nothing). */
    static List<double[]> clipSegment(List<double[]> poly, double[] a, double[] b) {
        double t0 = 0, t1 = 1;
        double dx = b[0] - a[0], dz = b[1] - a[1];
        for (int i = 0; i < poly.size(); i++) {
            double[] p = poly.get(i), q = poly.get((i + 1) % poly.size());
            // inside: cross(p, q, x) >= 0, linear in t along the segment
            double f0 = cross(p, q, a);
            double df = (q[0] - p[0]) * dz - (q[1] - p[1]) * dx;
            if (Math.abs(df) < 1e-15) {
                if (f0 < -1e-12) return List.of();
                continue;
            }
            double t = -f0 / df;
            if (df > 0) t0 = Math.max(t0, t);
            else t1 = Math.min(t1, t);
            if (t0 > t1 + 1e-12) return List.of();
        }
        return List.of(new double[] {a[0] + dx * t0, a[1] + dz * t0}, new double[] {a[0] + dx * t1, a[1] + dz * t1});
    }

    static boolean inside(List<double[]> ccwPoly, double[] p) {
        for (int i = 0; i < ccwPoly.size(); i++) {
            if (cross(ccwPoly.get(i), ccwPoly.get((i + 1) % ccwPoly.size()), p) < -1e-9) return false;
        }
        return true;
    }

    /** The polygon in counter-clockwise order (by its signed area). */
    static List<double[]> ccw(List<double[]> poly) {
        double area = 0;
        for (int i = 0; i < poly.size(); i++) {
            double[] p = poly.get(i), q = poly.get((i + 1) % poly.size());
            area += p[0] * q[1] - q[0] * p[1];
        }
        if (area >= 0) return poly;
        List<double[]> r = new ArrayList<>(poly);
        java.util.Collections.reverse(r);
        return r;
    }

    /** Where segment p-q crosses the line through a-b. */
    private static double[] cut(double[] a, double[] b, double[] p, double[] q) {
        double fp = cross(a, b, p), fq = cross(a, b, q);
        double t = fp / (fp - fq);
        return new double[] {p[0] + (q[0] - p[0]) * t, p[1] + (q[1] - p[1]) * t};
    }

    /** (b - a) x (c - a): positive when c is left of a->b. */
    static double cross(double[] a, double[] b, double[] c) {
        return (b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0]);
    }
}
