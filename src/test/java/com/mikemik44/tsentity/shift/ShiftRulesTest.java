package com.mikemik44.tsentity.shift;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import com.mikemik44.tsentity.shift.ShiftRules.Direction;
import com.mikemik44.tsentity.shift.ShiftRules.Model;
import com.mikemik44.tsentity.shift.ShiftRules.Move;
import com.mikemik44.tsentity.solid.Box;
import com.mikemik44.tsentity.solid.Sweep.Obstacle;

/**
 * What each direction of /tsentity shift does. The entity stands at (0.5, 64, 0.5), so the bottom of its culling box is
 * 63.5; models are boxes given relative to it.
 */
class ShiftRulesTest {

    private static final double PAD = 0.5, E = 1e-5;

    private static Model model(double sink, Box... rel) {
        List<Box> world = new ArrayList<>();
        float[] corners = new float[rel.length * 24];
        int k = 0;
        for (Box b : rel) {
            world.add(b.moved(0.5, 64, 0.5));
            for (double[] c : b.corners()) for (double v : c) corners[k++] = (float) v;
        }
        return new Model(corners, world, sink);
    }

    /** A model 0.8 wide and {@code high} high whose bottom is at {@code bottom} from its entity. */
    private static Model cube(double bottom, double high) {
        return model(0, Box.aabb(-0.4, bottom, -0.4, 0.4, bottom + high, 0.4));
    }

    private static Obstacle block(double x, double y, double z) {
        return new Obstacle(Box.aabb(x, y, z, x + 1, y + 1, z + 1), false);
    }

    private static Obstacle prop(double x0, double y0, double z0, double x1, double y1, double z1) {
        return new Obstacle(Box.aabb(x0, y0, z0, x1, y1, z1), true);
    }

    /** Full blocks at height y (top y + 1), x and z from -2 to 2. */
    private static List<Obstacle> floor(int y, Obstacle... more) {
        List<Obstacle> out = new ArrayList<>(List.of(more));
        for (int x = -2; x <= 2; x++) for (int z = -2; z <= 2; z++) out.add(block(x, y, z));
        return out;
    }

    private static void moves(Move m, Direction dir, double dy, String why) {
        assertTrue(m.moves(), m.why());
        assertEquals(dir, m.dir());
        assertEquals(0, m.dx());
        assertEquals(dy, m.dy(), E);
        assertEquals(0, m.dz());
        assertTrue(m.why().contains(why), m.why());
    }

    private static void stays(Move m, String why) {
        assertFalse(m.moves(), "moved " + m.dy());
        assertTrue(m.why().contains(why), m.why());
    }

    // down -----------------------------------------------------------------------------------------------------------

    @Test
    void downToTheBoxBottom() {
        moves(ShiftRules.down(cube(0.2, 0.5), floor(60), PAD), Direction.DOWN, -0.7, "culling box");
    }

    @Test
    void downStopsOnABlock() {
        moves(ShiftRules.down(cube(0.3, 0.5), floor(63), PAD), Direction.DOWN, -0.3, "a block");
    }

    @Test
    void downStopsOnAProp() {
        moves(ShiftRules.down(cube(0.2, 0.5), floor(60, prop(0, 63.7, 0, 1, 63.8, 1)), PAD), Direction.DOWN, -0.4, "another prop");
    }

    /** A support just over the box bottom (63.51) holds it; one just under (63.49) is never looked for. */
    @Test
    void downSupportsJustAboveAndBelowTheBoxBottom() {
        moves(ShiftRules.down(cube(0.3, 0.5), floor(60, prop(0, 63.4, 0, 1, 63.51, 1)), PAD), Direction.DOWN, -0.79, "another prop");
        moves(ShiftRules.down(cube(0.3, 0.5), floor(60, prop(0, 63.4, 0, 1, 63.49, 1)), PAD), Direction.DOWN, -0.8, "culling box");
    }

    /** However far up the model is drawn, and with a thin plate on the way. */
    @Test
    void downFromFarUp() {
        moves(ShiftRules.down(cube(9, 0.5), floor(60), PAD), Direction.DOWN, -9.5, "culling box");
        moves(ShiftRules.down(cube(9, 0.5), floor(60, prop(0, 66, 0, 1, 66.01, 1)), PAD), Direction.DOWN, -6.99, "another prop");
    }

    @Test
    void downNeverRaises() {
        stays(ShiftRules.down(cube(-0.5, 0.5), floor(60), PAD), "already at the bottom");
        stays(ShiftRules.down(cube(-0.9, 0.5), floor(60), PAD), "below the bottom");
        stays(ShiftRules.down(cube(0, 0.5), floor(63), PAD), "already rests on a block");
        stays(ShiftRules.down(cube(-0.2, 0.5), floor(63), PAD), "sunk");
        // a hair into the floor (model corners are floats) is resting on it, not sunk
        stays(ShiftRules.down(cube(-0.001, 0.5), floor(63), PAD), "already rests on a block");
    }

