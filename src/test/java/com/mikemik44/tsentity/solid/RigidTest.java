package com.mikemik44.tsentity.solid;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;

import org.joml.Matrix4d;
import org.joml.Quaterniond;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

/** Moving a display's model by its transformation. */
class RigidTest {

    private static final double X = 10.2, Y = 64.7, Z = -3.1;
    private static final float YAW = 30, PITCH = 10;

    private static float[] transformation() {
        Quaternionf left = new Quaternionf().rotateXYZ(0.3f, -0.7f, 0.2f), right = new Quaternionf().rotateY(0.9f);
        return new float[] {0.1f, 0.3f, -0.2f, left.x, left.y, left.z, left.w, 1.5f, 0.5f, 2f, right.x, right.y, right.z, right.w};
    }

    /** Every model point, drawn with t from the entity moved up by e, is where w puts the one drawn with {@link #transformation}. */
    private static void drawsWhereItMoves(Rigid w, float[] t, double e) {
        for (Vector3d p : new Vector3d[] {new Vector3d(), new Vector3d(1, 0, 0), new Vector3d(0.3, -0.5, 0.8)}) {
            Vector3d before = matrix(transformation()).transformPosition(new Vector3d(p)).add(X, Y, Z);
            Vector3d after = matrix(t).transformPosition(new Vector3d(p)).add(X, Y + e, Z);
            Vector3d want = w.apply(before);
            assertEquals(want.x, after.x, 1e-4);
            assertEquals(want.y, after.y, 1e-4);
            assertEquals(want.z, after.z, 1e-4);
        }
    }

    /** Culling.displayMatrix for a FIXED display, in doubles. */
    private static Matrix4d matrix(float[] t) {
        return new Matrix4d().rotateY(Math.toRadians(-YAW)).rotateX(Math.toRadians(PITCH)).translate(t[0], t[1], t[2])
                .rotate(new Quaterniond(t[3], t[4], t[5], t[6])).scale(t[7], t[8], t[9])
                .rotate(new Quaterniond(t[10], t[11], t[12], t[13]));
    }

    /** Whatever the display's yaw, pitch and transformation, and however its entity moved. */
    @Test
    void rebaseKeepsTheModelWhereTheMotionPutsIt() {
        Rigid w = new Rigid(new Quaterniond().fromAxisAngleRad(new Vector3d(0.3, 1, 0.4).normalize(), 0.25),
                new Vector3d(10, 64, -3), new Vector3d(0.1, -0.4, 0.05));
        drawsWhereItMoves(w, w.rebase(X, Y, Z, YAW, PITCH, transformation(), -0.2), -0.2);
    }

    /** A plain move (shift) with the entity staying: only the translation changes, the rest bit for bit the same. */
    @Test
    void plainMoveOnlyChangesTheTranslation() {
        Rigid w = Rigid.translation(0.25, -0.7, -0.4);
        float[] t = w.rebase(X, Y, Z, YAW, PITCH, transformation(), 0);
        drawsWhereItMoves(w, t, 0);
        assertArrayEquals(Arrays.copyOfRange(transformation(), 3, 14), Arrays.copyOfRange(t, 3, 14));
    }
}
