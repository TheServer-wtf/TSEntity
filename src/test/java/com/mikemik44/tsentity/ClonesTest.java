package com.mikemik44.tsentity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;

import org.bukkit.entity.Display;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

/**
 * /tsentity removeclone's matching: same place, same effective transform (yaw and the transformation's rotation count
 * the same), the grouping over a grid, and which member stays.
 */
class ClonesTest {

    static Transformation t(Vector3f translation, Quaternionf left, float scale) {
        return new Transformation(translation, left, new Vector3f(scale, scale, scale), new Quaternionf());
    }

    static Clones.Pose pose(double x, double y, double z, float yaw, float pitch, Transformation t) {
        return new Clones.Pose("world", x, y, z, Display.Billboard.FIXED, yaw, pitch, t);
    }

    static boolean clones(Clones.Pose a, Clones.Pose b) {
        return Clones.samePlace(a, b) && Clones.sameTransform(a, b);
    }

    @Test
    void aYawAndTheSameTurnInTheTransformationAreClones() {
        // yaw 90 with the model 0.5 out along x, against yaw 0 with the client's Ry(-90) in the left rotation and the
        // translation turned the same way
        Clones.Pose byYaw = pose(10.5, 64, -3.25, 90, 0, t(new Vector3f(0.5f, 0, 0), new Quaternionf(), 1));
        Vector3f turned = new Quaternionf().rotationY((float) Math.toRadians(-90)).transform(new Vector3f(0.5f, 0, 0));
        Clones.Pose byRotation = pose(10.5, 64, -3.25, 0, 0,
                t(turned, new Quaternionf().rotationY((float) Math.toRadians(-90)), 1));
        assertTrue(clones(byYaw, byRotation));
        // pitch the same way: Rx(pitch) in front of the transformation
        Clones.Pose byPitch = pose(0, 0, 0, 0, 30, t(new Vector3f(), new Quaternionf(), 2));
        Clones.Pose byLeft = pose(0, 0, 0, 0, 0, t(new Vector3f(), new Quaternionf().rotationX((float) Math.toRadians(30)), 2));
        assertTrue(clones(byPitch, byLeft));
        // 450 degrees of yaw is 90
        assertTrue(clones(byYaw, pose(10.5, 64, -3.25, 450, 0, t(new Vector3f(0.5f, 0, 0), new Quaternionf(), 1))));
    }

    @Test
    void theSamePropElsewhereOrPosedDifferentlyIsNotAClone() {
        Transformation same = t(new Vector3f(-0.5f, 0, -0.5f), new Quaternionf(), 1);
        Clones.Pose a = pose(1, 2, 3, 0, 0, same);
        assertTrue(clones(a, pose(1, 2, 3, 0, 0, same)));
        assertTrue(clones(a, pose(1 + 5e-5, 2, 3, 0, 0, same)));            // within 1e-4
        assertFalse(clones(a, pose(1.001, 2, 3, 0, 0, same)));              // a millimetre away
        assertFalse(clones(a, pose(1, 3, 3, 0, 0, same)));                  // the next block up
        assertFalse(clones(a, new Clones.Pose("world_nether", 1, 2, 3, Display.Billboard.FIXED, 0, 0, same)));
        assertFalse(clones(a, pose(1, 2, 3, 90, 0, same)));                 // turned
        assertFalse(clones(a, pose(1, 2, 3, 0, 0, t(new Vector3f(-0.5f, 0, -0.5f), new Quaternionf(), 1.01f))));
        // the same turn by yaw, but a translation that isn't turned with it: the model ends up elsewhere
        assertFalse(clones(pose(1, 2, 3, 90, 0, t(new Vector3f(0.5f, 0, 0), new Quaternionf(), 1)),
                pose(1, 2, 3, 0, 0, t(new Vector3f(0.5f, 0, 0), new Quaternionf().rotationY((float) Math.toRadians(-90)), 1))));
    }

    @Test
    void billboards() {
        Transformation id = t(new Vector3f(), new Quaternionf(), 1);
        // CENTER faces the viewer whatever its yaw and pitch
        assertTrue(Clones.sameTransform(new Clones.Pose("w", 0, 0, 0, Display.Billboard.CENTER, 10, 20, id),
                new Clones.Pose("w", 0, 0, 0, Display.Billboard.CENTER, 200, -5, id)));
        // HORIZONTAL keeps its yaw
        assertFalse(Clones.sameTransform(new Clones.Pose("w", 0, 0, 0, Display.Billboard.HORIZONTAL, 10, 0, id),
                new Clones.Pose("w", 0, 0, 0, Display.Billboard.HORIZONTAL, 20, 0, id)));
        assertTrue(Clones.sameTransform(new Clones.Pose("w", 0, 0, 0, Display.Billboard.HORIZONTAL, 350, 0, id),
                new Clones.Pose("w", 0, 0, 0, Display.Billboard.HORIZONTAL, -10, 45, id)));
        // VERTICAL keeps its pitch
        assertFalse(Clones.sameTransform(new Clones.Pose("w", 0, 0, 0, Display.Billboard.VERTICAL, 0, 10, id),
                new Clones.Pose("w", 0, 0, 0, Display.Billboard.VERTICAL, 0, 20, id)));
        // a billboard and a fixed display aren't clones
        assertFalse(Clones.sameTransform(new Clones.Pose("w", 0, 0, 0, Display.Billboard.CENTER, 0, 0, id),
                new Clones.Pose("w", 0, 0, 0, Display.Billboard.FIXED, 0, 0, id)));
    }

    @Test
    void grouping() {
        Transformation id = t(new Vector3f(), new Quaternionf(), 1);
        // 0, 1, 3 clones (3 across a grid cell boundary from 0, within 1e-4); 2 the same prop a block away; 4 the same
        // place but another prop; 5 and 6 a second pair
        List<Clones.Pose> poses = List.of(
                pose(0.0009999, 64, 0, 0, 0, id),
                pose(0.0009999, 64, 0, 0, 0, id),
                pose(1.0009999, 64, 0, 0, 0, id),
                pose(0.0010001, 64, 0, 0, 0, id),
                pose(0.0009999, 64, 0, 0, 0, id),
                pose(-7, 70, 3, 45, 0, id),
                pose(-7, 70, 3, 45, 0, id));
        List<String> looks = List.of("chair", "chair", "chair", "chair", "table", "lamp", "lamp");
        List<List<Integer>> groups = Clones.group(poses, (i, j) -> looks.get(i).equals(looks.get(j)));
        assertEquals(List.of(List.of(0, 1, 3), List.of(5, 6)), groups);
        assertTrue(Clones.group(poses.subList(0, 3), (i, j) -> i == j).isEmpty());   // nothing looks the same
    }

    @Test
    void whichOneStays() {
        List<Integer> g = List.of(4, 7, 9);
        // the first carrying passengers
        assertEquals(7, Clones.keeper(g, i -> i == 7 || i == 9, i -> Set.of()));
        // else the one carrying the most data
        assertEquals(9, Clones.keeper(g, i -> false, i -> i == 9 ? Set.of("tag a", "data x:y") : Set.of()));
        // else the first (lowest entity id)
        assertEquals(4, Clones.keeper(g, i -> false, i -> Set.of()));
        // a clone goes only if it carries no passengers and nothing the kept one lacks
        assertTrue(Clones.removable(Set.of("tag a"), Set.of(), false));
        assertTrue(Clones.removable(Set.of("tag a"), Set.of("tag a"), false));
        assertFalse(Clones.removable(Set.of(), Set.of("data shop:id"), false));
        assertFalse(Clones.removable(Set.of(), Set.of(), true));
    }
}
