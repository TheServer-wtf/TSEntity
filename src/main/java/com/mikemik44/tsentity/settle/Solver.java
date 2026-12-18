package com.mikemik44.tsentity.settle;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * The settle solve (pure: no Bukkit, so it runs off the main thread and is unit tested). One call works out where one
 * prop (a display and everything riding it) comes to rest; nothing ticks and nothing is simulated over time.
 *
 * <h2>The two modes</h2>
 * Both are decided in one place, {@link #solve}; everything else is shared.
 * <ul>
 *   <li><b>plain</b> ({@code /tsentity settle}): the model moves straight down to the bottom of its culling box, or
 *       less if a block or another prop is in the way (it stops on that and never goes through it). A model that
 *       already hangs below its culling box moves up to its bottom; one sunk into what is under it moves up out of it.
 *       Only the transformation's translation changes: the entity never moves, so its light and its block cell stay
 *       exactly as they were, and the model keeps its turn.</li>
 *   <li><b>withphysics</b> ({@code /tsentity settle withphysics}): the pose it would really come to rest in. It drops
 *       onto what is under it (up to max-drop), then turns to lie on it: a book on a sloped prop, a plank across two
 *       steps. The entity follows the model down where it can stay in its own block cell, so the culling box moves with
 *       the model; it never moves into another block cell (its light would change).</li>
 * </ul>
 * In both, the hard rule: no part of a settled model is below its culling box, whose bottom is {@code pad} (the
 * client's padding, Culling.PAD = 0.5) under the entity's position.
 *
 * <h2>Shared checks</h2>
 * A prop that touches a wall or a ceiling and has nothing just under it ({@link #SNAP}) looks mounted (a wall lamp, a
 * shelf, a picture) and is left alone, as is one sunk deeper than max-lift into something (a model pushed into a wall
 * or floor on purpose).
 */
public final class Solver {

    private Solver() {
    }

    /** The two modes (see the class comment). */
    public enum Mode {
        PLAIN("plain"), PHYSICS("withphysics");

        public final String word;

        Mode(String word) {
            this.word = word;
        }
    }

    /**
     * The limits: how far a model may drop and rise, how far it may turn (degrees), and the culling box's padding
     * below the entity (its bottom is the entity's y minus this).
     */
    public record Settings(double maxDrop, double maxLift, double maxTilt, double pad) {}

    /** Something a prop can rest on: a block's collision box, or another prop's box. */
    public record Obstacle(Box box, boolean prop) {}

    /** Overlaps up to this deep (blocks) count as touching. */
    static final double TOL = 1e-4;
    /** How close (blocks) a wall or ceiling must be to count as touched. */
    static final double GAP = 1 / 32.0;
    /** A prop with something this close under it (blocks) is a floor prop even if it touches a wall. */
    static final double SNAP = 0.25;
    /** Moves smaller than this (blocks) mean the prop already rests. */
    static final double MIN_MOVE = 1e-3;
    /** Slopes flatter than this (degrees) count as level. */
    static final double MIN_TILT = 0.5;
    /** Corners this close (blocks) above a prop's lowest point are its base (its feet, its bottom face). */
    static final double BASE_BAND = 1 / 16.0;
    /** The most support points the slope fit looks at (it tries every three of them). */
    static final int MAX_POINTS = 48;
    /**
     * A prop pressed into the side of a block or prop by up to this much (blocks) only touches it, at every height:
     * builders push props a pixel into walls. Deeper counts as being sunk in it.
     */
    static final double SIDE = 1 / 16.0;
    /** After turning, how far it may still drop onto what it rests on. */
    static final double CORRECT = 0.25;
    /** The turn is checked every this many degrees for passing through something deeper than PATH_DEPTH. */
    static final double PATH_STEP = 5, PATH_DEPTH = 0.1;
    /** How close to the top of its block cell an entity may be moved. */
    static final double CELL_EPS = 1e-4;
    /** The culling box rule's slack (blocks): model corners are floats, so exactly on the box bottom may read 1e-6 under. */
    static final double RULE_EPS = 1e-4;
    private static final double EPS = 1e-7;

    // inputs ---------------------------------------------------------------------------------------------------------

    /**
     * One display of a prop, as gathered on the main thread. {@code boxes} are its collision boxes in the world;
     * {@code corners} its drawn model's corners as offsets from the entity (the corners the culling fit measures, x y z
     * triples), for the culling box rule. {@code transformation}: translation (3), left rotation (4), scale (3), right
     * rotation (4). {@code fixed}: billboard FIXED (the model keeps its turn); {@code vertical}: billboard VERTICAL
     * (turns about the vertical only, so a straight up or down move can still be made by its translation).
     */
    public static final class Member {
        public final UUID id;
        public final double x, y, z;
        public final float yaw, pitch;
        public final boolean fixed, vertical, draws;
        public final float[] transformation;
        public final List<Box> boxes;
        public final float[] corners;

        public Member(UUID id, double x, double y, double z, float yaw, float pitch, boolean fixed, boolean vertical,
                      boolean draws, float[] transformation, List<Box> boxes, float[] corners) {
            this.id = id;
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
            this.fixed = fixed;
            this.vertical = vertical;
            this.draws = draws;
            this.transformation = transformation;
            this.boxes = boxes;
            this.corners = corners;
        }
    }

    /** A prop: the display at the base of a stack (first) and everything riding it, moved as one. */
    public static final class Body {
        public final List<Member> members;
        public final String name;

        public Body(List<Member> members, String name) {
            this.members = members;
            this.name = name;
        }

        public List<Box> boxes() {
            List<Box> out = new ArrayList<>();
            for (Member m : members) out.addAll(m.boxes);
            return out;
        }
    }

    // output ---------------------------------------------------------------------------------------------------------

    public enum Status { MOVE, RESTING, SKIP }

    /**
     * What settle does to one prop. For MOVE: the model's motion, how far the entity moves up (negative: down; always
     * 0 in plain mode), how far its lowest point moves (negative: down), the turn in degrees, what it ends up on, the new
     * transformation of each member (null: unchanged), how far each member's model moves at most, and its boxes after.
     * {@code note}: a remark for the listing (e.g. why it wasn't turned). For SKIP: {@code note} says why.
     */
    public record Plan(Status status, String note, Rigid motion, double entityDy, double drop, double tilt, String restsOn,
                       List<float[]> transformations, double[] moved, List<Box> after) {

        static Plan skip(String why) {
            return new Plan(Status.SKIP, why, Rigid.NONE, 0, 0, 0, null, List.of(), new double[0], List.of());
        }

        static Plan resting() {
            return new Plan(Status.RESTING, null, Rigid.NONE, 0, 0, 0, null, List.of(), new double[0], List.of());
        }
    }

    // the solve ------------------------------------------------------------------------------------------------------

    /**
     * Where this prop comes to rest among these obstacles. THE MODE SPLIT is here, and only here: the shared checks
     * first, then plain or withphysics.
     */
    public static Plan solve(Body b, List<Obstacle> obs, Settings s, Mode mode) {
        List<Box> body = b.boxes();
        if (body.isEmpty()) return Plan.skip("nothing solid to settle");
        List<Iv> ivs = intervals(body, obs);
        String mounted = mounted(body, obs, ivs, s);
        if (mounted != null) return Plan.skip(mounted);
        return switch (mode) {
            // plain: straight down (or up) by the translation only, never below the culling box, entity untouched
            case PLAIN -> plain(b, body, ivs, s);
            // withphysics: drop, then turn onto the slope; the entity may follow within its block cell
            case PHYSICS -> physics(b, body, obs, ivs, s);
        };
    }

    /** Plain mode (see the class comment). */
    static Plan plain(Body b, List<Box> body, List<Iv> ivs, Settings s) {
        // the culling box rule with the entity where it is: every model's lowest point stays at or above y - pad
        double floor = Double.NEGATIVE_INFINITY;
        for (Member m : b.members) {
            if (m.corners.length > 0) floor = Math.max(floor, -s.pad() - lowestLocal(m.corners));
        }
        if (floor == Double.NEGATIVE_INFINITY) return Plan.skip("its model's shape isn't known");
        Vert v = vertical(ivs, floor, s.maxDrop(), s.maxLift());
        if (v.fail != null) return Plan.skip(v.fail);
        String on = v.supported ? "onto " + what(v.on) : "to its culling box bottom";
        return finish(b, body, Rigid.translation(0, v.dy, 0), 0, 0, on, null, s, Mode.PLAIN);
    }

    /** Withphysics mode (see the class comment). */
    static Plan physics(Body b, List<Box> body, List<Obstacle> obs, List<Iv> ivs, Settings s) {
        Vert v = vertical(ivs, Double.NEGATIVE_INFINITY, s.maxDrop(), s.maxLift());
        if (v.fail != null) return Plan.skip(v.fail);
        if (!v.supported) return Plan.skip("nothing under it within max-drop " + fmt(s.maxDrop()));
        Rigid motion = Rigid.translation(0, v.dy, 0);
        String on = "onto " + what(v.on), note = null;
        double tilt = 0;
        boolean billboard = false;
        for (Member m : b.members) billboard |= m.draws && !m.fixed;
        if (billboard) {
            note = "not turned: a part of it turns to face the viewer (billboard)";
        } else {
            List<Box> dropped = moved(body, motion);
            Tilted t = tilt(dropped, obs, s);
            if (t.fail != null) return Plan.skip(t.fail);
            if (t.motion != null) {
                motion = t.motion.afterUp(v.dy);
                tilt = t.degrees;
                on = t.on;
            }
        }
        Ent e = entity(b, motion, s);
        if (e.fail != null) return Plan.skip(e.fail);
        return finish(b, body, motion, e.dy, tilt, on, note, s, Mode.PHYSICS);
    }

    /**
     * Settle a run of props, lowest first, so what rests on another prop settles after it and lands where that one
     * ended up: every prop that moves has its boxes replaced in {@code props} before the next is solved.
     *
     * @param bodies  the props to settle
     * @param statics per prop: the block boxes around it
     * @param near    per prop: the ids of the displays around it that it can rest on (keys of props)
     * @param props   every display's current boxes, by id (updated as props move)
     */
    public static List<Plan> solveAll(List<Body> bodies, List<List<Obstacle>> statics, List<List<UUID>> near,
                                      Map<UUID, List<Box>> props, Settings s, Mode mode) {
        Integer[] order = new Integer[bodies.size()];
        double[] low = new double[bodies.size()];
        for (int i = 0; i < order.length; i++) {
            order[i] = i;
            low[i] = Double.MAX_VALUE;
            for (Box x : bodies.get(i).boxes()) low[i] = Math.min(low[i], x.minY());
        }
        java.util.Arrays.sort(order, Comparator.comparingDouble(i -> low[i]));
        Plan[] plans = new Plan[bodies.size()];
        for (int i : order) {
            Body b = bodies.get(i);
            List<Obstacle> obs = new ArrayList<>(statics.get(i));
            for (UUID id : near.get(i)) {
                List<Box> bs = props.get(id);
                if (bs != null) for (Box x : bs) obs.add(new Obstacle(x, true));
            }
            Plan p = solve(b, obs, s, mode);
            plans[i] = p;
            if (p.status() == Status.MOVE) {
                for (Member m : b.members) props.computeIfPresent(m.id, (k, bs) -> moved(bs, p.motion()));
            }
        }
        return List.of(plans);
    }

    // shared pieces --------------------------------------------------------------------------------------------------

    /** One body box against one obstacle: the open interval of heights (dy) at which they overlap. */
    record Iv(double lo, double hi, Obstacle o) {}

    /**
     * Every body box against every obstacle it could meet moving straight up or down. One it is only pressed into
     * sideways (by at most {@link #SIDE}, see {@link #pressed}) is beside it, not in its way.
     */
    static List<Iv> intervals(List<Box> body, List<Obstacle> obs) {
        List<Iv> out = new ArrayList<>();
        for (Box b : body) {
            double[] bb = b.bounds();
            for (Obstacle o : obs) {
                double[] ob = o.box().bounds();
                // apart on x or z: no height brings them together
                if (ob[0] >= bb[3] || ob[3] <= bb[0] || ob[2] >= bb[5] || ob[5] <= bb[2]) continue;
                // exact contact (no tolerance): it comes to rest touching, not a hair into, what it lands on
                double[] iv = Box.interval(b, o.box(), 0);
                if (iv != null && !pressed(b, o.box())) out.add(new Iv(iv[0], iv[1], o));
            }
        }
        return out;
    }

    /** True if the body box is pressed into the side of the obstacle by a little (at most SIDE) at every height. */
    static boolean pressed(Box b, Box o) {
        double side = Box.sideDepth(b, o);
        return side > 0 && side <= SIDE;
    }

    /**
     * The result of moving straight up or down: the move (dy), whether it ends resting on something (and what), or why
     * it can't.
     */
    record Vert(double dy, boolean supported, Obstacle on, String fail) {}

    /**
     * Move a body straight up or down to rest (pure interval maths over {@link #intervals}):
     * <ol>
     *   <li>if it overlaps something now (sunk in), up until it no longer does (at most {@code maxUp});</li>
     *   <li>then down to the first thing under it ({@code down}), but not below {@code floor} (plain mode: its culling
     *       box bottom); if {@code floor} is above where it is (a model below its culling box), up to it, provided
     *       nothing is in the way;</li>
     *   <li>never more than {@code maxDown} down.</li>
     * </ol>
     * The vertical move is swept, so it never passes through anything.
     */
    static Vert vertical(List<Iv> ivs, double floor, double maxDown, double maxUp) {
        double d = 0;
        Obstacle sunkIn = null;
        for (boolean again = true; again; ) {
            again = false;
            for (Iv iv : ivs) {
                if (iv.lo < d - EPS && d < iv.hi - EPS) {
                    d = iv.hi;
                    sunkIn = iv.o;
                    again = true;
                }
            }
        }
        if (d > maxUp + EPS) {
            return new Vert(0, false, null, "sunk " + fmt(d) + " into " + what(sunkIn) + ", more than max-lift " + fmt(maxUp));
        }
        double down = Double.NEGATIVE_INFINITY;
        Obstacle on = null;
        for (Iv iv : ivs) {
            if (iv.hi <= d + EPS && iv.hi > down) {
                down = iv.hi;
                on = iv.o;
            }
        }
        double rest = Math.max(down, floor);
        if (rest > d + EPS) {
            if (rest > maxUp + EPS) {
                return new Vert(0, false, null, "hangs " + fmt(rest) + " below its culling box, more than max-lift " + fmt(maxUp));
            }
            for (Iv iv : ivs) {
                if (iv.lo < rest - EPS && iv.hi > d + EPS) {
                    return new Vert(0, false, null, "can't rise to its culling box bottom: " + what(iv.o) + " is in the way");
                }
            }
        }
        if (rest < -maxDown - EPS) {
            return new Vert(0, false, null, rest == Double.NEGATIVE_INFINITY ? "nothing under it within max-drop " + fmt(maxDown)
                    : "would drop " + fmt(-rest) + ", more than max-drop " + fmt(maxDown));
        }
        boolean supported = down > Double.NEGATIVE_INFINITY && rest <= down + EPS;
        return new Vert(rest, supported, supported ? on : null, null);
    }

    /**
     * Null, or why the prop looks mounted: it touches a wall (a block or prop beside it) or a ceiling (a block above
     * it), within {@link #GAP}, and nothing is within {@link #SNAP} under it (nor is it sunk into something it could
     * be lifted out of). A prop resting on top of it doesn't count: that's a table with things on it. Being sunk too
     * deep is the vertical solve's to say.
     */
    static String mounted(List<Box> body, List<Obstacle> obs, List<Iv> ivs, Settings s) {
        boolean touches = false;
        for (Box b : body) {
            Box g = b.grown(GAP);
            double[] gb = g.bounds();
            for (Obstacle o : obs) {
                double[] ob = o.box().bounds();
                if (ob[0] >= gb[3] || ob[3] <= gb[0] || ob[1] >= gb[4] || ob[4] <= gb[1] || ob[2] >= gb[5] || ob[5] <= gb[2]) continue;
                if (Box.depth(g, o.box()) <= 0) continue;
                double[] iv = Box.interval(b, o.box(), TOL);
                // beside it (no height overlaps, or pressed a little into its side), or a block above it (a ceiling; a
                // prop above is one resting on it, as things on a table)
                if (iv == null || pressed(b, o.box()) || (iv[0] >= -TOL && !o.prop())) {
                    touches = true;
                    break;
                }
            }
            if (touches) break;
        }
        if (!touches) return null;
        for (Iv iv : ivs) {
            if (iv.lo < -TOL && iv.hi >= -SNAP && iv.hi <= s.maxLift() + EPS) return null;   // a floor prop by a wall
        }
        return "touches a wall or ceiling with nothing just under it (looks mounted)";
    }

    /** What settle does once the motion is known: the new transformations, the checks on the result. */
    static Plan finish(Body b, List<Box> body, Rigid w, double e, double tilt, String on, String note, Settings s, Mode mode) {
        List<float[]> ts = new ArrayList<>();
        double[] moved = new double[b.members.size()];
        double most = 0;
        // a member that turns to face the viewer (billboard) can't be rebased: the entity's move must carry the whole
        // motion, or, for one that turns about the vertical only, a straight up or down move can go in its translation
        boolean straight = w.noTurn() && Math.abs(w.move().x) < 1e-9 && Math.abs(w.move().z) < 1e-9;
        boolean follows = straight && Math.abs(w.move().y - e) < 1e-9;
        for (int i = 0; i < b.members.size(); i++) {
            Member m = b.members.get(i);
            moved[i] = displacement(m, w);
            most = Math.max(most, moved[i]);
            if (!m.draws) {
                ts.add(null);
                continue;
            }
            if (!m.fixed) {
                if (follows || moved[i] < MIN_MOVE) {
                    ts.add(null);
                } else if (straight && m.vertical) {
                    float[] t = m.transformation.clone();
                    t[1] += (float) (w.move().y - e);
                    ts.add(t);
                } else {
                    return Plan.skip("a part of it turns to face the viewer (billboard), so only an entity move can move it"
                            + (mode == Mode.PLAIN ? "; plain settle never moves the entity" : ""));
                }
                continue;
            }
            ts.add(rebase(m, w, e));
        }
        if (most < MIN_MOVE && Math.abs(e) < MIN_MOVE && w.degrees() < MIN_TILT / 10) return Plan.resting();
        // the hard rule, checked on the result: no model below its (possibly moved) culling box
        for (Member m : b.members) {
            if (m.corners.length == 0) continue;
            double lowest = lowestAfter(m, w);
            if (lowest < m.y + e - s.pad() - RULE_EPS) {
                return Plan.skip("its model would end up " + fmt(m.y + e - s.pad() - lowest) + " below its culling box");
            }
        }
        List<Box> after = moved(body, w);
        double before = Double.MAX_VALUE, now = Double.MAX_VALUE;
        for (Box x : body) before = Math.min(before, x.minY());
        for (Box x : after) now = Math.min(now, x.minY());
        return new Plan(Status.MOVE, note, w, e, now - before, tilt, on, ts, moved, after);
    }

    // withphysics: the turn ------------------------------------------------------------------------------------------

    /** The turn found by {@link #tilt}: null motion when it stays level; fail when the prop can't settle. */
    record Tilted(Rigid motion, double degrees, String on, String fail) {}

    /**
     * Turn a body that already rests (after its drop) to lie on what is under it.
     * <p>
     * <b>The support points.</b> The body's base is its corners within {@link #BASE_BAND} of its lowest point (a flat
     * bottom face, or the feet of its legs). Looking down from each base face, every obstacle's upward faces are cut to
     * the face's outline (both as polygons seen from above, Sutherland-Hodgman clipping); the corners of what is left,
     * at the obstacle's height there, are the support points. For flat-topped supports (blocks, props' boxes) these
     * points are exact: a support surface made of flat pieces is highest at a corner of one of them.
     * <p>
     * <b>The plane it lies on.</b> A rigid flat base comes to rest on the upper convex hull of the support points, on
     * the facet straight under its centre of mass (it tips towards its centre until it touches a second and third
     * point). {@link #plane} finds that facet. No facet under the centre means the centre is outside every support
     * (it would tip off an edge): left alone. A steeper facet than max-tilt: left alone.
     * <p>
     * <b>The turn.</b> The body turns by the smallest rotation that takes straight up to the facet's normal, about the
     * point it already rests on (the facet's highest corner), which stays put. Turning moves the base's outline and the
     * centre a little, so the facet is looked for again from the turned pose (three rounds settle it to well under a
     * pixel). Last, a small straight drop or lift makes it touch exactly, and the turn is checked every
     * {@link #PATH_STEP} degrees for passing through anything.
     */
    static Tilted tilt(List<Box> dropped, List<Obstacle> obs, Settings s) {
        double minY = Double.MAX_VALUE;
        for (Box b : dropped) minY = Math.min(minY, b.minY());
        // the base: per box, its corners in the base band
        List<double[][]> baseCorners = new ArrayList<>();
        for (Box b : dropped) {
            List<double[]> low = new ArrayList<>();
            for (double[] c : b.corners()) if (c[1] <= minY + BASE_BAND) low.add(c);
            if (!low.isEmpty()) baseCorners.add(low.toArray(new double[0][]));
        }
        List<Obstacle> under = new ArrayList<>();
        for (Obstacle o : obs) {
            double[] ob = o.box().bounds();
            if (ob[4] >= minY - s.maxDrop() - EPS && ob[1] <= minY + 0.01) under.add(o);
        }
        Rigid w = Rigid.NONE;
        double[] pivot = null;
        double degrees = 0;
        Facet f = null;
        for (int round = 0; round < 3; round++) {
            List<double[]> pts = supports(baseCorners, w, under, minY - s.maxDrop() - EPS, minY + 0.01);
            if (pts.isEmpty()) return new Tilted(null, 0, null, null);
            double[] q = centre(moved(dropped, w));
            f = plane(pts, q[0], q[2]);
            if (f == null) return new Tilted(null, 0, null, "would tip over: its centre isn't over what holds it");
            double slope = Math.hypot(f.a, f.b);
            degrees = Math.toDegrees(Math.atan(slope));
            if (round == 0) {
                if (degrees < MIN_TILT) return new Tilted(null, 0, null, null);
                // it turns about the point it rests on: the facet's highest corner, at the base's height
                double[] top = f.top;
                pivot = new double[] {top[0], minY, top[1]};
            }
            if (degrees > s.maxTilt() + EPS) {
                return new Tilted(null, 0, null, String.format(Locale.ROOT, "would tilt %.1f°, more than max-tilt %s°",
                        degrees, fmt(s.maxTilt())));
            }
            // the turn taking straight up to the facet's normal, about the pivot, then up or down onto the facet
            double nx = -f.a, ny = 1, nz = -f.b, nl = Math.sqrt(nx * nx + ny * ny + nz * nz);
            nx /= nl; ny /= nl; nz /= nl;
            Quaterniond rot = new Quaterniond();
            double ax = nz, az = -nx, al = Math.hypot(ax, az);
            if (al > 1e-12) rot.fromAxisAngleRad(ax / al, 0, az / al, Math.acos(Math.min(1, ny)));
            double onFacet = f.a * pivot[0] + f.b * pivot[2] + f.c;
            w = new Rigid(rot, new Vector3d(pivot[0], pivot[1], pivot[2]), new Vector3d(0, onFacet - pivot[1], 0));
        }
        // touch exactly: lift out of a small overlap, or drop the last bit onto what it rests on
        List<Box> turned = moved(dropped, w);
        Vert v = vertical(intervals(turned, obs), Double.NEGATIVE_INFINITY, CORRECT, s.maxLift());
        if (v.fail != null && v.fail.startsWith("sunk")) {
            return new Tilted(null, 0, null, "turning it onto the slope would push it into something");
        }
        if (v.fail != null || !v.supported) {
            return new Tilted(null, 0, null, "couldn't work out how it lies on the slope (nothing under it once turned)");
        }
        w = w.thenUp(v.dy);
        // the turn's path: from level to turned, never through anything
        int steps = (int) Math.ceil(degrees / PATH_STEP);
        for (int k = 1; k < steps; k++) {
            double t = k / (double) steps;
            Rigid part = new Rigid(new Quaterniond().slerp(w.rot(), t), w.pivot(), new Vector3d(w.move()).mul(t));
            for (Box b : moved(dropped, part)) {
                for (Obstacle o : obs) {
                    if (Box.depth(b, o.box()) > PATH_DEPTH) {
                        return new Tilted(null, 0, null, "turning onto the slope would pass through " + what(o));
                    }
                }
            }
        }
        return new Tilted(w, degrees, String.format(Locale.ROOT, "onto %s, turned %.1f° to lie on %s", f.prop
                ? "a prop" : "blocks", degrees, f.prop ? "it" : "them"), null);
    }

    /**
     * The support points under a body's base (see {@link #tilt}): for each base box's corners (moved by w, seen from
     * above as their outline), every obstacle's upward faces clipped to it; the corners left, with the obstacle's
     * height there, as {x, z, height, prop (1 or 0)}. Only heights within lo..hi count. Points at the same spot keep the
     * highest.
     */
    static List<double[]> supports(List<double[][]> baseCorners, Rigid w, List<Obstacle> under, double lo, double hi) {
        Map<Long, double[]> byXz = new HashMap<>();
        for (double[][] cs : baseCorners) {
            List<double[]> pts = new ArrayList<>();
            for (double[] c : cs) {
                Vector3d v = w.apply(new Vector3d(c[0], c[1], c[2]));
                pts.add(new double[] {v.x, v.z});
            }
            List<double[]> outline = Hull2.hull(pts);
            double[] ob = Hull2.bounds(outline);
            for (Obstacle o : under) {
                double[] bb = o.box().bounds();
                if (bb[0] > ob[2] + EPS || bb[3] < ob[0] - EPS || bb[2] > ob[3] + EPS || bb[5] < ob[1] - EPS) continue;
                for (double[][] face : upFaces(o.box())) {
                    List<double[]> clipped = Hull2.clip(faceXz(face), outline);
                    for (double[] p : clipped) {
                        double h = heightOn(face, p[0], p[1]);
                        if (Double.isNaN(h) || h < lo || h > hi) continue;
                        long key = (Math.round(p[0] * 1e5) * 31_000_003L) ^ Math.round(p[1] * 1e5);
                        double[] had = byXz.get(key);
                        if (had == null || had[2] < h) byXz.put(key, new double[] {p[0], p[1], h, o.prop() ? 1 : 0});
                    }
                }
            }
        }
        List<double[]> out = new ArrayList<>(byXz.values());
        if (out.size() > MAX_POINTS) {
            // keep the highest: the facet under the centre is made of high points
            out.sort((p, q) -> Double.compare(q[2], p[2]));
            out = new ArrayList<>(out.subList(0, MAX_POINTS));
        }
        return out;
    }

    /**
     * A box's upward faces (outward normal pointing up): each as {centre, outward unit normal, corner 1..4} rows.
     * An axis-aligned box has one (its top); a turned one up to three.
     */
    static List<double[][]> upFaces(Box b) {
        List<double[][]> out = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            double[] ai = b.half(i), aj = b.half((i + 1) % 3), ak = b.half((i + 2) % 3), n = b.normal(i);
            double side = Box.dot(ai, n) >= 0 ? 1 : -1;        // the face at +ai has outward normal side*n
            for (int sgn = -1; sgn <= 1; sgn += 2) {
                double ny = sgn * side * n[1];
                if (ny <= 1e-3) continue;
                double[] c = {b.cx + sgn * ai[0], b.cy + sgn * ai[1], b.cz + sgn * ai[2]};
                double[] nn = {sgn * side * n[0], ny, sgn * side * n[2]};
                double[][] face = new double[6][];
                face[0] = c;
                face[1] = nn;
                int k = 2;
                for (double[] s2 : new double[][] {{1, 1}, {1, -1}, {-1, -1}, {-1, 1}}) {
                    face[k++] = new double[] {c[0] + s2[0] * aj[0] + s2[1] * ak[0], c[1] + s2[0] * aj[1] + s2[1] * ak[1],
                            c[2] + s2[0] * aj[2] + s2[1] * ak[2]};
                }
                out.add(face);
            }
        }
        return out;
    }

    private static List<double[]> faceXz(double[][] face) {
        List<double[]> out = new ArrayList<>(4);
        for (int k = 2; k < 6; k++) out.add(new double[] {face[k][0], face[k][2]});
        return out;
    }

    /** The height of a face's plane over (x, z). */
    static double heightOn(double[][] face, double x, double z) {
        double[] c = face[0], n = face[1];
        return c[1] - (n[0] * (x - c[0]) + n[2] * (z - c[2])) / n[1];
    }

    /**
     * The facet of the upper convex hull of the points {x, z, height, prop} over (qx, qz): the plane height = a*x + b*z
     * + c through up to three points whose outline (seen from above) holds q, with every point on or under it. Of
     * several (q on a shared edge or corner) the flattest. Null when q is outside the points' outline. {@code top}: the
     * facet's highest point {x, z}.
     */
    record Facet(double a, double b, double c, double[] top, boolean prop) {}

    static Facet plane(List<double[]> pts, double qx, double qz) {
        int n = pts.size();
        Facet best = null;
        double bestSlope = Double.MAX_VALUE;
        // one point right under q
        for (double[] p : pts) {
            if (Math.hypot(p[0] - qx, p[1] - qz) < 1e-6) {
                Facet f = check(pts, 0, 0, p[2], p);
                if (f != null && 0 < bestSlope) { best = f; bestSlope = 0; }
            }
        }
        // two points with q on the segment between them (seen from above)
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                double[] p = pts.get(i), r = pts.get(j);
                double dx = r[0] - p[0], dz = r[1] - p[1], l2 = dx * dx + dz * dz;
                if (l2 < 1e-12) continue;
                double t = ((qx - p[0]) * dx + (qz - p[1]) * dz) / l2;
                if (t < -1e-9 || t > 1 + 1e-9) continue;
                if (Math.abs((qx - p[0]) * dz - (qz - p[1]) * dx) / Math.sqrt(l2) > 1e-6) continue;
                // sloping along the segment only
                double s = (r[2] - p[2]) / l2;
                double a = s * dx, b = s * dz, c = p[2] - a * p[0] - b * p[1];
                double slope = Math.hypot(a, b);
                if (slope >= bestSlope) continue;
                Facet f = check(pts, a, b, c, p[2] >= r[2] ? p : r);
                if (f != null) { best = f; bestSlope = slope; }
            }
        }
        // three points whose triangle holds q
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                for (int k = j + 1; k < n; k++) {
                    double[] p = pts.get(i), r = pts.get(j), u = pts.get(k);
                    double x1 = r[0] - p[0], z1 = r[1] - p[1], x2 = u[0] - p[0], z2 = u[1] - p[1];
                    double det = x1 * z2 - x2 * z1;
                    if (Math.abs(det) < 1e-10) continue;
                    double qx0 = qx - p[0], qz0 = qz - p[1];
                    double l1 = (qx0 * z2 - x2 * qz0) / det, l2 = (x1 * qz0 - qx0 * z1) / det;
                    if (l1 < -1e-9 || l2 < -1e-9 || l1 + l2 > 1 + 1e-9) continue;
                    // the plane through the three: solve for a and b from the two edges
                    double h1 = r[2] - p[2], h2 = u[2] - p[2];
                    double a = (h1 * z2 - h2 * z1) / det, b = (x1 * h2 - x2 * h1) / det;
                    double slope = Math.hypot(a, b);
                    if (slope >= bestSlope) continue;
                    double c = p[2] - a * p[0] - b * p[1];
                    double[] top = p[2] >= r[2] && p[2] >= u[2] ? p : (r[2] >= u[2] ? r : u);
                    Facet f = check(pts, a, b, c, top);
                    if (f != null) { best = f; bestSlope = slope; }
                }
            }
        }
        return best;
    }

    /** The plane if no point is above it, else null. */
    private static Facet check(List<double[]> pts, double a, double b, double c, double[] top) {
        for (double[] p : pts) if (p[2] > a * p[0] + b * p[1] + c + 1e-6) return null;
        return new Facet(a, b, c, new double[] {top[0], top[1]}, top[3] > 0.5);
    }

    /** The centre of mass of boxes (each by its volume): {x, y, z}. */
    static double[] centre(List<Box> boxes) {
        double vx = 0, vy = 0, vz = 0, v = 0;
        for (Box b : boxes) {
            double w = Math.max(1e-9, b.volume());
            vx += b.cx * w;
            vy += b.cy * w;
            vz += b.cz * w;
            v += w;
        }
        return new double[] {vx / v, vy / v, vz / v};
    }

    // withphysics: the entity ----------------------------------------------------------------------------------------

    /** How far the entity moves up (negative: down), or why the prop can't settle. */
    record Ent(double dy, String fail) {}

    /**
     * Where the entity goes in withphysics mode. It follows the model straight down (how far the point at the entity
     * moves), so the culling box moves with the model and the light is still taken from the same spot of it; but:
     * <ul>
     *   <li>never into another block cell: at most down to the bottom of its cell, never up past its top (it stays put
     *       instead);</li>
     *   <li>low enough that no model hangs below its culling box (the box's bottom is the entity's y - pad): if the
     *       model ends up lower than the entity can follow inside its cell, the prop is left alone.</li>
     * </ul>
     * Riders move with their base, so every member's cell and box count.
     */
    static Ent entity(Body b, Rigid w, Settings s) {
        Member base = b.members.get(0);
        double follow = w.apply(new Vector3d(base.x, base.y, base.z)).y - base.y;
        double low = Double.NEGATIVE_INFINITY, high = Double.POSITIVE_INFINITY, rule = Double.POSITIVE_INFINITY;
        for (Member m : b.members) {
            double cell = Math.floor(m.y);
            low = Math.max(low, cell - m.y);
            high = Math.min(high, cell + 1 - m.y);
            if (m.corners.length > 0) rule = Math.min(rule, lowestAfter(m, w) + s.pad() - m.y);
        }
        double hi = Math.min(rule, high - CELL_EPS);
        if (low > hi + RULE_EPS) {
            return new Ent(0, "its model would hang " + fmt(low - rule) + " below its culling box; the entity would have to"
                    + " move into the block below (another light), which settle doesn't do");
        }
        double e = follow;
        if (e > hi) e = rule < high - CELL_EPS ? rule : Math.max(low, Math.min(0, hi));
        if (e < low) e = low;
        if (Math.abs(e) < 1e-6) e = 0;
        return new Ent(e, null);
    }

    // helpers --------------------------------------------------------------------------------------------------------

    /**
     * A member's new transformation after the model's world motion w with its entity moved up by e (pure maths):
     * the client draws the model at entity + Y·T(t)·L·S·R (Y the yaw/pitch turn, Culling.displayMatrix). We want
     * entity' + Y·T(t')·L'·S·R to be w applied to the old. With w(x) = Rot·(x - pivot) + pivot + move, entity' =
     * entity + e·y, and b = w(entity) - entity - e·y: Q = Y⁻¹·Rot·Y, t' = Y⁻¹·b + Q·t, L' = Q·L; scale and right
     * rotation stay.
     */
    static float[] rebase(Member m, Rigid w, double e) {
        float[] t = m.transformation;
        Quaterniond y = new Quaterniond().rotationY(Math.toRadians(-m.yaw)).rotateX(Math.toRadians(m.pitch));
        Quaterniond yi = new Quaterniond(y).conjugate();
        Vector3d p = new Vector3d(m.x, m.y, m.z);
        Vector3d bvec = w.apply(p).sub(p).sub(0, e, 0);
        Quaterniond q = new Quaterniond(yi).mul(w.rot()).mul(y);
        Vector3d tr = q.transform(new Vector3d(t[0], t[1], t[2])).add(yi.transform(bvec));
        Quaterniond l = new Quaterniond(q).mul(new Quaterniond(t[3], t[4], t[5], t[6])).normalize();
        float[] out = t.clone();
        out[0] = (float) tr.x;
        out[1] = (float) tr.y;
        out[2] = (float) tr.z;
        out[3] = (float) l.x;
        out[4] = (float) l.y;
        out[5] = (float) l.z;
        out[6] = (float) l.w;
        return out;
    }

    /** The lowest of corners given as offsets (x y z triples): its y. */
    static double lowestLocal(float[] corners) {
        double low = Double.MAX_VALUE;
        for (int i = 1; i < corners.length; i += 3) low = Math.min(low, corners[i]);
        return low;
    }

    /** A member's lowest model point in the world after w. */
    static double lowestAfter(Member m, Rigid w) {
        double low = Double.MAX_VALUE;
        Vector3d v = new Vector3d();
        for (int i = 0; i < m.corners.length; i += 3) {
            v.set(m.x + m.corners[i], m.y + m.corners[i + 1], m.z + m.corners[i + 2]);
            low = Math.min(low, w.apply(v).y);
        }
        return low;
    }

    /**
     * How far a member's model (its corners and boxes) moves at most under w; for one with neither (a text display),
     * the point its translation puts it at.
     */
    static double displacement(Member m, Rigid w) {
        double most = 0;
        Vector3d v = new Vector3d();
        if (m.corners.length == 0 && m.boxes.isEmpty()) {
            float[] t = m.transformation;
            Vector3d at = new Vector3d(t[0], t[1], t[2]);
            if (m.fixed) new Quaterniond().rotationY(Math.toRadians(-m.yaw)).rotateX(Math.toRadians(m.pitch)).transform(at);
            at.add(m.x, m.y, m.z);
            return w.apply(new Vector3d(at)).distance(at);
        }
        for (int i = 0; i + 2 < m.corners.length; i += 3) {
            v.set(m.x + m.corners[i], m.y + m.corners[i + 1], m.z + m.corners[i + 2]);
            most = Math.max(most, w.apply(v).distance(v));
        }
        for (Box b : m.boxes) {
            for (double[] c : b.corners()) {
                v.set(c[0], c[1], c[2]);
                most = Math.max(most, w.apply(v).distance(v));
            }
        }
        return most;
    }

    static List<Box> moved(List<Box> boxes, Rigid w) {
        List<Box> out = new ArrayList<>(boxes.size());
        for (Box b : boxes) out.add(b.moved(w));
        return out;
    }

    static String what(Obstacle o) {
        return o == null ? "something" : o.prop() ? "another prop" : "a block";
    }

    static String fmt(double d) {
        return String.format(Locale.ROOT, "%.2f", d);
    }
}
