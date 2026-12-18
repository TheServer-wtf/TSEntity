package com.mikemik44.tsentity.settle;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Quaterniond;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

import com.mikemik44.tsentity.settle.Solver.Body;
import com.mikemik44.tsentity.settle.Solver.Member;
import com.mikemik44.tsentity.settle.Solver.Mode;
import com.mikemik44.tsentity.settle.Solver.Obstacle;
import com.mikemik44.tsentity.settle.Solver.Plan;
import com.mikemik44.tsentity.settle.Solver.Settings;
import com.mikemik44.tsentity.settle.Solver.Status;

/**
 * The settle solve, both modes. Props here are simple boxes given relative to their entity (as the culling fit sees a
 * model); the culling box bottom is the entity's y - 0.5 (Culling.PAD).
 */
class SolverTest {

    private static final Settings S = new Settings(2.0, 0.5, 30, 0.5);
    private static final float[] ID = {0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 0, 0, 0, 1};
    private static final double E = 1e-5;

    // building blocks ------------------------------------------------------------------------------------------------

    /** A display at (x, y, z) whose model is the box x0..x1 (blocks, from the entity) through {@code local}. */
    private static Member prop(double x, double y, double z, Matrix4f local, float x0, float y0, float z0, float x1, float y1,
                               float z1) {
        Box rel = Box.of(local, x0, y0, z0, x1, y1, z1);
        float[] corners = new float[24];
        int k = 0;
        for (double[] c : rel.corners()) for (double v : c) corners[k++] = (float) v;
        return new Member(UUID.randomUUID(), x, y, z, 0, 0, true, false, true, ID.clone(), List.of(rel.moved(x, y, z)), corners);
    }

    private static Member prop(double x, double y, double z, float x0, float y0, float z0, float x1, float y1, float z1) {
        return prop(x, y, z, new Matrix4f(), x0, y0, z0, x1, y1, z1);
    }

    private static Body body(Member... ms) {
        return new Body(List.of(ms), "test");
    }

    /** A floor of full blocks at block height y (its top is y + 1), x and z from -2 to 2. */
    private static List<Obstacle> floor(int y) {
        List<Obstacle> out = new ArrayList<>();
        for (int x = -2; x <= 2; x++) for (int z = -2; z <= 2; z++) out.add(new Obstacle(Box.aabb(x, y, z, x + 1, y + 1, z + 1), false));
        return out;
    }

    private static List<Obstacle> with(List<Obstacle> a, Obstacle... more) {
        List<Obstacle> out = new ArrayList<>(a);
        out.addAll(List.of(more));
        return out;
    }

    private static double lowest(Member m, Plan p) {
        return Solver.lowestAfter(m, p.motion());
    }

    // plain ----------------------------------------------------------------------------------------------------------

    @Test
    void plainDropsOntoTheFloor() {
        Member m = prop(0.5, 64, 0.5, -0.4f, 0.3f, -0.4f, 0.4f, 0.8f, 0.4f);   // floating 0.3 over the floor at 64
        Plan p = Solver.solve(body(m), floor(63), S, Mode.PLAIN);
        assertEquals(Status.MOVE, p.status());
        assertEquals(-0.3, p.drop(), E);
        assertEquals(0, p.entityDy());
        assertTrue(p.restsOn().contains("a block"), p.restsOn());
        assertEquals(-0.3f, p.transformations().get(0)[1], 1e-6f);
        assertArrayEquals(new float[] {0, 0, 0, 1}, java.util.Arrays.copyOfRange(p.transformations().get(0), 3, 7));
    }

    /** Nothing under it: straight down to the culling box bottom (64 - 0.5), and no further. */
    @Test
    void plainStopsAtTheCullingBoxBottom() {
        Member m = prop(0.5, 64, 0.5, -0.4f, 0.2f, -0.4f, 0.4f, 0.7f, 0.4f);
        Plan p = Solver.solve(body(m), floor(60), S, Mode.PLAIN);
        assertEquals(Status.MOVE, p.status());
        assertEquals(-0.7, p.drop(), E);
        assertEquals(63.5, lowest(m, p), E);
        assertTrue(p.restsOn().contains("culling box"), p.restsOn());
    }

