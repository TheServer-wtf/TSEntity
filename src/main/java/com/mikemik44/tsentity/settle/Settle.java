package com.mikemik44.tsentity.settle;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import com.mikemik44.tsentity.Markers;
import com.mikemik44.tsentity.culling.Culling;
import com.mikemik44.tsentity.solid.Box;
import com.mikemik44.tsentity.solid.Moves;
import com.mikemik44.tsentity.solid.Surroundings;
import com.mikemik44.tsentity.solid.Sweep;
import com.mikemik44.tsentity.solid.Sweep.Obstacle;

import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.ComponentBuilder;
import net.md_5.bungee.api.chat.HoverEvent;
import net.md_5.bungee.api.chat.TextComponent;

import static com.mikemik44.tsentity.solid.Surroundings.draws;
import static com.mikemik44.tsentity.solid.Surroundings.stack;
import static com.mikemik44.tsentity.solid.Surroundings.where;

/**
 * /tsentity settle [radius] [confirm] | undo | boxes (1.6.0): props slightly in the air or sunk into something come to
 * rest on what is under them, turned to lie on a slope, in one go when asked. Nothing ticks: it costs nothing while idle
 * (option A of docs/physics-plan.md; falling props, option B, are out of scope). For one model straight up or down there
 * is /tsentity shift, which is a separate command.
 * <p>
 * <b>Which props.</b> Without a radius, the wand's selection if there is one (the selected display's whole stack),
 * else every prop within settle.radius blocks; with a radius, every prop within it (at most {@link #MAX_RADIUS}, and the
 * nearest settle.max-props). A prop is a display at the base of a stack and everything riding it, moved as one.
 * Item displays with a known model take part; block displays only when listed under collision.block-displays (a block
 * display is lit by the block it is in, and builders line them up with the grid); text displays only ride along.
 * <p>
 * <b>How it runs.</b> On the main thread it reads what it needs: each prop's collision boxes and what is around it
 * ({@link Surroundings}). Only the props near the player (or the selection) are looked at, never a whole world, and
 * chunks that aren't loaded are never loaded (a prop reaching into one is left alone). The solve ({@link Solver}) runs
 * off the main thread; the moves are applied back on it.
 * <p>
 * <b>Dry run, confirm, undo</b>, as /tsentity removeclone: without "confirm" it lists what would move (and why others
 * are left alone) and marks them with particles only the player sees; "confirm" applies, fits each moved display's
 * culling box again and keeps the run for "undo" ({@link Moves}).
 * <p>
 * <b>Removing settle.</b> Nothing else uses this package. Delete it with its tests, then the lines that name it in
 * TSEntity.java (the field, the permission, the routing, the tab completions, the help) and plugin.yml (the usage,
 * tsentity.settle), the settle section of config.yml and the settle parts of ReadMe.txt. The shared pieces
 * (com.mikemik44.tsentity.solid, the collision section) stay: /tsentity shift needs them.
 */
public final class Settle {

    /** Builders: /tsentity settle. tsentity.admin includes it (plugin.yml). */
    public static final String PERMISSION = "tsentity.settle";
    static final int MAX_RADIUS = 64;
    /** Props bigger than this (blocks, any side) are left alone. */
    static final double MAX_SIZE = 8;
    /** How many props the dry run lists (moves and skips each). */
    static final int LISTED = 10;
    /** How many moved props get their new boxes drawn in the dry run. */
    static final int DRAWN = 12;

    private final JavaPlugin plugin;
    private final Culling culling;
    private final Surroundings around;
    private final Moves moves;
    private boolean running;

    public Settle(JavaPlugin plugin, Culling culling, Surroundings around) {
        this.plugin = plugin;
        this.culling = culling;
        this.around = around;
        this.moves = new Moves(plugin, culling, "settle");
    }

    // settings -------------------------------------------------------------------------------------------------------

    Solver.Settings settings() {
        var c = plugin.getConfig();
        return new Solver.Settings(clamp(c.getDouble("settle.max-drop", 2.0), 0, 16), clamp(c.getDouble("settle.max-lift", 0.5), 0, 4),
                clamp(c.getDouble("settle.max-tilt", 30), 0, 89), Culling.PAD);
    }

    int maxProps() {
        return (int) clamp(plugin.getConfig().getInt("settle.max-props", 200), 1, 5000);
    }

