package com.mikemik44.tsentity.settle;

import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * A rigid motion in world space: turn by {@code rot} about {@code pivot}, then move by {@code move}. A point p goes
 * to rot·(p - pivot) + pivot + move. Settle's answer for a prop is one of these (plain mode: a move straight up or
 * down; withphysics: a turn onto the slope as well).
 */
public record Rigid(Quaterniond rot, Vector3d pivot, Vector3d move) {

    /** No motion at all. */
    public static final Rigid NONE = translation(0, 0, 0);

    public static Rigid translation(double dx, double dy, double dz) {
        return new Rigid(new Quaterniond(), new Vector3d(), new Vector3d(dx, dy, dz));
    }

    /** Where a point goes (a new vector; p is left as it is). */
    public Vector3d apply(Vector3d p) {
        Vector3d v = new Vector3d(p).sub(pivot);
        rot.transform(v);
        return v.add(pivot).add(move);
    }

    /** A direction (or a box's half-edge) turned, without the move. */
    public double[] turn(double[] v) {
        Vector3d t = rot.transform(new Vector3d(v[0], v[1], v[2]));
        return new double[] {t.x, t.y, t.z};
    }

    /** This motion followed by a move straight up by dy. */
    public Rigid thenUp(double dy) {
        return new Rigid(new Quaterniond(rot), new Vector3d(pivot), new Vector3d(move).add(0, dy, 0));
    }

    /**
     * A move straight up by dy followed by this motion, as one motion: rot·(p + dy·y - pivot) + pivot + move is the
     * same as turning about (pivot - dy·y) and then moving by (move + dy·y).
     */
    public Rigid afterUp(double dy) {
        return new Rigid(new Quaterniond(rot), new Vector3d(pivot).sub(0, dy, 0), new Vector3d(move).add(0, dy, 0));
    }

    /** True when it turns nothing (within about a thousandth of a degree). */
    public boolean noTurn() {
        return Math.abs(Math.abs(rot.w) - 1) < 1e-10;
    }

    /** How far it turns, in degrees. */
    public double degrees() {
        double w = Math.min(1, Math.abs(rot.w));
        return Math.toDegrees(2 * Math.acos(w));
    }
}
