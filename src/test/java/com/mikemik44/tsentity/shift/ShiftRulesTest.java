package com.mikemik44.tsentity.shift;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.joml.Matrix4d;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

import com.mikemik44.tsentity.shift.ShiftRules.Direction;
import com.mikemik44.tsentity.shift.ShiftRules.Move;
import com.mikemik44.tsentity.solid.Rigid;

/** The directions of /tsentity shift, and that the model stays where it is while the entity moves. */
class ShiftRulesTest {

    private static final double PAD = 0.5, E = 1e-6;

    /** Corners of a box as offsets from the entity. */
    private static float[] box(double x0, double y0, double z0, double x1, double y1, double z1) {
        float[] out = new float[24];
        for (int i = 0; i < 8; i++) {
            out[i * 3] = (float) ((i & 1) == 0 ? x0 : x1);
            out[i * 3 + 1] = (float) ((i & 2) == 0 ? y0 : y1);
            out[i * 3 + 2] = (float) ((i & 4) == 0 ? z0 : z1);
        }
        return out;
    }

    /** A model 0.8 wide and 0.9 high whose bottom is at {@code bottom} from its entity. */
    private static float[] cube(double bottom) {
        return box(-0.4, bottom, -0.4, 0.4, bottom + 0.9, 0.4);
    }

    private static void stays(Move m, String why) {
        assertFalse(m.moves());
        assertTrue(m.why().contains(why), m.why());
    }

    /** Too far beneath: the model comes up to 0.5 under its entity. */
    @Test
    void upFromBelowTheBox() {
        Move m = ShiftRules.up(cube(-1.3), PAD);
        assertEquals(Direction.UP, m.dir());
        assertEquals(0.8, m.dy(), E);
        assertEquals(0, m.dx());
        assertEquals(0, m.dz());
        stays(ShiftRules.up(cube(-0.5), PAD), "no part of it is below");
        stays(ShiftRules.up(cube(0.2), PAD), "shift down fixes that");
    }

    /** Too far above: the model goes down to 0.5 under its entity, however far that is. */
    @Test
    void downFromAboveTheBox() {
        assertEquals(-0.7, ShiftRules.down(cube(0.2), PAD).dy(), E);
        assertEquals(-4.5, ShiftRules.down(cube(4), PAD).dy(), E);
        stays(ShiftRules.down(cube(-0.5), PAD), "already at the bottom");
        stays(ShiftRules.down(cube(-1.3), PAD), "shift up fixes that");
    }

    @Test
    void autoPicksUpOrDown() {
        assertEquals(Direction.UP, ShiftRules.auto(cube(-0.9), PAD).dir());
        assertEquals(Direction.DOWN, ShiftRules.auto(cube(-0.1), PAD).dir());
        stays(ShiftRules.auto(cube(-0.5), PAD), "already at the bottom");
    }

    /** Doing it again has nothing left to do, and the model never ends up below the culling box. */
    @Test
    void shiftedOnceIsDone() {
        for (double bottom = -3; bottom < 3; bottom += 0.13) {
            Move m = ShiftRules.auto(cube(bottom), PAD);
            assertFalse(ShiftRules.auto(cube(bottom + m.dy()), PAD).moves(), "bottom " + bottom);
            assertEquals(-PAD, bottom + m.dy(), 0.0051);
        }
    }

    /** Sideways only: the middle of the model onto the entity, its height as it was. */
    @Test
    void centerMovesSidewaysOnly() {
        Move c = ShiftRules.center(box(0.1, -0.3, -0.9, 0.9, 0.2, -0.1));
        assertEquals(Direction.CENTER, c.dir());
        assertEquals(-0.5, c.dx(), E);
        assertEquals(0, c.dy());
        assertEquals(0.5, c.dz(), E);
        stays(ShiftRules.center(cube(0.3)), "already under");
    }

    /**
     * What the team asked for: after a shift the model is drawn exactly where it was, whatever way the display faces, its
     * rotations and its scale. Worked out the way the client draws it, for every direction.
     */
    @Test
    void theModelStaysInPlace() {
        float[] t = {0.3f, -1.1f, 0.45f, 0.2588190f, 0, 0, 0.9659258f, 1.5f, 0.7f, 2, 0, 0.3826834f, 0, 0.9238795f};
        for (Move m : new Move[] {ShiftRules.up(cube(-1.3), PAD), ShiftRules.down(cube(0.7), PAD),
                ShiftRules.center(box(0.1, -0.3, -0.9, 0.9, 0.2, -0.1))}) {
            assertTrue(m.moves());
            for (float yaw = -180; yaw < 180; yaw += 37.5f) {
                for (float pitch : new float[] {0, 30}) {       // a rider can be pitched
                    float[] after = Rigid.translation(m.dx(), m.dy(), m.dz()).rebase(100.5, 64.5, -20.25, yaw, pitch, t, 0);
                    Matrix4d was = drawn(100.5, 64.5, -20.25, yaw, pitch, t);
                    Matrix4d now = drawn(100.5 - m.dx(), 64.5 - m.dy(), -20.25 - m.dz(), yaw, pitch, after);
                    for (double[] c : new double[][] {{-0.5, -0.5, -0.5}, {0.5, 0.5, 0.5}, {0.5, -0.5, 0.2}}) {
                        Vector3d a = was.transformPosition(new Vector3d(c[0], c[1], c[2])), b = now.transformPosition(new Vector3d(c[0], c[1], c[2]));
                        assertEquals(0, a.distance(b), 1e-5, m.dir() + " yaw " + yaw + " pitch " + pitch);
                    }
                }
            }
        }
    }

    private static Matrix4d drawn(double x, double y, double z, float yaw, float pitch, float[] t) {
        return new Matrix4d().translation(x, y, z).rotateY(Math.toRadians(-yaw)).rotateX(Math.toRadians(pitch))
                .translate(t[0], t[1], t[2]).rotate(new Quaterniond(t[3], t[4], t[5], t[6])).scale(t[7], t[8], t[9])
                .rotate(new Quaterniond(t[10], t[11], t[12], t[13]));
    }
}
