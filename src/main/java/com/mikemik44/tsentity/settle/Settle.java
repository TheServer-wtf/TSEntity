package com.mikemik44.tsentity.settle;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Transformation;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import com.mikemik44.tsentity.Markers;
import com.mikemik44.tsentity.culling.Culling;

import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.ComponentBuilder;
import net.md_5.bungee.api.chat.HoverEvent;
import net.md_5.bungee.api.chat.TextComponent;

/**
 * /tsentity settle [withphysics] [radius] [confirm] | undo | boxes (1.6.0): props slightly in the air, sunk into
 * something or hanging below their culling box come to rest on what is under them, in one go when asked. Nothing
 * ticks: it costs nothing while idle (option A of docs/physics-plan.md; falling props, option B, are out of scope).
 * <p>
 * <b>Which props.</b> Without a radius, the wand's selection if there is one (the selected display's whole stack),
 * else every prop within settle.radius blocks; with a radius, every prop within it (at most {@link #MAX_RADIUS}, and the
 * nearest settle.max-props). A prop is a display at the base of a stack and everything riding it, moved as one.
 * Item displays with a known model take part; block displays only when listed under settle.block-displays (a block
 * display is lit by the block it is in, and builders line them up with the grid); text displays only ride along.
 * <p>
 * <b>How it runs.</b> On the main thread it reads what it needs: each prop's collision boxes ({@link Shapes}, cached
 * by the display's culling signature), the block collision boxes around it (cached per block state) and the nearby
 * props' boxes. Only the props near the player (or the selection) are looked at, never a whole world, and chunks
 * that aren't loaded are never loaded (a prop reaching into one is left alone). The solve ({@link Solver}) runs off
 * the main thread; the moves are applied back on it.
 * <p>
 * <b>Dry run, confirm, undo</b>, as /tsentity removeclone: without "confirm" it lists what would move (and why others
 * are left alone) and marks them with particles only the player sees; "confirm" applies, fits each moved display's
 * culling box again and keeps the last run for "undo", in memory and in plugins/TSEntity/settle-undo.txt (so undo
 * survives a restart). Undo is the server's last run, not per player, as removeclone's is. It puts back position,
 * transformation, culling box, view range and the fitted-for record, and leaves alone a display edited since.
 * <p>
 * <b>View ranges.</b> A display's view range (0..1, a share of 64 blocks) counts from its entity. A model that moved
 * can be seen from a little further than before, so a range below 1 (set by the wand or /tsentity cullrange) grows by
 * how far the model and entity moved, never past 1; ranges of 1 and above are left alone.
 */
public final class Settle {

    /** Builders: /tsentity settle. tsentity.admin includes it (plugin.yml). */
    public static final String PERMISSION = "tsentity.settle";
    static final int MAX_RADIUS = 64;
    /** Props bigger than this (blocks, any side) are left alone. */
    static final double MAX_SIZE = 8;
    /** At most this many block cells are read per run. */
    static final int MAX_CELLS = 200_000;
    /** How many props the dry run lists (moves and skips each). */
    static final int LISTED = 10;
    /** How many moved props get their new boxes drawn in the dry run. */
    static final int DRAWN = 12;
    /** Blocks whose collision shape depends on where they stand (a random offset): read per block, not cached. */
    static final Set<Material> OFFSET = EnumSet.of(Material.BAMBOO, Material.POINTED_DRIPSTONE);

    private final JavaPlugin plugin;
    private final Culling culling;
    private final File undoFile;
    private final NamespacedKey fittedFor;
    /** The last applied run, for undo (also in undoFile). */
    private final List<Undo> undo = new ArrayList<>();
    private boolean running;

    /** A display's boxes and drawn corners, as offsets from its entity, by its culling signature. */
    record Local(List<Box> boxes, float[] corners, int elements) {}

