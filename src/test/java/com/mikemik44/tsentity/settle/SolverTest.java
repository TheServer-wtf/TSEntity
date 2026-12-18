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

import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;

import com.mikemik44.tsentity.settle.Solver.Body;
import com.mikemik44.tsentity.settle.Solver.Member;
import com.mikemik44.tsentity.settle.Solver.Plan;
import com.mikemik44.tsentity.settle.Solver.Settings;
import com.mikemik44.tsentity.settle.Solver.Status;
import com.mikemik44.tsentity.solid.Box;
import com.mikemik44.tsentity.solid.Sweep.Obstacle;

/**
 * The settle solve. Props here are simple boxes given relative to their entity (as the culling fit sees a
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

    // straight up and down -------------------------------------------------------------------------------------------

    @Test
    void dropsOntoTheFloor() {
        Member m = prop(0.5, 64, 0.5, -0.4f, 0.3f, -0.4f, 0.4f, 0.8f, 0.4f);   // floating 0.3 over the floor at 64
        Plan p = Solver.solve(body(m), floor(63), S);
        assertEquals(Status.MOVE, p.status());
        assertEquals(-0.3, p.drop(), E);
        assertEquals(0, p.entityDy());
        assertTrue(p.restsOn().contains("a block"), p.restsOn());
        assertEquals(-0.3f, p.transformations().get(0)[1], 1e-6f);
        assertArrayEquals(new float[] {0, 0, 0, 1}, java.util.Arrays.copyOfRange(p.transformations().get(0), 3, 7));
    }

    @Test
    void liftsAModelSunkIntoTheFloor() {
        Member m = prop(0.5, 64, 0.5, -0.4f, -0.2f, -0.4f, 0.4f, 0.3f, 0.4f);
        Plan p = Solver.solve(body(m), floor(63), S);
        assertEquals(0.2, p.drop(), E);
        assertTrue(p.restsOn().contains("a block"), p.restsOn());
    }

    @Test
    void skipsSunkDeeperThanMaxLift() {
        Member m = prop(0.5, 64, 0.5, -0.4f, -0.6f, -0.4f, 0.4f, -0.1f, 0.4f);
        Plan p = Solver.solve(body(m), floor(63), S);
        assertEquals(Status.SKIP, p.status());
        assertTrue(p.note().contains("max-lift"), p.note());
    }

    @Test
    void skipsDropsPastMaxDrop() {
        Member m = prop(0.5, 64, 0.5, -0.4f, 3f, -0.4f, 0.4f, 3.5f, 0.4f);   // drawn 3 blocks above its entity
        Plan p = Solver.solve(body(m), floor(55), S);
        assertEquals(Status.SKIP, p.status());
        assertTrue(p.note().contains("max-drop"), p.note());
    }

    @Test
    void alreadyRestingIsLeftAlone() {
        Member m = prop(0.5, 64, 0.5, -0.4f, 0f, -0.4f, 0.4f, 0.5f, 0.4f);
        assertEquals(Status.RESTING, Solver.solve(body(m), floor(63), S).status());
    }

    /** Touching a wall with nothing just under it (a shelf, a wall lamp): left alone. */
    @Test
    void mountedPropsAreLeftAlone() {
        Member m = prop(0.5, 65, 0.5, -0.5f, 0.5f, -0.4f, 0.5f, 0.8f, 0.4f); // x 0..1, bottom 65.5; floor top 64
        List<Obstacle> obs = with(floor(63), new Obstacle(Box.aabb(1, 64, 0, 2, 67, 1), false));
        Plan p = Solver.solve(body(m), obs, S);
        assertEquals(Status.SKIP, p.status());
        assertTrue(p.note().contains("mounted"), p.note());
    }

    /** By a wall but with the floor just under it: a floor prop, it settles. */
    @Test
    void floorPropBesideAWallSettles() {
        Member m = prop(0.5, 64, 0.5, -0.5f, 0.1f, -0.4f, 0.5f, 0.6f, 0.4f);
        List<Obstacle> obs = with(floor(63), new Obstacle(Box.aabb(1, 64, 0, 2, 67, 1), false));
        assertEquals(-0.1, Solver.solve(body(m), obs, S).drop(), E);
    }

    /** Pushed a pixel's fraction into a wall: touching it, not sunk in it, so it still drops onto the floor. */
    @Test
    void pressedIntoAWallIsNotSunk() {
        Member m = prop(0.5, 64, 0.5, -0.4f, 0.1f, -0.4f, 0.4f, 0.6f, 0.4f); // x 0.1..0.9
        List<Obstacle> obs = with(floor(63), new Obstacle(Box.aabb(0.87, 64, 0, 1.87, 67, 1), false));
        Plan p = Solver.solve(body(m), obs, S);
        assertEquals(Status.MOVE, p.status(), p.note());
        assertEquals(-0.1, p.drop(), E);
    }

    // the culling box rule (no model below its culling box) ---------------------------------------------------------

    /** A flat model: dropped onto the floor, the entity follows it (same block), the box with it. */
    @Test
    void entityFollowsAFlatDrop() {
        Member m = prop(0.5, 64.3, 0.5, -0.4f, 0f, -0.4f, 0.4f, 0.2f, 0.4f);
        Plan p = Solver.solve(body(m), floor(63), S);
        assertEquals(Status.MOVE, p.status());
        assertEquals(-0.3, p.drop(), E);
        assertEquals(-0.3, p.entityDy(), E);
        assertEquals(0f, p.transformations().get(0)[1], 1e-6f);   // the model rides along with its entity
        assertEquals(0, p.tilt(), 1e-9);
    }

    /** The entity follows only to the bottom of its block; the model goes the rest by its translation. */
    @Test
    void entityStopsAtItsBlockBottom() {
        Member m = prop(0.5, 64.1, 0.5, -0.4f, 0f, -0.4f, 0.4f, 0.2f, 0.4f);
        Plan p = Solver.solve(body(m), List.of(new Obstacle(Box.aabb(-1, 63, -1, 2, 63.5, 2), false)), S);
        assertEquals(Status.MOVE, p.status(), p.note());
        assertEquals(-0.1, p.entityDy(), E);
        assertEquals(-0.5f, p.transformations().get(0)[1], 1e-5f);
        assertTrue(lowest(m, p) >= m.y + p.entityDy() - 0.5 - E);
    }

    /** Resting there would put the model below its box even with the entity at its block's bottom: left alone. */
    @Test
    void skipsWhenTheEntityWouldNeedAnotherBlock() {
        Member m = prop(0.5, 64.1, 0.5, -0.4f, 0f, -0.4f, 0.4f, 0.2f, 0.4f);
        Plan p = Solver.solve(body(m), floor(62), S);  // floor top 63: a 1.1 drop
        assertEquals(Status.SKIP, p.status());
        assertTrue(p.note().contains("below its culling box"), p.note());
    }

    // lying on a slope -----------------------------------------------------------------------------------------------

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
    void plankAcrossTwoSteps() {
        Member m = plank();
        Plan p = Solver.solve(body(m), List.of(STEP_LOW, STEP_HIGH), S);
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
    void skipsSlopesPastMaxTilt() {
        Plan p = Solver.solve(body(plank()), List.of(STEP_LOW, STEP_HIGH), new Settings(2, 0.5, 10, 0.5));
        assertEquals(Status.SKIP, p.status());
        assertTrue(p.note().contains("max-tilt"), p.note());
    }

    @Test
    void skipsWhatWouldTipOver() {
        Plan p = Solver.solve(body(plank()), List.of(STEP_HIGH), S);
        assertEquals(Status.SKIP, p.status());
        assertTrue(p.note().contains("tip over"), p.note());
    }

    // riders and stacks ----------------------------------------------------------------------------------------------

    /** A text display riding a prop: turning only about the vertical, it takes a straight drop in its translation. */
    @Test
    void verticalBillboardRiderTakesTheDrop() {
        Member base = prop(0.5, 64, 0.5, -0.4f, 0.3f, -0.4f, 0.4f, 0.8f, 0.4f);
        Member text = new Member(UUID.randomUUID(), 0.5, 64, 0.5, 0, 0, false, true, true, ID.clone(), List.of(), new float[0]);
        Plan p = Solver.solve(new Body(List.of(base, text), "test"), floor(63), S);
        assertEquals(Status.MOVE, p.status(), p.note());
        assertEquals(-0.3f, p.transformations().get(1)[1], 1e-6f);
        // one facing the viewer fully (CENTER) can't be moved without moving the entity, which can't go lower in its block here
        Member centre = new Member(UUID.randomUUID(), 0.5, 64, 0.5, 0, 0, false, false, true, ID.clone(), List.of(), new float[0]);
        Plan q = Solver.solve(new Body(List.of(base, centre), "test"), floor(63), S);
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
                List.of(List.of(low.id), List.of(high.id)), props, S);
        assertEquals(-0.3, plans.get(1).drop(), E);
        assertEquals(-0.3, plans.get(0).drop(), E);
        assertTrue(plans.get(0).restsOn().contains("another prop"), plans.get(0).restsOn());
    }

    @Test
    void emptyBodyIsSkipped() {
        Member text = new Member(UUID.randomUUID(), 0.5, 64, 0.5, 0, 0, false, true, true, ID.clone(), List.of(), new float[0]);
        Plan p = Solver.solve(body(text), floor(63), S);
        assertEquals(Status.SKIP, p.status());
        assertNull(p.restsOn());
    }
}