    @Test
    void plainStopsOnAPropInTheWay() {
        Member m = prop(0.5, 64, 0.5, -0.4f, 0.2f, -0.4f, 0.4f, 0.7f, 0.4f);
        Plan p = Solver.solve(body(m), with(floor(60), new Obstacle(Box.aabb(0, 63.7, 0, 1, 63.8, 1), true)), S, Mode.PLAIN);
        assertEquals(-0.4, p.drop(), E);
        assertTrue(p.restsOn().contains("another prop"), p.restsOn());
    }

    /** Hanging below its culling box (lowest point 63.2, box bottom 63.5): up to the box bottom. */
    @Test
    void plainLiftsAModelHangingBelowItsBox() {
        Member m = prop(0.5, 64, 0.5, -0.4f, -0.8f, -0.4f, 0.4f, -0.3f, 0.4f);
        Plan p = Solver.solve(body(m), floor(60), S, Mode.PLAIN);
        assertEquals(Status.MOVE, p.status());
        assertEquals(0.3, p.drop(), E);
        assertEquals(63.5, lowest(m, p), E);
    }

    @Test
    void plainLiftsAModelSunkIntoTheFloor() {
        Member m = prop(0.5, 64, 0.5, -0.4f, -0.2f, -0.4f, 0.4f, 0.3f, 0.4f);
        Plan p = Solver.solve(body(m), floor(63), S, Mode.PLAIN);
        assertEquals(0.2, p.drop(), E);
        assertTrue(p.restsOn().contains("a block"), p.restsOn());
    }

    @Test
    void plainSkipsSunkDeeperThanMaxLift() {
        Member m = prop(0.5, 64, 0.5, -0.4f, -0.6f, -0.4f, 0.4f, -0.1f, 0.4f);
        Plan p = Solver.solve(body(m), floor(63), S, Mode.PLAIN);
        assertEquals(Status.SKIP, p.status());
        assertTrue(p.note().contains("max-lift"), p.note());
    }

    @Test
    void plainSkipsDropsPastMaxDrop() {
        Member m = prop(0.5, 64, 0.5, -0.4f, 3f, -0.4f, 0.4f, 3.5f, 0.4f);   // drawn 3 blocks above its entity
        Plan p = Solver.solve(body(m), floor(55), S, Mode.PLAIN);
        assertEquals(Status.SKIP, p.status());
        assertTrue(p.note().contains("max-drop"), p.note());
    }

    @Test
    void alreadyRestingIsLeftAlone() {
        Member m = prop(0.5, 64, 0.5, -0.4f, 0f, -0.4f, 0.4f, 0.5f, 0.4f);
        assertEquals(Status.RESTING, Solver.solve(body(m), floor(63), S, Mode.PLAIN).status());
        assertEquals(Status.RESTING, Solver.solve(body(m), floor(63), S, Mode.PHYSICS).status());
    }

    /** Touching a wall with nothing just under it (a shelf, a wall lamp): left alone in both modes. */
    @Test
    void mountedPropsAreLeftAlone() {
        Member m = prop(0.5, 65, 0.5, -0.5f, 0.5f, -0.4f, 0.5f, 0.8f, 0.4f); // x 0..1, bottom 65.5; floor top 64
        List<Obstacle> obs = with(floor(63), new Obstacle(Box.aabb(1, 64, 0, 2, 67, 1), false));
        for (Mode mode : Mode.values()) {
            Plan p = Solver.solve(body(m), obs, S, mode);
            assertEquals(Status.SKIP, p.status(), mode.word);
            assertTrue(p.note().contains("mounted"), p.note());
        }
    }

    /** By a wall but with the floor just under it: a floor prop, it settles. */
    @Test
    void floorPropBesideAWallSettles() {
        Member m = prop(0.5, 64, 0.5, -0.5f, 0.1f, -0.4f, 0.5f, 0.6f, 0.4f);
        List<Obstacle> obs = with(floor(63), new Obstacle(Box.aabb(1, 64, 0, 2, 67, 1), false));
        assertEquals(-0.1, Solver.solve(body(m), obs, S, Mode.PLAIN).drop(), E);
    }

    /** Pushed a pixel's fraction into a wall: touching it, not sunk in it, so it still drops onto the floor. */
    @Test
    void pressedIntoAWallIsNotSunk() {
        Member m = prop(0.5, 64, 0.5, -0.4f, 0.1f, -0.4f, 0.4f, 0.6f, 0.4f); // x 0.1..0.9
        List<Obstacle> obs = with(floor(63), new Obstacle(Box.aabb(0.87, 64, 0, 1.87, 67, 1), false));
        Plan p = Solver.solve(body(m), obs, S, Mode.PLAIN);
        assertEquals(Status.MOVE, p.status(), p.note());
        assertEquals(-0.1, p.drop(), E);
    }

