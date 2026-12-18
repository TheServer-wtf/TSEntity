package com.mikemik44.tsentity.shift;

import java.util.ArrayList;
import java.util.List;

import com.mikemik44.tsentity.solid.Box;
import com.mikemik44.tsentity.solid.Sweep;
import com.mikemik44.tsentity.solid.Sweep.Contact;
import com.mikemik44.tsentity.solid.Sweep.Iv;
import com.mikemik44.tsentity.solid.Sweep.Obstacle;
import com.mikemik44.tsentity.solid.Sweep.Rise;

/**
 * What each direction of /tsentity shift does: one method per direction and nothing about them anywhere else, so a rule
 * can be changed here alone (pure: no Bukkit, unit tested).
 * <p>
 * All of them move the MODEL and leave the entity where it is: the inverse of "look shift", which moves the entity and
 * leaves the model. "The box bottom" is the bottom of the culling box, {@code pad} (Culling.PAD, 0.5) under the entity.
 */
final class ShiftRules {

    private ShiftRules() {
    }

    enum Direction { UP, DOWN, CENTER }

    /**
     * The model to shift.
     *
     * @param corners the drawn model's corners as offsets from the entity (what the culling box is measured from)
     * @param boxes   its collision boxes in the world
     * @param sink    how far it may sink into what it stands on (tilted feet, {@code Shapes.feetSink}; 0 for most)
     */
    record Model(float[] corners, List<Box> boxes, double sink) {}

    /** The move to make, and how it ends ({@code why}); or no move, and why not. */
    record Move(Direction dir, double dx, double dy, double dz, String why) {

        boolean moves() {
            return dx != 0 || dy != 0 || dz != 0;
        }
    }

    /** Moves smaller than this (blocks) aren't worth making: nobody sees them. */
    static final double MIN_MOVE = 0.005;
    /**
     * The furthest a model is raised out of blocks (blocks, on top of any rise to its box bottom); deeper, and it was
     * probably put there on purpose.
     */
    static final double MAX_RISE = 4;
    /**
     * A model deeper than this (blocks) in another prop isn't sunk into it, only within its outline: a chair pushed under
     * a table, a lamp in a cabinet. That prop is ignored, or shifting the chair would put it on the table.
     */
    static final double MAX_IN_PROP = 0.5;

    /**
     * DOWN: the model floats too high. Lower it until its lowest point is on the box bottom, stopping early on a block or
     * another prop. Never raises.
     */
    static Move down(Model m, List<Obstacle> obs, double pad) {
        double toBox = toBoxBottom(m, pad);
        if (toBox > -MIN_MOVE) {
            return none(Direction.DOWN, toBox < MIN_MOVE ? "its lowest point is already at the bottom of its culling box"
                    : "its lowest point is already " + Sweep.fmt(toBox) + " below the bottom of its culling box (shift up raises it)");
        }
        List<Iv> ivs = sweep(m, obs, 0);
        Rise out = Sweep.rise(ivs, 0);
        if (out.dy() >= MIN_MOVE) {
            return none(Direction.DOWN, "it is already sunk " + Sweep.fmt(out.dy()) + " into " + Sweep.what(out.from()) + " (shift up raises it)");
        }
        Contact c = Sweep.under(ivs, out.dy());                // out.dy: a hair into the floor is resting on it
        double dy = c == null ? toBox : Math.max(toBox, c.dy());
        if (dy > -MIN_MOVE) return none(Direction.DOWN, "it already rests on " + Sweep.what(c.on()));
        return new Move(Direction.DOWN, 0, dy, 0, c != null && c.dy() >= toBox ? "onto " + Sweep.what(c.on())
                : "to the bottom of its culling box");
    }

    /**
     * UP: the model is in the ground or hangs below its culling box. Raise it until it is out of what it is sunk into and
     * its lowest point is not below the box bottom. Never lowers.
     */
    static Move up(Model m, List<Obstacle> obs, double pad) {
        double toBox = toBoxBottom(m, pad);
        Rise r = Sweep.rise(sweep(m, obs, toBox), toBox);
        if (r.dy() < MIN_MOVE) return none(Direction.UP, "it isn't sunk into anything and doesn't hang below its culling box");
        if (r.blocked() != null) {
            return none(Direction.UP, "it needs to go up " + Sweep.fmt(r.dy()) + ", but " + Sweep.what(r.blocked()) + " above is in the way");
        }
        if (r.dy() - Math.max(0, toBox) > MAX_RISE) {
            return none(Direction.UP, "it is more than " + Sweep.fmt(MAX_RISE) + " deep in blocks");
        }
        return new Move(Direction.UP, 0, r.dy(), 0, r.dy() > toBox + MIN_MOVE ? "out of " + Sweep.what(r.from())
                : "to the bottom of its culling box");
    }

    /** CENTER: the model's middle, seen from above, onto the entity. The height stays. */
    static Move center(Model m) {
        double x0 = Double.MAX_VALUE, z0 = Double.MAX_VALUE, x1 = -Double.MAX_VALUE, z1 = -Double.MAX_VALUE;
        for (int i = 0; i + 2 < m.corners.length; i += 3) {
            x0 = Math.min(x0, m.corners[i]);
            x1 = Math.max(x1, m.corners[i]);
            z0 = Math.min(z0, m.corners[i + 2]);
            z1 = Math.max(z1, m.corners[i + 2]);
        }
        double cx = (x0 + x1) / 2, cz = (z0 + z1) / 2;
        if (Math.hypot(cx, cz) < MIN_MOVE) return none(Direction.CENTER, "the model is already centred on its entity");
        return new Move(Direction.CENTER, -cx, 0, -cz, "onto its entity");
    }

    /**
     * No direction given: up when the model is in the ground or hangs below its culling box (also when it can't get out,
     * so the reason is told), else down.
     */
    static Move auto(Model m, List<Obstacle> obs, double pad) {
        boolean needsUp = toBoxBottom(m, pad) >= MIN_MOVE || Sweep.rise(sweep(m, obs, 0), 0).dy() >= MIN_MOVE;
        return needsUp ? up(m, obs, pad) : down(m, obs, pad);
    }

    /** The move that puts the model's lowest point on the box bottom (negative: down). */
    static double toBoxBottom(Model m, double pad) {
        return -pad - Sweep.lowest(m.corners);
    }

    /**
     * What the model can meet going straight up or down, without the walls it is pushed into ({@link Sweep#offWalls}) and
     * the props it is merely within ({@link #MAX_IN_PROP}, counted from where the blocks alone and {@code atLeast} would
     * put it).
     */
    private static List<Iv> sweep(Model m, List<Obstacle> obs, double atLeast) {
        List<Obstacle> blocks = new ArrayList<>(), all = new ArrayList<>();
        for (Obstacle o : obs) if (!o.prop()) blocks.add(o);
        List<Box> body = Sweep.offWalls(m.boxes, m.sink, blocks, atLeast);
        double d = Sweep.rise(Sweep.intervals(body, m.sink, blocks), atLeast).dy();
        for (Obstacle o : obs) {
            boolean within = false;
            if (o.prop()) for (Iv iv : Sweep.intervals(body, m.sink, List.of(o))) within |= iv.at(d) && iv.hi() - d > MAX_IN_PROP;
            if (!within) all.add(o);
        }
        return Sweep.intervals(Sweep.offWalls(m.boxes, m.sink, all, atLeast), m.sink, all);
    }

    private static Move none(Direction d, String why) {
        return new Move(d, 0, 0, 0, why);
    }
}
