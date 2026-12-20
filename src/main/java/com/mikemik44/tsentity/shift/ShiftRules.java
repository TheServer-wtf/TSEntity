package com.mikemik44.tsentity.shift;

import com.mikemik44.tsentity.solid.Sweep;

/**
 * What each direction of /tsentity shift does: one method per direction and nothing about them anywhere else, so a rule
 * can be changed here alone (pure: no Bukkit, unit tested).
 * <p>
 * All of them change where the model is drawn FROM ITS ENTITY. {@link Shift} then moves the entity the other way by as
 * much, so the model ends up exactly where it was in the world. The goal is always the same: the model's lowest point on
 * "the box bottom", the bottom of the culling box, {@code pad} (Culling.PAD, 0.5) under the entity and no lower. What is
 * around the display doesn't matter, because nothing visible moves.
 */
final class ShiftRules {

    private ShiftRules() {
    }

    enum Direction { UP, DOWN, CENTER }

    /** How the model moves from its entity (the entity moves by the opposite); or no move, and why not. */
    record Move(Direction dir, double dx, double dy, double dz, String why) {

        boolean moves() {
            return dx != 0 || dy != 0 || dz != 0;
        }
    }

    /** Moves smaller than this (blocks) aren't worth making: nobody sees them. */
    static final double MIN_MOVE = 0.005;

    /**
     * UP: the model is too far beneath its entity, so part of it hangs below the culling box. The model goes up to the box
     * bottom, the entity down.
     *
     * @param corners the drawn model's corners as offsets from the entity (what the culling box is measured from)
     */
    static Move up(float[] corners, double pad) {
        double dy = toBoxBottom(corners, pad);
        if (dy < MIN_MOVE) {
            return none(Direction.UP, "no part of it is below its culling box" + (dy > -MIN_MOVE ? ""
                    : " (it is " + Sweep.fmt(-dy) + " above the bottom: shift down fixes that)"));
        }
        return new Move(Direction.UP, 0, dy, 0, "its lowest point is now at the bottom of its culling box");
    }

    /** DOWN: the inverse. The model is too far above its entity: the model goes down to the box bottom, the entity up. */
    static Move down(float[] corners, double pad) {
        double dy = toBoxBottom(corners, pad);
        if (dy > -MIN_MOVE) {
            return none(Direction.DOWN, dy < MIN_MOVE ? "its lowest point is already at the bottom of its culling box"
                    : "it isn't above the bottom of its culling box, it hangs " + Sweep.fmt(dy) + " below (shift up fixes that)");
        }
        return new Move(Direction.DOWN, 0, dy, 0, "its lowest point is now at the bottom of its culling box");
    }

    /** CENTER: the model's middle, seen from above, onto the entity. The height stays. */
    static Move center(float[] corners) {
        double x0 = Double.MAX_VALUE, z0 = Double.MAX_VALUE, x1 = -Double.MAX_VALUE, z1 = -Double.MAX_VALUE;
        for (int i = 0; i + 2 < corners.length; i += 3) {
            x0 = Math.min(x0, corners[i]);
            x1 = Math.max(x1, corners[i]);
            z0 = Math.min(z0, corners[i + 2]);
            z1 = Math.max(z1, corners[i + 2]);
        }
        double cx = (x0 + x1) / 2, cz = (z0 + z1) / 2;
        if (Math.hypot(cx, cz) < MIN_MOVE) return none(Direction.CENTER, "its entity is already under the model's middle");
        return new Move(Direction.CENTER, -cx, 0, -cz, "its entity is now under the model's middle");
    }

    /** No direction given: up when part of the model hangs below its culling box, else down. */
    static Move auto(float[] corners, double pad) {
        return toBoxBottom(corners, pad) >= MIN_MOVE ? up(corners, pad) : down(corners, pad);
    }

    /** The move that puts the model's lowest point on the box bottom (negative: down). */
    static double toBoxBottom(float[] corners, double pad) {
        return -pad - Sweep.lowest(corners);
    }

    private static Move none(Direction d, String why) {
        return new Move(d, 0, 0, 0, why);
    }
}