    // the culling box rule (no model below its culling box) ---------------------------------------------------------

    /** A support just above the box bottom (63.51): it rests on it. */
    @Test
    void supportJustAboveTheBoxBottom() {
        Member m = prop(0.5, 64, 0.5, -0.4f, 0.3f, -0.4f, 0.4f, 0.8f, 0.4f);
        Plan p = Solver.solve(body(m), with(floor(60), new Obstacle(Box.aabb(0, 63.4, 0, 1, 63.51, 1), true)), S, Mode.PLAIN);
        assertEquals(63.51, lowest(m, p), E);
        assertTrue(p.restsOn().contains("another prop"), p.restsOn());
    }

    /** A support just past it (63.49): never searched for; it stops at the box bottom, 0.01 over the support. */
    @Test
    void supportJustBelowTheBoxBottom() {
        Member m = prop(0.5, 64, 0.5, -0.4f, 0.3f, -0.4f, 0.4f, 0.8f, 0.4f);
        Plan p = Solver.solve(body(m), with(floor(60), new Obstacle(Box.aabb(0, 63.4, 0, 1, 63.49, 1), true)), S, Mode.PLAIN);
        assertEquals(63.5, lowest(m, p), E);
        assertTrue(p.restsOn().contains("culling box"), p.restsOn());
    }

    /** A tilted model: its lowest corner (not its middle) lands on the box bottom; its turn is kept. */
    @Test
    void plainTiltedModelLandsItsLowestCorner() {
        Matrix4f tilt = new Matrix4f().translate(0, 0.55f, 0).rotateX((float) Math.toRadians(20)).translate(0, -0.55f, 0);
        Member m = prop(0.5, 64, 0.5, tilt, -0.4f, 0.3f, -0.4f, 0.4f, 0.8f, 0.4f);
        Plan p = Solver.solve(body(m), floor(60), S, Mode.PLAIN);
        assertEquals(Status.MOVE, p.status());
        assertEquals(63.5, lowest(m, p), E);
        assertTrue(p.motion().noTurn());
        assertArrayEquals(new float[] {0, 0, 0, 1}, java.util.Arrays.copyOfRange(p.transformations().get(0), 3, 7));
    }

    /** A flat model in withphysics: dropped onto the floor, the entity follows it (same block), the box with it. */
    @Test
    void physicsFlatDropEntityFollows() {
        Member m = prop(0.5, 64.3, 0.5, -0.4f, 0f, -0.4f, 0.4f, 0.2f, 0.4f);
        Plan p = Solver.solve(body(m), floor(63), S, Mode.PHYSICS);
        assertEquals(Status.MOVE, p.status());
        assertEquals(-0.3, p.drop(), E);
        assertEquals(-0.3, p.entityDy(), E);
        assertEquals(0f, p.transformations().get(0)[1], 1e-6f);   // the model rides along with its entity
        assertEquals(0, p.tilt(), 1e-9);
    }

    /** The entity follows only to the bottom of its block; the model goes the rest by its translation. */
    @Test
    void physicsEntityStopsAtItsBlockBottom() {
        Member m = prop(0.5, 64.1, 0.5, -0.4f, 0f, -0.4f, 0.4f, 0.2f, 0.4f);
        Plan p = Solver.solve(body(m), List.of(new Obstacle(Box.aabb(-1, 63, -1, 2, 63.5, 2), false)), S, Mode.PHYSICS);
        assertEquals(Status.MOVE, p.status(), p.note());
        assertEquals(-0.1, p.entityDy(), E);
        assertEquals(-0.5f, p.transformations().get(0)[1], 1e-5f);
        assertTrue(lowest(m, p) >= m.y + p.entityDy() - 0.5 - E);
    }

    /** Resting there would put the model below its box even with the entity at its block's bottom: left alone. */
    @Test
    void physicsSkipsWhenTheEntityWouldNeedAnotherBlock() {
        Member m = prop(0.5, 64.1, 0.5, -0.4f, 0f, -0.4f, 0.4f, 0.2f, 0.4f);
        Plan p = Solver.solve(body(m), floor(62), S, Mode.PHYSICS);  // floor top 63: a 1.1 drop
        assertEquals(Status.SKIP, p.status());
        assertTrue(p.note().contains("below its culling box"), p.note());
    }