    /** A model drawn turned: its lowest corner lands on the box bottom. */
    @Test
    void downTurnedModelLandsItsLowestCorner() {
        Matrix4f turn = new Matrix4f().translate(0, 0.55f, 0).rotateX((float) Math.toRadians(20)).translate(0, -0.55f, 0);
        Model m = model(0, Box.of(turn, -0.4f, 0.3f, -0.4f, 0.4f, 0.8f, 0.4f));
        Move d = ShiftRules.down(m, floor(60), PAD);
        double low = Double.MAX_VALUE;
        for (double[] c : m.boxes().get(0).corners()) low = Math.min(low, c[1]);
        assertEquals(63.5, low + d.dy(), E);
    }

    /** Pushed into a wall beside it (0.1 deep): the wall doesn't hold it up. */
    @Test
    void downBesideAWall() {
        moves(ShiftRules.down(cube(0.3, 0.5), floor(63, block(0.8, 64, 0), block(0.8, 65, 0)), PAD), Direction.DOWN, -0.3, "a block");
    }

    // up -------------------------------------------------------------------------------------------------------------

    @Test
    void upOutOfTheGround() {
        moves(ShiftRules.up(cube(-0.2, 0.5), floor(63), PAD), Direction.UP, 0.2, "out of a block");
    }

    /** Deep in two layers of blocks, all the way up. */
    @Test
    void upOutOfSeveralBlocks() {
        List<Obstacle> two = floor(63);
        two.addAll(floor(62));
        moves(ShiftRules.up(cube(-1.4, 0.5), two, PAD), Direction.UP, 1.4, "out of a block");
    }

    /** Entity and model 6 deep in blocks. */
    @Test
    void upTooDeepIsLeftAlone() {
        List<Obstacle> ground = new ArrayList<>();
        for (int y = 62; y <= 69; y++) ground.addAll(floor(y));
        stays(ShiftRules.up(cube(0, 0.5), ground, PAD), "deep in blocks");
    }

    /** Hanging below its culling box, nothing in the way: up to the box bottom, however far. */
    @Test
    void upToTheBoxBottom() {
        moves(ShiftRules.up(cube(-0.8, 0.5), floor(60), PAD), Direction.UP, 0.3, "culling box");
        moves(ShiftRules.up(cube(-6, 0.5), floor(50), PAD), Direction.UP, 5.5, "culling box");
    }

    /** Both: in a block whose top (63) is under the box bottom (63.5): the box bottom wins. */
    @Test
    void upTakesTheHigherOfTheTwo() {
        moves(ShiftRules.up(cube(-1.2, 0.5), floor(62), PAD), Direction.UP, 0.7, "culling box");
    }

    /** Hanging under a floor one block thick with its entity on top: out on top of it, not up into it. */
    @Test
    void upFromUnderTheFloor() {
        moves(ShiftRules.up(cube(-2, 0.5), floor(63), PAD), Direction.UP, 2, "out of a block");
        moves(ShiftRules.up(cube(-1.2, 0.5), floor(63), PAD), Direction.UP, 1.2, "out of a block");
    }

    @Test
    void upNeverLowers() {
        stays(ShiftRules.up(cube(0.3, 0.5), floor(60), PAD), "isn't sunk");
        stays(ShiftRules.up(cube(0, 0.5), floor(63), PAD), "isn't sunk");
    }

    /** A block above in the way: it says so and goes nowhere, never through it. */
    @Test
    void upStopsForACeiling() {
        stays(ShiftRules.up(cube(-0.2, 0.9), floor(63, new Obstacle(Box.aabb(0, 64.8, 0, 1, 65, 1), false)), PAD), "in the way");
        // also when only a higher part of the model (a chair's back) would run into it
        Model chair = model(0, Box.aabb(-0.4, -0.2, -0.4, 0.4, 0.2, 0.4), Box.aabb(-0.4, 0.2, 0.3, 0.4, 0.75, 0.4));
        stays(ShiftRules.up(chair, floor(63, new Obstacle(Box.aabb(0, 64.8, 0, 1, 65, 1), false)), PAD), "in the way");
    }

    /** Sunk 0.2 into the floor and pushed into a wall by 0.1, or into a corner: out of the floor, not onto the wall. */
    @Test
    void upIgnoresWalls() {
        List<Obstacle> wall = floor(63, block(0.8, 64, 0), block(0.8, 65, 0));
        moves(ShiftRules.up(cube(-0.2, 0.5), wall, PAD), Direction.UP, 0.2, "a block");
        List<Obstacle> corner = floor(63, block(0.8, 64, -0.2), block(0.8, 65, -0.2), block(-0.2, 64, 0.75), block(-0.2, 65, 0.75));
        moves(ShiftRules.up(cube(-0.2, 0.5), corner, PAD), Direction.UP, 0.2, "a block");
        // and only in the wall: nothing to raise
        stays(ShiftRules.up(cube(0, 0.5), wall, PAD), "isn't sunk");
    }