    static double clamp(double v, double lo, double hi) {
        return Double.isNaN(v) ? lo : Math.max(lo, Math.min(hi, v));
    }

    // the command ----------------------------------------------------------------------------------------------------

    /**
     * `/tsentity settle ...` (a[0] is "settle"): words in any order. "withphysics" is accepted and changes nothing.
     *
     * @param selected the wand's current selection (null for none)
     */
    public void command(Player p, String[] a, Entity selected) {
        boolean confirm = false, undoIt = false, boxes = false;
        Integer radius = null;
        for (int i = 1; i < a.length; i++) {
            String w = a[i].toLowerCase(Locale.ROOT);
            switch (w) {
                case "withphysics" -> { }
                case "confirm" -> confirm = true;
                case "undo" -> undoIt = true;
                case "boxes" -> boxes = true;
                default -> {
                    try {
                        radius = Integer.parseInt(w);
                    } catch (NumberFormatException e) {
                        p.sendMessage(ChatColor.RED + "/tsentity settle [radius] [confirm]  |  /tsentity settle undo  |  /tsentity settle boxes");
                        return;
                    }
                }
            }
        }
        if (undoIt) {
            moves.undo(p);
            return;
        }
        if (boxes) {
            showBoxes(p, selected);
            return;
        }
        if (running) {
            p.sendMessage(ChatColor.RED + "A settle is already running; wait for it to finish.");
            return;
        }
        run(p, radius, confirm, selected);
    }

    /** What a run looked at, kept for the report and for applying. */
    private static final class Run {
        final List<Solver.Body> bodies = new ArrayList<>();
        final List<List<Display>> displays = new ArrayList<>();
        final List<List<Obstacle>> statics = new ArrayList<>();
        final List<List<UUID>> near = new ArrayList<>();
        final Surroundings.Scan scan;
        /** Left alone before solving: name, where, why. */
        final List<String[]> skipped = new ArrayList<>();
        /** Left alone without a line each (block displays not opted in, over max-props): why -> how many. */
        final Map<String, Integer> quiet = new LinkedHashMap<>();

        Run(Surroundings.Scan scan) {
            this.scan = scan;
        }
    }