    // withphysics: lying on a slope ----------------------------------------------------------------------------------

    private static final Obstacle STEP_LOW = new Obstacle(Box.aabb(0, 63, 0, 1, 64, 1), false);
    private static final Obstacle STEP_HIGH = new Obstacle(Box.aabb(2, 63, 0, 3, 64.5, 1), false);

    /** A plank 3 long from x 0 to 3, 0.1 over the high step (x 2..3, top 64.5); the low step (x 0..1) has its top at 64. */
    private static Member plank() {
        return prop(1.5, 64.6, 0.5, -1.5f, 0f, -0.5f, 1.5f, 0.1f, 0.5f);
    }

    /**
     * It drops onto the high step, its middle hangs over the gap, so it tips about the high step's edge until its far
     * end rests on the low step: sin(angle) = 0.5 / 2.
     */
    @Test
    void physicsPlankAcrossTwoSteps() {
        Member m = plank();
        Plan p = Solver.solve(body(m), List.of(STEP_LOW, STEP_HIGH), S, Mode.PHYSICS);
        assertEquals(Status.MOVE, p.status(), p.note());
        assertEquals(Math.toDegrees(Math.asin(0.25)), p.tilt(), 0.3);
        Box after = p.after().get(0);
        assertTrue(Box.depth(after, STEP_LOW.box()) > -0.01 && Box.depth(after, STEP_HIGH.box()) > -0.01, "touches both");
        assertTrue(Box.depth(after, STEP_LOW.box()) < 2e-3 && Box.depth(after, STEP_HIGH.box()) < 2e-3, "sunk in neither");
        // the entity followed its model down inside its block, and the model is above its new culling box
        assertTrue(p.entityDy() < 0 && m.y + p.entityDy() >= 64, "entity " + p.entityDy());
        assertTrue(lowest(m, p) >= m.y + p.entityDy() - 0.5 - E);
        // the turn went into the left rotation: about z
        float[] t = p.transformations().get(0);
        Quaternionf l = new Quaternionf(t[3], t[4], t[5], t[6]);
        assertEquals(0, l.x, 1e-4);
        assertEquals(0, l.y, 1e-4);
        assertEquals(Math.toRadians(p.tilt()), 2 * Math.asin(Math.abs(l.z)), 1e-3);
    }

    @Test
    void physicsSkipsSlopesPastMaxTilt() {
        Plan p = Solver.solve(body(plank()), List.of(STEP_LOW, STEP_HIGH), new Settings(2, 0.5, 10, 0.5), Mode.PHYSICS);
        assertEquals(Status.SKIP, p.status());
        assertTrue(p.note().contains("max-tilt"), p.note());
    }

    @Test
    void physicsSkipsWhatWouldTipOver() {
        Plan p = Solver.solve(body(plank()), List.of(STEP_HIGH), S, Mode.PHYSICS);
        assertEquals(Status.SKIP, p.status());
        assertTrue(p.note().contains("tip over"), p.note());
    }

    /** Plain mode never turns: the same plank just drops onto the high step. */
    @Test
    void plainNeverTurns() {
        Plan p = Solver.solve(body(plank()), List.of(STEP_LOW, STEP_HIGH), S, Mode.PLAIN);
        assertEquals(Status.MOVE, p.status());
        assertEquals(-0.1, p.drop(), E);
        assertTrue(p.motion().noTurn());
    }

    // rebasing a transformation --------------------------------------------------------------------------------------

