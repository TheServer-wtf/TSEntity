package com.mikemik44.tsentity.solid;

import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * A rigid motion in world space: turn by {@code rot} about {@code pivot}, then move by {@code move}. A point p goes
 * to rot·(p - pivot) + pivot + move. Where a model goes is one of these: for /tsentity shift a plain move, for
 * /tsentity settle a drop and a turn onto the slope.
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

    /**
     * A FIXED display's new transformation after its model moved by this motion while its entity moved straight up by
     * {@code e} (0: the entity stays, the model alone moves).
     * <p>
     * The maths: the client draws the model at entity + Y·T(t)·L·S·R (Y the yaw/pitch turn, Culling.displayMatrix). The
     * new one, entity + e·y + Y·T(t')·L'·S·R, must be this motion applied to the old. With b = this(entity) - entity -
     * e·y and Q = Y⁻¹·rot·Y: t' = Y⁻¹·b + Q·t and L' = Q·L; the scale and the right rotation stay.
     *
     * @param t translation (3), left rotation (4), scale (3), right rotation (4)
     */
    public float[] rebase(double x, double y, double z, float yaw, float pitch, float[] t, double e) {
        Quaterniond turn = new Quaterniond().rotationY(Math.toRadians(-yaw)).rotateX(Math.toRadians(pitch));
        Quaterniond back = new Quaterniond(turn).conjugate();
        Vector3d p = new Vector3d(x, y, z);
        Vector3d b = apply(p).sub(p).sub(0, e, 0);
        Quaterniond q = new Quaterniond(back).mul(rot).mul(turn);
        Vector3d tr = q.transform(new Vector3d(t[0], t[1], t[2])).add(back.transform(b));
        float[] out = t.clone();
        out[0] = (float) tr.x;
        out[1] = (float) tr.y;
        out[2] = (float) tr.z;
        if (!noTurn()) {                                       // a plain move leaves the rotation exactly as it was
            Quaterniond l = new Quaterniond(q).mul(new Quaterniond(t[3], t[4], t[5], t[6])).normalize();
            out[3] = (float) l.x;
            out[4] = (float) l.y;
            out[5] = (float) l.z;
            out[6] = (float) l.w;
        }
        return out;
    }

    /** How far it turns, in degrees. */
    public double degrees() {
        double w = Math.min(1, Math.abs(rot.w));
        return Math.toDegrees(2 * Math.acos(w));
    }
}