    private final Map<String, Local> locals = new LinkedHashMap<>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Local> e) {
            return size() > 4096;
        }
    };
    /** Block collision boxes by block state, relative to the block (0..1). */
    private final Map<BlockData, float[][]> blockBoxes = new HashMap<>();
    private int generation = Integer.MIN_VALUE;

    public Settle(JavaPlugin plugin, Culling culling) {
        this.plugin = plugin;
        this.culling = culling;
        this.undoFile = new File(plugin.getDataFolder(), "settle-undo.txt");
        this.fittedFor = new NamespacedKey(plugin, "fitted_for");
    }

    // settings -------------------------------------------------------------------------------------------------------

    Solver.Settings settings() {
        var c = plugin.getConfig();
        return new Solver.Settings(clamp(c.getDouble("settle.max-drop", 2.0), 0, 16), clamp(c.getDouble("settle.max-lift", 0.5), 0, 4),
                clamp(c.getDouble("settle.max-tilt", 30), 0, 89), Culling.PAD);
    }

    int maxBoxes() {
        return (int) clamp(plugin.getConfig().getInt("settle.max-boxes", 6), 1, 32);
    }

    int maxProps() {
        return (int) clamp(plugin.getConfig().getInt("settle.max-props", 200), 1, 5000);
    }

    /** Whether block displays of this block take part (settle.block-displays: block ids, or "*" for all). */
    boolean optedIn(BlockData data) {
        List<String> list = plugin.getConfig().getStringList("settle.block-displays");
        String key = data.getMaterial().getKey().asString();
        for (String s : list) {
            String t = s.trim().toLowerCase(Locale.ROOT);
            if (t.equals("*") || t.equals(key) || ("minecraft:" + t).equals(key)) return true;
        }
        return false;
    }

    Set<Material> ignoredBlocks() {
        Set<Material> out = EnumSet.noneOf(Material.class);
        for (String s : plugin.getConfig().getStringList("settle.ignore-blocks")) {
            Material m = Material.matchMaterial(s.trim());
            if (m != null) out.add(m);
        }
        return out;
    }

    static double clamp(double v, double lo, double hi) {
        return Double.isNaN(v) ? lo : Math.max(lo, Math.min(hi, v));
    }

    // the command ----------------------------------------------------------------------------------------------------

    /**
     * `/tsentity settle ...` (a[0] is "settle"): words in any order.
     *
     * @param selected the wand's current selection (null for none)
     */
    public void command(Player p, String[] a, Entity selected) {
        boolean physics = false, confirm = false, undoIt = false, boxes = false;
        Integer radius = null;
        for (int i = 1; i < a.length; i++) {
            String w = a[i].toLowerCase(Locale.ROOT);
            switch (w) {
                case "withphysics" -> physics = true;
                case "confirm" -> confirm = true;
                case "undo" -> undoIt = true;
                case "boxes" -> boxes = true;
                default -> {
                    try {
                        radius = Integer.parseInt(w);
                    } catch (NumberFormatException e) {
                        p.sendMessage(ChatColor.RED + "/tsentity settle [withphysics] [radius] [confirm]  |  /tsentity settle undo"
                                + "  |  /tsentity settle boxes");
                        return;
                    }
                }
            }
        }
        if (undoIt) {
            undo(p);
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
        run(p, physics ? Solver.Mode.PHYSICS : Solver.Mode.PLAIN, radius, confirm, selected);
    }

    /** What a run looked at, kept for the report and for applying. */
    private static final class Run {
        final List<Solver.Body> bodies = new ArrayList<>();
        final List<List<Display>> displays = new ArrayList<>();
        final List<List<Solver.Obstacle>> statics = new ArrayList<>();
        final List<List<UUID>> near = new ArrayList<>();
        final Map<UUID, List<Box>> props = new HashMap<>();
        /** Left alone before solving: name, where, why. */
        final List<String[]> skipped = new ArrayList<>();
        /** Left alone without a line each (block displays not opted in, over max-props): why -> how many. */
        final Map<String, Integer> quiet = new LinkedHashMap<>();
        final Map<Long, List<Solver.Obstacle>> cells = new HashMap<>();
        int cellsRead;
    }

    private void run(Player p, Solver.Mode mode, Integer radius, boolean confirm, Entity selected) {
        Solver.Settings s = settings();
        if (generation != culling.generation()) {          // the packs were read again: models may have changed
            locals.clear();
            blockBoxes.clear();
            generation = culling.generation();
        }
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
        Run run = new Run();
        Map<UUID, Display> roots = new LinkedHashMap<>();
        for (Entity e : found) {
            Entity root = e;
            while (root.getVehicle() instanceof Display v) root = v;
            if (root.getVehicle() != null) {
                if (draws(e)) {
                    run.skipped.add(new String[] {name(List.of((Display) e)), where(e), "rides a "
                            + root.getVehicle().getType().name().toLowerCase(Locale.ROOT) + ", which decides where it is"});
                }
                continue;
            }
            roots.putIfAbsent(root.getUniqueId(), (Display) root);
        }
        Location at = p.getLocation();
        List<Display> ordered = new ArrayList<>(roots.values());
        ordered.sort(Comparator.comparingDouble(d -> d.getLocation().distanceSquared(at)));
        Set<Material> ignore = ignoredBlocks();
        int max = maxProps();
        for (Display root : ordered) {
            if (run.bodies.size() >= max) {
                run.quiet.merge("over settle.max-props (" + max + "): not looked at; run again closer", 1, Integer::sum);
                continue;
            }
            prepare(root, run, s, mode, ignore);
        }
        if (run.bodies.isEmpty()) {
            report(p, mode, scope, r, confirm, run, List.of(), 0);
            return;
        }
        running = true;
        long t0 = System.nanoTime();
        int rr = r;
        String sc = scope;
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            List<Solver.Plan> plans;
            try {
                plans = Solver.solveAll(run.bodies, run.statics, run.near, run.props, s, mode);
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
                report(p, mode, sc, rr, confirm, run, done, ms);
                if (confirm) apply(p, mode, run, done);           // last: its summary and [Undo] end the listing
            });
        });
    }

    /** Gather one prop (main thread): its members, boxes and surroundings, or a line saying why it's left alone. */
    private void prepare(Display root, Run run, Solver.Settings s, Solver.Mode mode, Set<Material> ignore) {
        List<Display> stack = stack(root);
        String name = name(stack), where = where(root);
        List<Solver.Member> members = new ArrayList<>();
        boolean solid = false;
        for (Display d : stack) {
            boolean draws = draws(d);
            if (d instanceof BlockDisplay b && draws && !optedIn(b.getBlock())) {
                run.quiet.merge("block displays (they take part only when listed under settle.block-displays: their light)", 1,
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
            Local l = draws && !(d instanceof TextDisplay) ? local(d) : null;
            if (draws && l == null && d instanceof ItemDisplay) {
                run.skipped.add(new String[] {name, where, "no pack has its model, so its shape isn't known"});
                return;
            }
            Location loc = d.getLocation();
            List<Box> world = new ArrayList<>();
            if (l != null) for (Box b : l.boxes()) world.add(b.moved(loc.getX(), loc.getY(), loc.getZ()));
            solid |= !world.isEmpty();
            members.add(new Solver.Member(d.getUniqueId(), loc.getX(), loc.getY(), loc.getZ(), loc.getYaw(), loc.getPitch(),
                    d.getBillboard() == Display.Billboard.FIXED, d.getBillboard() == Display.Billboard.VERTICAL, draws,
                    floats(d.getTransformation()), world,
                    l == null ? new float[0] : l.corners()));
        }
        if (!solid) return;                                   // text or anchors only: nothing to settle
        Solver.Body body = new Solver.Body(members, name);
        // its surroundings: the box around it, grown by how far it may move (and swing, when it turns)
        double[] bb = {Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
        for (Box b : body.boxes()) {
            double[] x = b.bounds();
            for (int i = 0; i < 3; i++) {
                bb[i] = Math.min(bb[i], x[i]);
                bb[i + 3] = Math.max(bb[i + 3], x[i + 3]);
            }
        }
        double size = Math.max(bb[3] - bb[0], Math.max(bb[4] - bb[1], bb[5] - bb[2]));
        if (size > MAX_SIZE) {
            run.skipped.add(new String[] {name, where, String.format(Locale.ROOT, "%.1f blocks across, more than %.0f", size, MAX_SIZE)});
            return;
        }
        double swing = mode == Solver.Mode.PHYSICS ? Math.min(2, size * Math.sin(Math.toRadians(s.maxTilt()))) : 0;
        double side = 0.25 + swing;
        double[] region = {bb[0] - side, bb[1] - s.maxDrop() - 0.25, bb[2] - side, bb[3] + side,
                bb[4] + s.maxLift() + 0.25 + swing, bb[5] + side};
        World w = root.getWorld();
        for (int cx = (int) Math.floor(region[0]) >> 4; cx <= (int) Math.floor(region[3]) >> 4; cx++) {
            for (int cz = (int) Math.floor(region[2]) >> 4; cz <= (int) Math.floor(region[5]) >> 4; cz++) {
                if (!w.isChunkLoaded(cx, cz)) {
                    run.skipped.add(new String[] {name, where, "it reaches into a chunk that isn't loaded"});
                    return;
                }
            }
        }
        // the blocks around it
        int y0 = Math.max(w.getMinHeight(), (int) Math.floor(region[1])), y1 = Math.min(w.getMaxHeight() - 1, (int) Math.floor(region[4]));
        int x0 = (int) Math.floor(region[0]), x1 = (int) Math.floor(region[3]);
        int z0 = (int) Math.floor(region[2]), z1 = (int) Math.floor(region[5]);
        long cells = (long) (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1);
        if (run.cellsRead + cells > MAX_CELLS) {
            run.quiet.merge("too many blocks to read in one run: run again with a smaller radius", 1, Integer::sum);
            return;
        }
        List<Solver.Obstacle> statics = new ArrayList<>();
        for (int x = x0; x <= x1; x++) {
            for (int y = y0; y <= y1; y++) {
                for (int z = z0; z <= z1; z++) {
                    long key = ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | ((y + 2048) & 0xFFF);
                    List<Solver.Obstacle> here = run.cells.get(key);
                    if (here == null) {
                        run.cellsRead++;
                        here = blockObstacles(w.getBlockAt(x, y, z), ignore);
                        run.cells.put(key, here);
                    }
                    statics.addAll(here);
                }
            }
        }
        // the props around it (displays of other stacks)
        Set<UUID> own = new HashSet<>();
        for (Display d : stack) own.add(d.getUniqueId());
        List<UUID> near = new ArrayList<>();
        BoundingBox around = new BoundingBox(region[0], region[1], region[2], region[3], region[4], region[5]);
        for (Entity e : w.getNearbyEntities(around, e -> e instanceof ItemDisplay || e instanceof BlockDisplay)) {
            if (own.contains(e.getUniqueId())) continue;
            Display d = (Display) e;
            if (!run.props.containsKey(d.getUniqueId())) {
                if (!draws(d) || d.getBillboard() != Display.Billboard.FIXED) continue;
                Local l = local(d);
                if (l == null || l.boxes().isEmpty()) continue;
                Location loc = d.getLocation();
                List<Box> world = new ArrayList<>();
                for (Box b : l.boxes()) world.add(b.moved(loc.getX(), loc.getY(), loc.getZ()));
                run.props.put(d.getUniqueId(), world);
            }
            near.add(d.getUniqueId());
        }
        for (Solver.Member m : members) if (!m.boxes.isEmpty()) run.props.put(m.id, m.boxes);
        run.bodies.add(body);
        run.displays.add(stack);
        run.statics.add(statics);
        run.near.add(near);
    }

    /** A block's collision boxes as obstacles (cut to its own cell: a fence counts 1 high, as it looks). */
    private List<Solver.Obstacle> blockObstacles(Block block, Set<Material> ignore) {
        Material t = block.getType();
        if (t.isAir() || ignore.contains(t)) return List.of();
        float[][] rel;
        if (OFFSET.contains(t)) rel = cut(block.getCollisionShape().getBoundingBoxes());
        else rel = blockBoxes.computeIfAbsent(block.getBlockData(), k -> cut(block.getCollisionShape().getBoundingBoxes()));
        if (rel.length == 0) return List.of();
        List<Solver.Obstacle> out = new ArrayList<>(rel.length);
        int x = block.getX(), y = block.getY(), z = block.getZ();
        for (float[] b : rel) out.add(new Solver.Obstacle(Box.aabb(x + b[0], y + b[1], z + b[2], x + b[3], y + b[4], z + b[5]), false));
        return out;
    }

    /** Collision boxes relative to their block, cut to 0..1 (empty ones dropped). */
    static float[][] cut(java.util.Collection<BoundingBox> boxes) {
        List<float[]> out = new ArrayList<>();
        for (BoundingBox b : boxes) {
            float x0 = c01(b.getMinX()), y0 = c01(b.getMinY()), z0 = c01(b.getMinZ());
            float x1 = c01(b.getMaxX()), y1 = c01(b.getMaxY()), z1 = c01(b.getMaxZ());
            if (x1 - x0 < 1e-6 || y1 - y0 < 1e-6 || z1 - z0 < 1e-6) continue;
            out.add(new float[] {x0, y0, z0, x1, y1, z1});
        }
        return out.toArray(new float[0][]);
    }

    private static float c01(double v) {
        return (float) Math.max(0, Math.min(1, v));
    }

    /**
     * A display's collision boxes and drawn corners as offsets from its entity, cached by its culling signature
     * (item, mode, billboard, yaw, pitch, transformation; for block displays the block state): null when nothing is
     * known about what it draws.
     * <ul>
     *   <li>item displays: {@link Shapes#boxes} from the model the culling fit reads (Culling.parts);</li>
     *   <li>block displays: the block's collision shape (cut to its block, drawn from the display's corner through its
     *       turn and transformation); a block without one (a flower) uses the culling shape.</li>
     * </ul>
     * The corners are always the culling fit's own (or, for a block display the fit doesn't cover, its boxes').
     */
    Local local(Display d) {
        String key = Culling.signatureOf(d) + "|" + maxBoxes();
        Local l = locals.get(key);
        if (l != null) return l;
        List<Culling.Part> cp = culling.parts(d);
        List<Shapes.Part> parts = new ArrayList<>();
        int elements = 0;
        if (cp != null) {
            for (Culling.Part q : cp) {
                parts.add(new Shapes.Part(q.corners(), q.matrix()));
                elements += Math.max(1, Shapes.elementCount(q.corners()));
            }
        }
        List<Box> boxes;
        if (d instanceof BlockDisplay b) {
            float[][] rel = blockBoxes.computeIfAbsent(b.getBlock(), k -> cut(k.getCollisionShape(d.getLocation()).getBoundingBoxes()));
            boxes = new ArrayList<>();
            Matrix4f m = Culling.displayMatrix(d);           // a block display draws its block from the entity's corner
            for (float[] r : rel) boxes.add(Box.of(m, r[0], r[1], r[2], r[3], r[4], r[5]));
            if (boxes.isEmpty() && !parts.isEmpty()) boxes = Shapes.boxes(parts, maxBoxes());
            elements = Math.max(elements, rel.length);
        } else {
            if (parts.isEmpty()) return null;
            boxes = Shapes.boxes(parts, maxBoxes());
        }
        float[] corners = parts.isEmpty() ? boxCorners(boxes) : Shapes.corners(parts);
        l = new Local(List.copyOf(boxes), corners, elements);
        locals.put(key, l);
        return l;
    }

    private static float[] boxCorners(List<Box> boxes) {
        float[] out = new float[boxes.size() * 24];
        int k = 0;
        for (Box b : boxes) {
            for (double[] c : b.corners()) {
                out[k++] = (float) c[0];
                out[k++] = (float) c[1];
                out[k++] = (float) c[2];
            }
        }
        return out;
    }

    // applying -------------------------------------------------------------------------------------------------------

    /** One display's state before and after a settle, for undo. */
    record Undo(UUID id, UUID world, boolean base, double x, double y, double z, float[] before, float width, float height,
                float range, String fitted, double ax, double ay, double az, float[] after) {

        String line() {
            return id + "\t" + world + "\t" + (base ? 1 : 0) + "\t" + x + "\t" + y + "\t" + z + "\t" + join(before) + "\t"
                    + width + "\t" + height + "\t" + range + "\t"
                    + (fitted == null ? "-" : Base64.getEncoder().encodeToString(fitted.getBytes(StandardCharsets.UTF_8)))
                    + "\t" + ax + "\t" + ay + "\t" + az + "\t" + join(after);
        }

        static Undo parse(String line) {
            String[] f = line.split("\t");
            return new Undo(UUID.fromString(f[0]), UUID.fromString(f[1]), f[2].equals("1"), Double.parseDouble(f[3]),
                    Double.parseDouble(f[4]), Double.parseDouble(f[5]), split(f[6]), Float.parseFloat(f[7]),
                    Float.parseFloat(f[8]), Float.parseFloat(f[9]),
                    f[10].equals("-") ? null : new String(Base64.getDecoder().decode(f[10]), StandardCharsets.UTF_8),
                    Double.parseDouble(f[11]), Double.parseDouble(f[12]), Double.parseDouble(f[13]), split(f[14]));
        }

        private static String join(float[] a) {
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < a.length; i++) b.append(i == 0 ? "" : ",").append(a[i]);
            return b.toString();
        }

        private static float[] split(String s) {
            String[] p = s.split(",");
            float[] out = new float[p.length];
            for (int i = 0; i < p.length; i++) out[i] = Float.parseFloat(p[i]);
            return out;
        }
    }

    /** Apply the moves (main thread): every display checked unchanged since it was read, undo saved first. */
    private void apply(Player p, Solver.Mode mode, Run run, List<Solver.Plan> plans) {
        Map<Integer, List<Undo>> byProp = new LinkedHashMap<>();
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
            List<Undo> records = new ArrayList<>();
            for (int j = 0; j < ds.size(); j++) {
                Display d = ds.get(j);
                Solver.Member m = b.members.get(j);
                float[] after = plan.transformations().get(j) == null ? m.transformation : plan.transformations().get(j);
                String fitted = d.getPersistentDataContainer().get(fittedFor, PersistentDataType.STRING);
                records.add(new Undo(d.getUniqueId(), d.getWorld().getUID(), j == 0, m.x, m.y, m.z, m.transformation,
                        d.getDisplayWidth(), d.getDisplayHeight(), d.getViewRange(), fitted, m.x, m.y + plan.entityDy(), m.z, after));
            }
            byProp.put(i, records);
        }
        if (byProp.isEmpty()) {
            if (changed > 0) p.sendMessage(ChatColor.YELLOW + "" + changed + " prop(s) changed while settling was worked out; run it again.");
            return;
        }
        List<Undo> records = new ArrayList<>();
        for (List<Undo> r : byProp.values()) records.addAll(r);
        // written before anything moves, so a crash halfway still leaves an undo
        if (!save(records)) {
            p.sendMessage(ChatColor.RED + "Couldn't write " + undoFile.getName() + ", so nothing was moved (undo needs it).");
            return;
        }
        int moved = 0, failed = 0;
        for (int i : byProp.keySet()) {
            Solver.Plan plan = plans.get(i);
            Solver.Body b = run.bodies.get(i);
            List<Display> ds = run.displays.get(i);
            if (plan.entityDy() != 0) {
                Display base = ds.get(0);
                if (!teleport(base, base.getLocation().add(0, plan.entityDy(), 0))) {
                    failed++;
                    records.removeAll(byProp.get(i));      // nothing of it moved: nothing to undo
                    continue;
                }
            }
            for (int j = 0; j < ds.size(); j++) {
                Display d = ds.get(j);
                float[] t = plan.transformations().get(j);
                if (t != null) d.setTransformation(transformation(t));
                if (!b.members.get(j).draws) continue;
                // the model moved (and the entity maybe): its view range counts from the entity, so a range below 1 grows
                // by how far they moved, never past 1 (ranges of 1 and above are left alone)
                float range = d.getViewRange();
                double far = (plan.moved().length > j ? plan.moved()[j] : 0) + Math.abs(plan.entityDy());
                if (range > 0 && range < 1 && far > 0) d.setViewRange((float) Math.min(1.0, range + far / 64.0));
                if (d instanceof ItemDisplay || d instanceof BlockDisplay) culling.refitInPlace(d);
            }
            moved++;
        }
        if (failed > 0) save(records);
        undo.clear();
        undo.addAll(records);
        p.sendMessage(ChatColor.GREEN + "Settled " + moved + " prop(s) (" + mode.word + ")."
                + (changed > 0 ? ChatColor.GRAY + " " + changed + " changed meanwhile and were left alone." : "")
                + (failed > 0 ? ChatColor.RED + " " + failed + " couldn't be moved (teleport refused)." : ""));
        TextComponent u = new TextComponent(ChatColor.GRAY + "[" + ChatColor.RED + "Undo" + ChatColor.GRAY + "]");
        u.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/tsentity settle undo"));
        u.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, new ComponentBuilder("Put the settled props back").create()));
        p.spigot().sendMessage(u);
    }

    /** True if the display is still where and as it was read. */
    private static boolean unchanged(Display d, Solver.Member m) {
        if (!d.isValid()) return false;
        Location l = d.getLocation();
        return l.getX() == m.x && l.getY() == m.y && l.getZ() == m.z && l.getYaw() == m.yaw && l.getPitch() == m.pitch
                && java.util.Arrays.equals(floats(d.getTransformation()), m.transformation);
    }

    /**
     * Move a display without the client gliding it there. Its riders come along: since 1.21.10 a teleport keeps an
     * entity's passengers (Paper's RETAIN_PASSENGERS flag is deprecated for that reason), as Culling's own moves rely on.
     */
    private static boolean teleport(Display d, Location to) {
        int dur = d.getTeleportDuration();
        d.setTeleportDuration(0);
        boolean ok = d.teleport(to);
        d.setTeleportDuration(dur);
        return ok;
    }

    // undo -----------------------------------------------------------------------------------------------------------

    private boolean save(List<Undo> records) {
        try {
            plugin.getDataFolder().mkdirs();
            List<String> lines = new ArrayList<>();
            for (Undo u : records) lines.add(u.line());
            Files.write(undoFile.toPath(), lines, StandardCharsets.UTF_8);
            return true;
        } catch (IOException | RuntimeException e) {
            plugin.getLogger().warning("settle: couldn't write " + undoFile + ": " + e.getMessage());
            return false;
        }
    }

    private List<Undo> last() {
        if (!undo.isEmpty() || !undoFile.isFile()) return undo;
        List<Undo> out = new ArrayList<>();
        try {
            for (String line : Files.readAllLines(undoFile.toPath(), StandardCharsets.UTF_8)) {
                if (!line.isBlank()) out.add(Undo.parse(line));
            }
        } catch (IOException | RuntimeException e) {
            plugin.getLogger().warning("settle: couldn't read " + undoFile + ": " + e.getMessage());
        }
        return out;
    }

    /**
     * Put the last run back: bases first (moved back with their riders), then every display's transformation, culling
     * box, view range and fitted-for record. A display edited since the settle is left as it is; one that isn't loaded
     * stays in the undo list for a later undo.
     */
    private void undo(Player p) {
        List<Undo> last = new ArrayList<>(last());
        if (last.isEmpty()) {
            p.sendMessage(ChatColor.YELLOW + "Nothing to undo.");
            return;
        }
        last.sort(Comparator.comparing(u -> !u.base()));
        List<Undo> waiting = new ArrayList<>();
        int n = 0, edited = 0;
        for (Undo u : last) {
            if (!(Bukkit.getEntity(u.id()) instanceof Display d) || !d.isValid()) {
                waiting.add(u);
                continue;
            }
            Location l = d.getLocation();
            boolean same = java.util.Arrays.equals(floats(d.getTransformation()), u.after())
                    && (!u.base() || (Math.abs(l.getX() - u.ax()) < 1e-6 && Math.abs(l.getY() - u.ay()) < 1e-6
                    && Math.abs(l.getZ() - u.az()) < 1e-6));
            if (!same) {
                edited++;
                continue;
            }
            if (u.base() && Math.abs(l.getY() - u.y()) > 1e-9) {
                Location to = l.clone();
                to.setX(u.x());
                to.setY(u.y());
                to.setZ(u.z());
                teleport(d, to);
            }
            d.setTransformation(transformation(u.before()));
            d.setDisplayWidth(u.width());
            d.setDisplayHeight(u.height());
            d.setViewRange(u.range());
            if (u.fitted() == null) d.getPersistentDataContainer().remove(fittedFor);
            else d.getPersistentDataContainer().set(fittedFor, PersistentDataType.STRING, u.fitted());
            culling.watchIfFitted(d);
            n++;
        }
        undo.clear();
        undo.addAll(waiting);
        if (waiting.isEmpty()) undoFile.delete();
        else save(waiting);
        p.sendMessage(ChatColor.GREEN + "Put back " + n + " display(s)."
                + (edited > 0 ? ChatColor.GRAY + " " + edited + " were edited since and were left as they are." : "")
                + (waiting.isEmpty() ? "" : ChatColor.GRAY + " " + waiting.size() + " aren't loaded; undo again near them."));
    }

    // the report -----------------------------------------------------------------------------------------------------

    private void report(Player p, Solver.Mode mode, String scope, int radius, boolean confirm, Run run, List<Solver.Plan> plans,
                        long ms) {
        int move = 0, rest = 0, skip = run.skipped.size();
        for (Solver.Plan plan : plans) {
            if (plan.status() == Solver.Status.MOVE) move++;
            else if (plan.status() == Solver.Status.RESTING) rest++;
            else skip++;
        }
        for (int c : run.quiet.values()) skip += c;
        p.sendMessage(ChatColor.GOLD + "Settle " + mode.word + ChatColor.GRAY + ", " + scope + ": " + ChatColor.YELLOW
                + (move + rest + skip) + ChatColor.GRAY + " prop(s): " + ChatColor.GREEN + move + (confirm ? " moved" : " would move")
                + ChatColor.GRAY + ", " + rest + " already rest, " + skip + " left alone" + (ms > 0 ? " (" + ms + " ms)" : "") + ".");
        p.sendMessage(ChatColor.DARK_GRAY + (mode == Solver.Mode.PLAIN
                ? "Plain: each model moves straight down to its culling box bottom (0.5 under the entity), or onto what's in"
                + " the way, by its translation only. The entity doesn't move, so its light still comes from its original spot."
                : "withphysics: each prop drops onto what's under it and turns to lie on it. The entity follows the model"
                + " down inside its own block only, so its light and culling box stay right; no model ends up below its"
                + " culling box."));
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
        String cmd = "/tsentity settle" + (mode == Solver.Mode.PHYSICS ? " withphysics" : "")
                + (radius > 0 ? " " + radius : "") + " confirm";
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
     * Draw the collision boxes settle uses for a prop (the wand's selection, else the display looked at) and the bottom
     * of each display's culling box, for a few seconds, only for this player; and say how they were built and where
     * the lowest model point is against the culling box bottom.
     */
    private void showBoxes(Player p, Entity selected) {
        Display target = selected instanceof Display d && d.isValid() ? d : culling.looked(p, Display.class);
        if (target == null) {
            p.sendMessage(ChatColor.RED + "Select a display with the wand, or look at one within 8 blocks.");
            return;
        }
        if (generation != culling.generation()) {
            locals.clear();
            blockBoxes.clear();
            generation = culling.generation();
        }
        Display root = target;
        while (root.getVehicle() instanceof Display v) root = v;
        List<Box> all = new ArrayList<>();
        List<double[]> floors = new ArrayList<>();
        for (Display d : stack(root)) {
            if (!draws(d)) continue;
            Local l = local(d);
            String n = name(List.of(d));
            if (l == null) {
                p.sendMessage(ChatColor.GRAY + " " + n + ": nothing known about its shape");
                continue;
            }
            Location loc = d.getLocation();
            for (Box b : l.boxes()) all.add(b.moved(loc.getX(), loc.getY(), loc.getZ()));
            double lowest = l.corners().length == 0 ? Double.NaN : Solver.lowestLocal(l.corners()) + Culling.PAD;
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
        p.sendMessage(ChatColor.DARK_GRAY + "Green: settle's collision boxes. Blue: the bottom of each culling box (0.5 under"
                + " the entity); settle never leaves a model below it.");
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

    /** A display and every display riding it (and riding those), base first. */
    static List<Display> stack(Display root) {
        List<Display> out = new ArrayList<>();
        List<Display> todo = new ArrayList<>(List.of(root));
        while (!todo.isEmpty()) {
            Display d = todo.remove(0);
            out.add(d);
            for (Entity e : d.getPassengers()) if (e instanceof Display x) todo.add(x);
        }
        return out;
    }

    /** Whether a display draws anything (anchors showing air don't, and are left as they are). */
    static boolean draws(Entity e) {
        if (e instanceof ItemDisplay i) {
            ItemStack item = i.getItemStack();
            return item != null && !item.getType().isAir();
        }
        if (e instanceof BlockDisplay b) return !b.getBlock().getMaterial().isAir();
        return e instanceof TextDisplay;
    }

    /** What a prop shows, for the listing: its first item display's model, else its first block. */
    private String name(List<Display> stack) {
        for (Display d : stack) {
            if (d instanceof ItemDisplay i && draws(i)) {
                String k = culling.modelKey(i.getItemStack());
                return k == null ? i.getItemStack().getType().name().toLowerCase(Locale.ROOT) : k;
            }
        }
        for (Display d : stack) if (d instanceof BlockDisplay b && draws(b)) return b.getBlock().getMaterial().getKey().asString();
        return stack.get(0).getType().name().toLowerCase(Locale.ROOT);
    }

    private static String where(Entity e) {
        Location l = e.getLocation();
        return String.format(Locale.ROOT, "%.2f %.2f %.2f", l.getX(), l.getY(), l.getZ());
    }

    private static Location middle(List<Box> boxes, Display base) {
        if (boxes.isEmpty()) return base.getLocation();
        double[] c = Solver.centre(boxes);
        return new Location(base.getWorld(), c[0], c[1], c[2]);
    }

    static float[] floats(Transformation t) {
        Vector3f tr = t.getTranslation(), sc = t.getScale();
        Quaternionf l = t.getLeftRotation(), r = t.getRightRotation();
        return new float[] {tr.x, tr.y, tr.z, l.x, l.y, l.z, l.w, sc.x, sc.y, sc.z, r.x, r.y, r.z, r.w};
    }

    static Transformation transformation(float[] f) {
        return new Transformation(new Vector3f(f[0], f[1], f[2]), new Quaternionf(f[3], f[4], f[5], f[6]),
                new Vector3f(f[7], f[8], f[9]), new Quaternionf(f[10], f[11], f[12], f[13]));
    }
}