    private void run(Player p, Integer radius, boolean confirm, Entity selected) {
        Solver.Settings s = settings();
        // which props: the wand's selection, or everything within the radius
        List<Entity> found = new ArrayList<>();
        String scope;
        int r = 0;
        if (radius == null && selected != null && selected.isValid() && selected instanceof Display) {
            scope = "the wand's selection";
            found.add(selected);
        } else {
            r = (int) clamp(radius == null ? plugin.getConfig().getInt("settle.radius", 8) : radius, 1, MAX_RADIUS);
            scope = "within " + r + " blocks";
            Location at = p.getLocation();
            double r2 = (double) r * r;
            for (Entity e : p.getWorld().getNearbyEntities(at, r, r, r, e -> e instanceof Display)) {
                if (e.getLocation().distanceSquared(at) <= r2) found.add(e);
            }
        }
        Run run = new Run(around.scan());
        Map<UUID, Display> roots = new LinkedHashMap<>();
        for (Entity e : found) {
            Display root = Surroundings.root((Display) e);
            if (root.getVehicle() != null) {
                if (draws(e)) {
                    run.skipped.add(new String[] {around.name(List.of((Display) e)), where(e), "rides a "
                            + root.getVehicle().getType().name().toLowerCase(Locale.ROOT) + ", which decides where it is"});
                }
                continue;
            }
            roots.putIfAbsent(root.getUniqueId(), root);
        }
        Location at = p.getLocation();
        List<Display> ordered = new ArrayList<>(roots.values());
        ordered.sort(Comparator.comparingDouble(d -> d.getLocation().distanceSquared(at)));
        int max = maxProps();
        for (Display root : ordered) {
            if (run.bodies.size() >= max) {
                run.quiet.merge("over settle.max-props (" + max + "): not looked at; run again closer", 1, Integer::sum);
                continue;
            }
            prepare(root, run, s);
        }
        if (run.bodies.isEmpty()) {
            report(p, scope, r, confirm, run, List.of(), 0);
            return;
        }
        running = true;
        long t0 = System.nanoTime();
        int rr = r;
        String sc = scope;
        Map<UUID, List<Box>> props = new HashMap<>(run.scan.props);    // the solve moves them as it goes
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            List<Solver.Plan> plans;
            try {
                plans = Solver.solveAll(run.bodies, run.statics, run.near, props, s);
            } catch (Throwable ex) {                         // whatever happens, the run ends (running is reset below)
                plugin.getLogger().warning("settle: the solve failed: " + ex);
                plans = null;
            }
            List<Solver.Plan> done = plans;
            long ms = (System.nanoTime() - t0) / 1_000_000;
            Bukkit.getScheduler().runTask(plugin, () -> {
                running = false;
                if (!p.isOnline()) return;
                if (done == null) {
                    p.sendMessage(ChatColor.RED + "Settle failed (see the server log); nothing was moved.");
                    return;
                }
                report(p, sc, rr, confirm, run, done, ms);
                if (confirm) apply(p, run, done);           // last: its summary and [Undo] end the listing
            });
        });
    }

    /** Gather one prop (main thread): its members, boxes and surroundings, or a line saying why it's left alone. */
    private void prepare(Display root, Run run, Solver.Settings s) {
        List<Display> stack = stack(root);
        String name = around.name(stack), where = where(root);
        List<Solver.Member> members = new ArrayList<>();
        boolean solid = false;
        for (Display d : stack) {
            boolean draws = draws(d);
            if (d instanceof BlockDisplay b && draws && !around.optedIn(b.getBlock())) {
                run.quiet.merge("block displays (they take part only when listed under collision.block-displays: their light)", 1,
                        Integer::sum);
                return;
            }
            if (draws && (d instanceof ItemDisplay || d instanceof BlockDisplay)) {
                String why = null;
                if (culling.madeFromFrame(d)) why = "made from an item frame: it sits where its frame was";
                else if (culling.ignored(d)) why = "its model keeps its own offset (/tsentity ignore list)";
                else if (d.getBillboard() != Display.Billboard.FIXED) why = "it turns to face the viewer (billboard), so it has no fixed shape";
                if (why != null) {
                    run.skipped.add(new String[] {name, where, why});
                    return;
                }
            }
            Surroundings.Local l = draws ? around.local(d) : null;
            if (draws && l == null && d instanceof ItemDisplay) {
                run.skipped.add(new String[] {name, where, "no pack has its model, so its shape isn't known"});
                return;
            }
            Location loc = d.getLocation();
            List<Box> world = l == null ? List.of() : l.at(loc);
            solid |= !world.isEmpty();
            members.add(new Solver.Member(d.getUniqueId(), loc.getX(), loc.getY(), loc.getZ(), loc.getYaw(), loc.getPitch(),
                    d.getBillboard() == Display.Billboard.FIXED, d.getBillboard() == Display.Billboard.VERTICAL, draws,
                    Moves.floats(d.getTransformation()), world, l == null ? new float[0] : l.corners()));
        }
        if (!solid) return;                                   // text or anchors only: nothing to settle
        Solver.Body body = new Solver.Body(members, name);
        // its surroundings: the box around it, grown by how far it may move (and swing, when it turns)
        double[] bb = Sweep.bounds(body.boxes());
        double size = Math.max(bb[3] - bb[0], Math.max(bb[4] - bb[1], bb[5] - bb[2]));
        if (size > MAX_SIZE) {
            run.skipped.add(new String[] {name, where, String.format(Locale.ROOT, "%.1f blocks across, more than %.0f", size, MAX_SIZE)});
            return;
        }
        double swing = Math.min(2, size * Math.sin(Math.toRadians(s.maxTilt())));
        double side = 0.25 + swing;
        double[] region = {bb[0] - side, bb[1] - s.maxDrop() - 0.25, bb[2] - side, bb[3] + side,
                bb[4] + s.maxLift() + 0.25 + swing, bb[5] + side};
        World w = root.getWorld();
        if (!run.scan.loaded(w, region)) {
            run.skipped.add(new String[] {name, where, "it reaches into a chunk that isn't loaded"});
            return;
        }
        List<Obstacle> statics = run.scan.blocks(w, region);
        if (statics == null) {
            run.quiet.merge("too many blocks to read in one run: run again with a smaller radius", 1, Integer::sum);
            return;
        }
        List<UUID> near = run.scan.props(w, region, stack);
        for (Solver.Member m : members) if (!m.boxes.isEmpty()) run.scan.props.put(m.id, m.boxes);
        run.bodies.add(body);
        run.displays.add(stack);
        run.statics.add(statics);
        run.near.add(near);
    }

    // applying -------------------------------------------------------------------------------------------------------

    /** Apply the moves (main thread): every display checked unchanged since it was read, the undo written first. */
    private void apply(Player p, Run run, List<Solver.Plan> plans) {
        Map<Integer, List<Moves.Entry>> byProp = new LinkedHashMap<>();
        int changed = 0;
        for (int i = 0; i < plans.size(); i++) {
            Solver.Plan plan = plans.get(i);
            if (plan.status() != Solver.Status.MOVE) continue;
            Solver.Body b = run.bodies.get(i);
            List<Display> ds = run.displays.get(i);
            boolean same = true;
            for (int j = 0; j < ds.size(); j++) same &= unchanged(ds.get(j), b.members.get(j));
            if (!same) {
                changed++;
                continue;
            }
            List<Moves.Entry> entries = new ArrayList<>();
            for (int j = 0; j < ds.size(); j++) entries.add(moves.entry(ds.get(j), j == 0, plan.entityDy(), plan.transformations().get(j)));
            byProp.put(i, entries);
        }
        if (byProp.isEmpty()) {
            if (changed > 0) p.sendMessage(ChatColor.YELLOW + "" + changed + " prop(s) changed while settling was worked out; run it again.");
            return;
        }
        List<Moves.Entry> entries = new ArrayList<>();
        for (List<Moves.Entry> r : byProp.values()) entries.addAll(r);
        if (!moves.remember(entries)) {
            p.sendMessage(ChatColor.RED + "Couldn't write the undo file (see the server log), so nothing was moved.");
            return;
        }
        int moved = 0, failed = 0;
        for (int i : byProp.keySet()) {
            Solver.Plan plan = plans.get(i);
            Solver.Body b = run.bodies.get(i);
            List<Display> ds = run.displays.get(i);
            if (plan.entityDy() != 0) {
                Display base = ds.get(0);
                if (!Moves.teleport(base, base.getLocation().add(0, plan.entityDy(), 0))) {
                    failed++;
                    entries.removeAll(byProp.get(i));          // nothing of it moved: nothing to undo
                    continue;
                }
            }
            for (int j = 0; j < ds.size(); j++) {
                if (b.members.get(j).draws) moves.set(ds.get(j), plan.transformations().get(j), plan.moved()[j] + Math.abs(plan.entityDy()));
            }
            moved++;
        }
        if (failed > 0) moves.remember(entries);
        p.sendMessage(ChatColor.GREEN + "Settled " + moved + " prop(s)."
                + (changed > 0 ? ChatColor.GRAY + " " + changed + " changed meanwhile and were left alone." : "")
                + (failed > 0 ? ChatColor.RED + " " + failed + " couldn't be moved (teleport refused)." : ""));
        moves.offerUndo(p);
    }

    /** True if the display is still where and as it was read. */
    private static boolean unchanged(Display d, Solver.Member m) {
        if (!d.isValid()) return false;
        Location l = d.getLocation();
        return l.getX() == m.x && l.getY() == m.y && l.getZ() == m.z && l.getYaw() == m.yaw && l.getPitch() == m.pitch
                && java.util.Arrays.equals(Moves.floats(d.getTransformation()), m.transformation);
    }

    // the report -----------------------------------------------------------------------------------------------------

    private void report(Player p, String scope, int radius, boolean confirm, Run run, List<Solver.Plan> plans, long ms) {
        int move = 0, rest = 0, skip = run.skipped.size();
        for (Solver.Plan plan : plans) {
            if (plan.status() == Solver.Status.MOVE) move++;
            else if (plan.status() == Solver.Status.RESTING) rest++;
            else skip++;
        }
        for (int c : run.quiet.values()) skip += c;
        p.sendMessage(ChatColor.GOLD + "Settle" + ChatColor.GRAY + ", " + scope + ": " + ChatColor.YELLOW
                + (move + rest + skip) + ChatColor.GRAY + " prop(s): " + ChatColor.GREEN + move + (confirm ? " moved" : " would move")
                + ChatColor.GRAY + ", " + rest + " already rest, " + skip + " left alone" + (ms > 0 ? " (" + ms + " ms)" : "") + ".");
        p.sendMessage(ChatColor.DARK_GRAY + "Each prop drops onto what's under it and turns to lie on it. The entity follows the model down"
                + " inside its own block only, so its light and culling box stay right; no model ends up below its culling box.");
        int shown = 0;
        List<Location> yellow = new ArrayList<>(), red = new ArrayList<>();
        List<Box> green = new ArrayList<>();
        int drawn = 0;
        for (int i = 0; i < plans.size(); i++) {
            Solver.Plan plan = plans.get(i);
            Solver.Body b = run.bodies.get(i);
            Display base = run.displays.get(i).get(0);
            if (plan.status() == Solver.Status.MOVE) {
                yellow.add(middle(b.boxes(), base));
                if (drawn++ < DRAWN) green.addAll(plan.after());
                if (shown++ < LISTED) p.sendMessage(ChatColor.YELLOW + " " + b.name + ChatColor.GRAY + " " + describe(plan)
                        + ChatColor.DARK_GRAY + " at " + where(base));
            } else if (plan.status() == Solver.Status.SKIP) {
                red.add(middle(b.boxes(), base));
                run.skipped.add(new String[] {b.name, where(base), plan.note()});
            }
        }
        if (move > LISTED) p.sendMessage(ChatColor.GRAY + " ... and " + (move - LISTED) + " more");
        if (!run.skipped.isEmpty()) {
            p.sendMessage(ChatColor.GRAY + "Left alone:");
            int k = 0;
            for (String[] s : run.skipped) {
                if (k++ >= LISTED) {
                    p.sendMessage(ChatColor.GRAY + " ... and " + (run.skipped.size() - LISTED) + " more");
                    break;
                }
                p.sendMessage(ChatColor.RED + " " + s[0] + ChatColor.DARK_GRAY + " at " + s[1] + ChatColor.GRAY + ": " + s[2]);
            }
        }
        for (var e : run.quiet.entrySet()) p.sendMessage(ChatColor.GRAY + " " + e.getValue() + " " + e.getKey());
        if (confirm || move == 0) return;
        Markers.show(plugin, p, yellow, Color.fromRGB(255, 220, 40), 6);
        Markers.show(plugin, p, red, Color.fromRGB(255, 60, 60), 6);
        drawBoxes(plugin, p, green, Color.fromRGB(80, 255, 120), 6);
        String cmd = "/tsentity settle" + (radius > 0 ? " " + radius : "") + " confirm";
        TextComponent go = new TextComponent(ChatColor.GRAY + "[" + ChatColor.GREEN + ChatColor.BOLD + "Apply" + ChatColor.GRAY + "]");
        go.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, cmd));
        go.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, new ComponentBuilder("Move them (yellow; green: where they"
                + " end up, red: left alone). Undo afterwards with /tsentity settle undo").create()));
        p.spigot().sendMessage(go);
    }

    /** One line for a move: how far, onto what, turned, entity moved. */
    static String describe(Solver.Plan plan) {
        StringBuilder s = new StringBuilder();
        double d = plan.drop();
        s.append(Math.abs(d) < 0.005 ? "stays level" : String.format(Locale.ROOT, "%s %.2f", d < 0 ? "down" : "up", Math.abs(d)));
        if (plan.restsOn() != null) s.append(' ').append(plan.restsOn());
        if (plan.entityDy() != 0) {
            s.append(String.format(Locale.ROOT, ", entity %s %.2f (same block)", plan.entityDy() < 0 ? "down" : "up",
                    Math.abs(plan.entityDy())));
        }
        if (plan.note() != null) s.append(" (").append(plan.note()).append(')');
        return s.toString();
    }

    // the box view (/tsentity settle boxes) --------------------------------------------------------------------------

    /**
     * Draw the collision boxes settle (and shift) use for a prop (the wand's selection, else the display looked at) and
     * the bottom of each display's culling box, for a few seconds, only for this player; and say how they were built and
     * where the lowest model point is against the culling box bottom.
     */
    private void showBoxes(Player p, Entity selected) {
        Display target = selected instanceof Display d && d.isValid() ? d : culling.looked(p, Display.class);
        if (target == null) {
            p.sendMessage(ChatColor.RED + "Select a display with the wand, or look at one within 8 blocks.");
            return;
        }
        List<Box> all = new ArrayList<>();
        List<double[]> floors = new ArrayList<>();
        for (Display d : stack(Surroundings.root(target))) {
            if (!draws(d)) continue;
            Surroundings.Local l = around.local(d);
            String n = around.name(List.of(d));
            if (l == null) {
                p.sendMessage(ChatColor.GRAY + " " + n + ": nothing known about its shape");
                continue;
            }
            Location loc = d.getLocation();
            all.addAll(l.at(loc));
            double lowest = l.corners().length == 0 ? Double.NaN : Sweep.lowest(l.corners()) + Culling.PAD;
            boolean culled = d.getDisplayWidth() > 0 && d.getDisplayHeight() > 0;
            p.sendMessage(ChatColor.GREEN + " " + n + ChatColor.GRAY + ": " + l.boxes().size() + " box(es) "
                    + (l.boxes().size() >= l.elements() ? "(each element exactly)" : "(merged from " + l.elements() + " elements)")
                    + (Double.isNaN(lowest) ? "" : String.format(Locale.ROOT, "; lowest model point %.2f %s its culling box bottom",
                    Math.abs(lowest), lowest >= -1e-4 ? "above" : "BELOW"))
                    + (culled ? "" : ChatColor.DARK_GRAY + " (width or height 0: never culled)"));
            if (culled) floors.add(new double[] {loc.getX(), loc.getY() - Culling.PAD, loc.getZ(), d.getDisplayWidth() / 2 + Culling.PAD});
        }
        drawBoxes(plugin, p, all, Color.fromRGB(80, 255, 120), 6);
        // the culling box bottom: a square at the entity's y - 0.5, as wide as the box the client uses
        List<Box> squares = new ArrayList<>();
        for (double[] f : floors) squares.add(Box.aabb(f[0] - f[3], f[1], f[2] - f[3], f[0] + f[3], f[1], f[2] + f[3]));
        drawBoxes(plugin, p, squares, Color.fromRGB(80, 200, 255), 6);
        p.sendMessage(ChatColor.DARK_GRAY + "Green: the collision boxes shift and settle use. Blue: the bottom of each"
                + " culling box (0.5 under the entity); neither moves a model below it.");
    }

    /** Draw boxes' edges with dust particles for a few seconds, only for this player (at most ~2000 a frame). */
    static void drawBoxes(JavaPlugin plugin, Player p, List<Box> boxes, Color color, int seconds) {
        if (boxes.isEmpty()) return;
        Particle.DustOptions dust = new Particle.DustOptions(color, 0.5f);
        List<double[]> pts = new ArrayList<>();
        for (Box b : boxes) {
            double[][] c = b.corners();
            for (int i = 0; i < 8; i++) {
                for (int bit = 1; bit < 8; bit <<= 1) {
                    int j = i | bit;
                    if (j == i) continue;
                    double len = Math.sqrt(Math.pow(c[j][0] - c[i][0], 2) + Math.pow(c[j][1] - c[i][1], 2) + Math.pow(c[j][2] - c[i][2], 2));
                    int n = Math.max(1, (int) (len * 5));
                    for (int k = 0; k <= n; k++) {
                        double t = k / (double) n;
                        pts.add(new double[] {c[i][0] + (c[j][0] - c[i][0]) * t, c[i][1] + (c[j][1] - c[i][1]) * t,
                                c[i][2] + (c[j][2] - c[i][2]) * t});
                    }
                }
            }
            if (pts.size() > 2000) break;
        }
        World w = p.getWorld();
        int[] runs = {0};
        Bukkit.getScheduler().runTaskTimer(plugin, task -> {
            if (runs[0]++ >= seconds * 2 || !p.isOnline() || p.getWorld() != w) {
                task.cancel();
                return;
            }
            for (double[] q : pts) p.spawnParticle(Particle.DUST, q[0], q[1], q[2], 1, 0, 0, 0, 0, dust);
        }, 0, 10);
    }

    // small helpers --------------------------------------------------------------------------------------------------

    private static Location middle(List<Box> boxes, Display base) {
        if (boxes.isEmpty()) return base.getLocation();
        double[] c = Solver.centre(boxes);
        return new Location(base.getWorld(), c[0], c[1], c[2]);
    }
}