    /**
     * Whatever the display's yaw, pitch and transformation, the rebased transformation (with the entity moved by e)
     * draws every model point exactly where the motion puts it.
     */
    @Test
    void rebaseKeepsTheModelWhereTheMotionPutsIt() {
        Quaternionf left = new Quaternionf().rotateXYZ(0.3f, -0.7f, 0.2f), right = new Quaternionf().rotateY(0.9f);
        float[] t = {0.1f, 0.3f, -0.2f, left.x, left.y, left.z, left.w, 1.5f, 0.5f, 2f, right.x, right.y, right.z, right.w};
        Member m = new Member(UUID.randomUUID(), 10.2, 64.7, -3.1, 30, 10, true, false, true, t, List.of(), new float[0]);
        Rigid w = new Rigid(new Quaterniond().fromAxisAngleRad(new Vector3d(0.3, 1, 0.4).normalize(), 0.25),
                new Vector3d(10, 64, -3), new Vector3d(0.1, -0.4, 0.05));
        double e = -0.2;
        float[] t2 = Solver.rebase(m, w, e);
        for (Vector3d p : new Vector3d[] {new Vector3d(), new Vector3d(1, 0, 0), new Vector3d(0.3, -0.5, 0.8)}) {
            Vector3d before = matrix(m, t).transformPosition(new Vector3d(p)).add(m.x, m.y, m.z);
            Vector3d after = matrix(m, t2).transformPosition(new Vector3d(p)).add(m.x, m.y + e, m.z);
            Vector3d want = w.apply(before);
            assertEquals(want.x, after.x, 1e-4);
            assertEquals(want.y, after.y, 1e-4);
            assertEquals(want.z, after.z, 1e-4);
        }
    }

    /** Culling.displayMatrix for a FIXED display, in doubles. */
    private static Matrix4d matrix(Member m, float[] t) {
        return new Matrix4d().rotateY(Math.toRadians(-m.yaw)).rotateX(Math.toRadians(m.pitch)).translate(t[0], t[1], t[2])
                .rotate(new Quaterniond(t[3], t[4], t[5], t[6])).scale(t[7], t[8], t[9])
                .rotate(new Quaterniond(t[10], t[11], t[12], t[13]));
    }

    // riders and stacks ----------------------------------------------------------------------------------------------

    /** A text display riding a prop: turning only about the vertical, it takes a straight drop in its translation. */
    @Test
    void verticalBillboardRiderTakesTheDrop() {
        Member base = prop(0.5, 64, 0.5, -0.4f, 0.3f, -0.4f, 0.4f, 0.8f, 0.4f);
        Member text = new Member(UUID.randomUUID(), 0.5, 64, 0.5, 0, 0, false, true, true, ID.clone(), List.of(), new float[0]);
        Plan p = Solver.solve(new Body(List.of(base, text), "test"), floor(63), S, Mode.PLAIN);
        assertEquals(Status.MOVE, p.status(), p.note());
        assertEquals(-0.3f, p.transformations().get(1)[1], 1e-6f);
        // one facing the viewer fully (CENTER) can't be moved without moving the entity, which plain never does
        Member centre = new Member(UUID.randomUUID(), 0.5, 64, 0.5, 0, 0, false, false, true, ID.clone(), List.of(), new float[0]);
        Plan q = Solver.solve(new Body(List.of(base, centre), "test"), floor(63), S, Mode.PLAIN);
        assertEquals(Status.SKIP, q.status());
        assertTrue(q.note().contains("billboard"), q.note());
    }

    /** A prop resting on another: the lower one settles first and the upper one lands where it ended up. */
    @Test
    void stackedPropsSettleTogether() {
        Member low = prop(0.5, 64.3, 0.5, -0.4f, 0f, -0.4f, 0.4f, 0.2f, 0.4f);     // 64.3..64.5, floor at 64
        Member high = prop(0.5, 64.5, 0.5, -0.3f, 0f, -0.3f, 0.3f, 0.2f, 0.3f);    // on top of it
        Map<UUID, List<Box>> props = new HashMap<>();
        props.put(low.id, low.boxes);
        props.put(high.id, high.boxes);
        List<Plan> plans = Solver.solveAll(List.of(body(high), body(low)), List.of(floor(63), floor(63)),
                List.of(List.of(low.id), List.of(high.id)), props, S, Mode.PLAIN);
        assertEquals(-0.3, plans.get(1).drop(), E);
        assertEquals(-0.3, plans.get(0).drop(), E);
        assertTrue(plans.get(0).restsOn().contains("another prop"), plans.get(0).restsOn());
    }

    @Test
    void emptyBodyIsSkipped() {
        Member text = new Member(UUID.randomUUID(), 0.5, 64, 0.5, 0, 0, false, true, true, ID.clone(), List.of(), new float[0]);
        Plan p = Solver.solve(body(text), floor(63), S, Mode.PLAIN);
        assertEquals(Status.SKIP, p.status());
        assertNull(p.restsOn());
    }
}
