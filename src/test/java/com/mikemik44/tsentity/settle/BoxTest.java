package com.mikemik44.tsentity.settle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import com.mikemik44.tsentity.culling.Models;

/** The separating axis test, the vertical sweep and the box building settle relies on. */
class BoxTest {

    private static final double E = 1e-6;

    /** A unit cube centred at (x, y, z), turned by deg degrees about the axis (ax, ay, az). */
    private static Box turned(double x, double y, double z, float deg, float ax, float ay, float az) {
        Matrix4f m = new Matrix4f().translate((float) x, (float) y, (float) z).rotate((float) Math.toRadians(deg), ax, ay, az);
        return Box.of(m, -0.5f, -0.5f, -0.5f, 0.5f, 0.5f, 0.5f);
    }

    @Test
    void touchingIsNotOverlapping() {
        Box a = Box.aabb(0, 0, 0, 1, 1, 1);
        Box b = Box.aabb(1, 0, 0, 2, 1, 1);
        assertEquals(0, Box.depth(a, b), E);
        assertFalse(Box.overlaps(a, b, 1e-9));
    }

    @Test
    void separatedAndOverlapping() {
        Box a = Box.aabb(0, 0, 0, 1, 1, 1);
        assertEquals(-0.25, Box.depth(a, Box.aabb(1.25, 0, 0, 2, 1, 1)), E);
        assertEquals(0.3, Box.depth(a, Box.aabb(0.7, 0.2, 0.2, 2, 0.8, 0.8)), E);
        assertTrue(Box.overlaps(a, Box.aabb(0.7, 0.2, 0.2, 2, 0.8, 0.8), 1e-4));
    }

    /**
     * Two turned cubes whose edges cross with a 0.05 gap: none of the six face normals separates them, only the cross
     * product of the two edges (the x axis) does. This is the case a face-only test gets wrong.
     */
    @Test
    void edgeEdgeNeedsTheCrossAxes() {
        Box a = turned(0, 0, 0, 45, 0, 0, 1);              // an edge along z, at x = +0.707
        double r = Math.sqrt(0.5);
        Box b = turned(2 * r + 0.05, 0, 0, 45, 0, 1, 0);    // an edge along y, at x = 0.757
        double faceOnly = Double.MAX_VALUE;
        double[] d = {b.cx - a.cx, b.cy - a.cy, b.cz - a.cz};
        for (Box p : new Box[] {a, b}) {
            for (int i = 0; i < 3; i++) {
                double[] n = p.normal(i);
                faceOnly = Math.min(faceOnly, a.radius(n) + b.radius(n) - Math.abs(Box.dot(d, n)));
            }
        }
        assertTrue(faceOnly > 0, "the face normals alone see an overlap");
        assertEquals(-0.05, Box.depth(a, b), 1e-5);
        assertFalse(Box.overlaps(a, b, 0));
    }

    @Test
    void intervalOfAStraightDrop() {
        Box body = Box.aabb(0, 65, 0, 1, 66, 1);
        Box floor = Box.aabb(0, 63, 0, 1, 64, 1);
        double[] iv = Box.interval(body, floor, 0);
        assertNotNull(iv);
        assertEquals(-3, iv[0], E);                         // from below it would meet the floor's bottom
        assertEquals(-1, iv[1], E);                         // falling, it lands after 1 block
        assertNull(Box.interval(body, Box.aabb(2, 60, 0, 3, 70, 1), 0), "beside: never at any height");
    }

    @Test
    void intervalOfATurnedBody() {
        // a cube turned 45 degrees about z: its lowest point is an edge, 0.707 under its centre
        Box body = turned(0.5, 66, 0.5, 45, 0, 0, 1);
        Box floor = Box.aabb(-1, 63, -1, 2, 64, 2);
        double[] iv = Box.interval(body, floor, 0);
        assertNotNull(iv);
        assertEquals(64 - (66 - Math.sqrt(0.5)), iv[1], 1e-5);
    }

    @Test
    void topOfATiltedBox() {
        // half-extents 0.5 x 0.1 x 0.5 turned 30 degrees about z: the top over its centre is 0.1 / cos 30 up
        Matrix4f m = new Matrix4f().translate(0, 64, 0).rotate((float) Math.toRadians(30), 0, 0, 1);
        Box b = Box.of(m, -0.5f, -0.1f, -0.5f, 0.5f, 0.1f, 0.5f);
        assertEquals(64 + 0.1 / Math.cos(Math.toRadians(30)), b.topAt(0, 0), 1e-5);
        assertTrue(Double.isNaN(b.topAt(3, 0)));
    }

    @Test
    void fromCornersMatchesTheMatrixBox() {
        Matrix4f m = new Matrix4f().translate(3, 64, -2).rotate(0.4f, 0.3f, 1, 0.2f).scale(1 / 16f);
        List<Vector3f> cs = Models.box(2, 0, 4, 14, 3, 12);
        double[][] c = new double[8][];
        Vector3f v = new Vector3f();
        for (int i = 0; i < 8; i++) {
            m.transformPosition(cs.get(i), v);
            c[i] = new double[] {v.x, v.y, v.z};
        }
        Box a = Box.fromCorners(c), b = Box.of(m, 2, 0, 4, 14, 3, 12);
        double[][] ca = a.corners(), cb = b.corners();
        for (int i = 0; i < 8; i++) {
            for (int k = 0; k < 3; k++) {
                assertEquals(c[i][k], ca[i][k], 1e-5, "corner " + i);
                assertEquals(cb[i][k], ca[i][k], 1e-5, "corner " + i);
            }
        }
    }

    @Test
    void flatElementsGetThickness() {
        // a sign's face: no depth at all
        Box flat = Box.aabb(0, 0, 0, 1, 1, 0);
        assertTrue(flat.volume() > 0);
        assertTrue(Box.overlaps(flat, Box.aabb(0.2, 0.2, -0.0005, 0.8, 0.8, 0.0005), 0));
        assertFalse(Box.overlaps(flat, Box.aabb(0.2, 0.2, 0.01, 0.8, 0.8, 0.02), 0));
    }

    @Test
    void sideDepthOfAPropPressedIntoAWall() {
        Box prop = Box.aabb(0, 64, 0, 1, 65, 1);
        Box wall = Box.aabb(0.97, 64, 0, 1.97, 66, 1);
        assertEquals(0.03, Box.sideDepth(prop, wall), E);
        assertTrue(Box.sideDepth(prop, Box.aabb(1.1, 64, 0, 2, 65, 1)) < 0);
    }

    @Test
    void rigidMotionMovesBoxes() {
        Box b = Box.aabb(0, 0, 0, 2, 1, 1);
        Rigid r = new Rigid(new org.joml.Quaterniond().rotationZ(Math.PI / 2), new org.joml.Vector3d(0, 0, 0),
                new org.joml.Vector3d(0, 1, 0));
        double[] bb = b.moved(r).bounds();
        // (0..2, 0..1) turned a quarter about z through the origin is (-1..0, 0..2), then up 1
        assertEquals(-1, bb[0], E);
        assertEquals(1, bb[1], E);
        assertEquals(0, bb[3], E);
        assertEquals(3, bb[4], E);
    }
}