    /** Sunk a little into a prop (a cushion in a seat): out of it. */
    @Test
    void upOutOfAProp() {
        moves(ShiftRules.up(cube(0.2, 0.2), floor(63, prop(0, 64, 0, 1, 64.35, 1)), PAD), Direction.UP, 0.15, "another prop");
    }

    /** A chair sunk into the floor under a table: out of the floor, not onto the table. */
    @Test
    void upIgnoresThePropItIsWithin() {
        Obstacle table = prop(-0.2, 64, -0.2, 1.2, 65, 1.2);
        moves(ShiftRules.up(cube(-0.2, 0.8), floor(63, table), PAD), Direction.UP, 0.2, "a block");
        stays(ShiftRules.up(cube(0, 0.8), floor(63, table), PAD), "isn't sunk");
        moves(ShiftRules.down(cube(0.1, 0.8), floor(63, table), PAD), Direction.DOWN, -0.1, "a block");
    }

    /** On tilted feet: a chair whose feet are flat on the floor has its lowest corners 0.03 in it, and stays there. */
    @Test
    void tiltedFeetStayOnTheFloor() {
        Box rel = Box.aabb(-0.4, -0.03, -0.4, 0.4, 0.8, 0.4);
        stays(ShiftRules.up(model(0.03, rel), floor(63), PAD), "isn't sunk");
        stays(ShiftRules.auto(model(0.03, rel), floor(63), PAD), "already rests on a block");
        moves(ShiftRules.up(model(0, rel), floor(63), PAD), Direction.UP, 0.03, "a block");
        // lowered from above, it goes down until the feet are flat
        Model above = model(0.03, Box.aabb(-0.4, 0.2, -0.4, 0.4, 0.8, 0.4));
        moves(ShiftRules.down(above, floor(63), PAD), Direction.DOWN, -0.23, "a block");
    }

    // no direction ---------------------------------------------------------------------------------------------------

    @Test
    void autoPicksUpOrDown() {
        moves(ShiftRules.auto(cube(-0.2, 0.5), floor(63), PAD), Direction.UP, 0.2, "a block");
        moves(ShiftRules.auto(cube(-0.8, 0.5), floor(60), PAD), Direction.UP, 0.3, "culling box");
        moves(ShiftRules.auto(cube(0.3, 0.5), floor(63), PAD), Direction.DOWN, -0.3, "a block");
        moves(ShiftRules.auto(cube(0.3, 0.5), floor(60), PAD), Direction.DOWN, -0.8, "culling box");
        stays(ShiftRules.auto(cube(0, 0.5), floor(63), PAD), "already rests");
    }

    /** In the ground but with a block above in the way: the reason why it can't go up, not a move down. */
    @Test
    void autoTellsWhyItCantGoUp() {
        stays(ShiftRules.auto(cube(-0.2, 0.9), floor(63, new Obstacle(Box.aabb(0, 64.8, 0, 1, 65, 1), false)), PAD), "in the way");
    }

    /** Whatever a direction did, doing it again (or asking for no direction) has nothing left to do. */
    @Test
    void shiftedOnceIsDone() {
        for (int floor : new int[] {60, 62, 63}) {
            for (double bottom = -1.2; bottom < 1; bottom += 0.13) {
                Move m = ShiftRules.auto(cube(bottom, 0.5), floor(floor), PAD);
                if (!m.moves()) continue;
                Move again = ShiftRules.auto(cube(bottom + m.dy(), 0.5), floor(floor), PAD);
                assertFalse(again.moves(), "floor " + floor + ", bottom " + bottom + ": " + m.dy() + " then " + again.dy());
                assertTrue(bottom + m.dy() >= -PAD - E, "never below the culling box");
            }
        }
    }

    // center ---------------------------------------------------------------------------------------------------------

    /** Sideways only: the middle of the model onto the entity, its height as it was. */
    @Test
    void centerMovesSidewaysOnly() {
        Model m = model(0, Box.aabb(0.1, -0.3, -0.9, 0.9, 0.2, -0.1), Box.aabb(0.3, 0.2, -0.6, 0.5, 1, -0.4));
        Move c = ShiftRules.center(m);
        assertEquals(Direction.CENTER, c.dir());
        assertEquals(-0.5, c.dx(), E);
        assertEquals(0, c.dy());
        assertEquals(0.5, c.dz(), E);
        stays(ShiftRules.center(cube(0.3, 0.5)), "already centred");
    }
}
