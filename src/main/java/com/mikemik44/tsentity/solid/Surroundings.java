package com.mikemik44.tsentity.solid;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.TextDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.BoundingBox;
import org.joml.Matrix4f;

import com.mikemik44.tsentity.culling.Culling;
import com.mikemik44.tsentity.solid.Sweep.Obstacle;

/**
 * The solid shapes /tsentity shift and /tsentity settle work with: the collision boxes of a display, and of the blocks
 * and other props around it. Main thread only.
 * <p>
 * Shapes are cached: a display's by its culling signature (what it draws and how it is posed), a block's by its state;
 * both start over when the packs are read again. Only the region asked for is read, and never a chunk that isn't
 * loaded. Config: section {@code collision}.
 */
public final class Surroundings {

    /** Blocks whose collision shape depends on where they stand (a random offset): read per block, not cached. */
    private static final Set<Material> OFFSET = EnumSet.of(Material.BAMBOO, Material.POINTED_DRIPSTONE);
    /** At most this many block cells are read per {@link Scan}. */
    static final int MAX_CELLS = 200_000;

    private final JavaPlugin plugin;
    private final Culling culling;

    /**
     * A display's shape as offsets from its entity: collision boxes, the drawn model's corners (x y z triples, what the
     * culling fit measures), how many elements the model has, and how far it may sink into what it stands on.
     */
    public record Local(List<Box> boxes, float[] corners, int elements, double sink) {

        /** The boxes in the world, for a display standing at l. */
        public List<Box> at(Location l) {
            List<Box> out = new ArrayList<>(boxes.size());
            for (Box b : boxes) out.add(b.moved(l.getX(), l.getY(), l.getZ()));
            return out;
        }
    }

    private final Map<String, Local> locals = new LinkedHashMap<>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Local> e) {
            return size() > 4096;
        }
    };
    /** Block collision boxes by block state, relative to the block (0..1). */
    private final Map<BlockData, float[][]> blockBoxes = new HashMap<>();
    private int generation = Integer.MIN_VALUE;

    public Surroundings(JavaPlugin plugin, Culling culling) {
        this.plugin = plugin;
        this.culling = culling;
    }

    // config ---------------------------------------------------------------------------------------------------------

    private int maxBoxes() {
        return Math.max(1, Math.min(32, plugin.getConfig().getInt("collision.max-boxes", 6)));
    }

    /** Whether block displays of this block may be moved (collision.block-displays: block ids, or "*" for all). */
    public boolean optedIn(BlockData data) {
        String key = data.getMaterial().getKey().asString();
        for (String s : plugin.getConfig().getStringList("collision.block-displays")) {
            String t = s.trim().toLowerCase(Locale.ROOT);
            if (t.equals("*") || t.equals(key) || ("minecraft:" + t).equals(key)) return true;
        }
        return false;
    }

    private Set<Material> ignoredBlocks() {
        Set<Material> out = EnumSet.noneOf(Material.class);
        for (String s : plugin.getConfig().getStringList("collision.ignore-blocks")) {
            Material m = Material.matchMaterial(s.trim());
            if (m != null) out.add(m);
        }
        return out;
    }

    // displays -------------------------------------------------------------------------------------------------------

    /**
     * A display's shape, or null when nothing is known about what it draws.
     * <ul>
     *   <li>item displays: {@link Shapes#boxes} from the model the culling fit reads (Culling.parts);</li>
     *   <li>block displays: the block's collision shape (cut to its block, drawn from the display's corner through its
     *       turn and transformation); a block without one (a flower) uses the culling shape.</li>
     * </ul>
     * The corners are always the culling fit's own (or, for a block display the fit doesn't cover, its boxes').
     */
    public Local local(Display d) {
        if (d instanceof TextDisplay) return null;
        if (generation != culling.generation()) {              // the packs were read again: models may have changed
            locals.clear();
            blockBoxes.clear();
            generation = culling.generation();
        }
        boolean feet = d instanceof ItemDisplay i && culling.feet(i.getItemStack());
        String key = Culling.signatureOf(d) + "|" + maxBoxes() + "|" + feet;
        Local l = locals.get(key);
        if (l != null) return l;
        List<Culling.Part> drawn = culling.parts(d);
        List<Shapes.Part> parts = new ArrayList<>();
        int elements = 0;
        if (drawn != null) {
            for (Culling.Part q : drawn) {
                parts.add(new Shapes.Part(q.corners(), q.matrix()));
                elements += Math.max(1, Shapes.elementCount(q.corners()));
            }
        }
        List<Box> boxes;
        if (d instanceof BlockDisplay b) {
            float[][] rel = blockBoxes.computeIfAbsent(b.getBlock(), k -> cut(k.getCollisionShape(d.getLocation()).getBoundingBoxes()));
            boxes = new ArrayList<>();
            Matrix4f m = Culling.displayMatrix(d);             // a block display draws its block from the entity's corner
            for (float[] r : rel) boxes.add(Box.of(m, r[0], r[1], r[2], r[3], r[4], r[5]));
            if (boxes.isEmpty() && !parts.isEmpty()) boxes = Shapes.boxes(parts, maxBoxes());
            elements = Math.max(elements, rel.length);
        } else {
            if (parts.isEmpty()) return null;
            boxes = Shapes.boxes(parts, maxBoxes());
        }
        float[] corners = parts.isEmpty() ? corners(boxes) : Shapes.corners(parts);
        l = new Local(List.copyOf(boxes), corners, elements, feet ? Shapes.feetSink(corners) : 0);
        locals.put(key, l);
        return l;
    }

    private static float[] corners(List<Box> boxes) {
        float[] out = new float[boxes.size() * 24];
        int k = 0;
        for (Box b : boxes) for (double[] c : b.corners()) for (double v : c) out[k++] = (float) v;
        return out;
    }

    /** Whether a display draws anything (anchors showing air don't, and are left as they are). */
    public static boolean draws(Entity e) {
        if (e instanceof ItemDisplay i) {
            ItemStack item = i.getItemStack();
            return item != null && !item.getType().isAir();
        }
        if (e instanceof BlockDisplay b) return !b.getBlock().getMaterial().isAir();
        return e instanceof TextDisplay;
    }

    /** The display at the base of the stack this one is in (itself when it rides no display). */
    public static Display root(Display d) {
        while (d.getVehicle() instanceof Display v) d = v;
        return d;
    }

    /** A display and every display riding it (and riding those), base first. */
    public static List<Display> stack(Display root) {
        List<Display> out = new ArrayList<>(), todo = new ArrayList<>(List.of(root));
        while (!todo.isEmpty()) {
            Display d = todo.remove(0);
            out.add(d);
            for (Entity e : d.getPassengers()) if (e instanceof Display x) todo.add(x);
        }
        return out;
    }

    /** What a prop shows, for messages: its first item display's model, else its first block. */
    public String name(List<Display> stack) {
        for (Display d : stack) {
            if (d instanceof ItemDisplay i && draws(i)) {
                String k = culling.modelKey(i.getItemStack());
                return k == null ? i.getItemStack().getType().name().toLowerCase(Locale.ROOT) : k;
            }
        }
        for (Display d : stack) if (d instanceof BlockDisplay b && draws(b)) return b.getBlock().getMaterial().getKey().asString();
        return stack.get(0).getType().name().toLowerCase(Locale.ROOT);
    }

    public static String where(Entity e) {
        Location l = e.getLocation();
        return String.format(Locale.ROOT, "%.2f %.2f %.2f", l.getX(), l.getY(), l.getZ());
    }

    // what's around --------------------------------------------------------------------------------------------------

    public Scan scan() {
        return new Scan();
    }

    /** One command's reading of the world: every block cell and prop is read once, however many props are near it. */
    public final class Scan {
        /** Every prop read so far: its boxes in the world, by display id. */
        public final Map<UUID, List<Box>> props = new HashMap<>();
        private final Map<Long, List<Obstacle>> cells = new HashMap<>();
        private final Set<Material> ignore = ignoredBlocks();
        private int read;

        /** False when the region {x0, y0, z0, x1, y1, z1} reaches into a chunk that isn't loaded. */
        public boolean loaded(World w, double[] region) {
            for (int cx = (int) Math.floor(region[0]) >> 4; cx <= (int) Math.floor(region[3]) >> 4; cx++) {
                for (int cz = (int) Math.floor(region[2]) >> 4; cz <= (int) Math.floor(region[5]) >> 4; cz++) {
                    if (!w.isChunkLoaded(cx, cz)) return false;
                }
            }
            return true;
        }

        /** The block collision boxes in the region, or null when that would read too many blocks for one command. */
        public List<Obstacle> blocks(World w, double[] region) {
            int x0 = (int) Math.floor(region[0]), x1 = (int) Math.floor(region[3]);
            int y0 = Math.max(w.getMinHeight(), (int) Math.floor(region[1]));
            int y1 = Math.min(w.getMaxHeight() - 1, (int) Math.floor(region[4]));
            int z0 = (int) Math.floor(region[2]), z1 = (int) Math.floor(region[5]);
            if (y1 < y0) return List.of();
            if (read + (double) (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1) > MAX_CELLS) return null;
            List<Obstacle> out = new ArrayList<>();
            for (int x = x0; x <= x1; x++) {
                for (int y = y0; y <= y1; y++) {
                    for (int z = z0; z <= z1; z++) {
                        long key = ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | ((y + 2048) & 0xFFF);
                        List<Obstacle> here = cells.get(key);
                        if (here == null) {
                            read++;
                            here = block(w.getBlockAt(x, y, z), ignore);
                            cells.put(key, here);
                        }
                        out.addAll(here);
                    }
                }
            }
            return out;
        }

        /** The displays in the region with a known, fixed shape, apart from {@code own}; their boxes go into {@link #props}. */
        public List<UUID> props(World w, double[] region, List<Display> own) {
            List<UUID> near = new ArrayList<>();
            BoundingBox around = new BoundingBox(region[0], region[1], region[2], region[3], region[4], region[5]);
            for (Entity e : w.getNearbyEntities(around, e -> e instanceof ItemDisplay || e instanceof BlockDisplay)) {
                Display d = (Display) e;
                if (own.contains(d)) continue;
                if (!props.containsKey(d.getUniqueId())) {
                    if (!draws(d) || d.getBillboard() != Display.Billboard.FIXED) continue;
                    Local l = local(d);
                    if (l == null || l.boxes().isEmpty()) continue;
                    props.put(d.getUniqueId(), l.at(d.getLocation()));
                }
                near.add(d.getUniqueId());
            }
            return near;
        }
    }

    /** A block's collision boxes as obstacles (cut to its own cell: a fence counts 1 high, as it looks). */
    private List<Obstacle> block(Block block, Set<Material> ignore) {
        Material t = block.getType();
        if (t.isAir() || ignore.contains(t)) return List.of();
        float[][] rel = OFFSET.contains(t) ? cut(block.getCollisionShape().getBoundingBoxes())
                : blockBoxes.computeIfAbsent(block.getBlockData(), k -> cut(block.getCollisionShape().getBoundingBoxes()));
        List<Obstacle> out = new ArrayList<>(rel.length);
        int x = block.getX(), y = block.getY(), z = block.getZ();
        for (float[] b : rel) out.add(new Obstacle(Box.aabb(x + b[0], y + b[1], z + b[2], x + b[3], y + b[4], z + b[5]), false));
        return out;
    }

    /** Collision boxes relative to their block, cut to 0..1 (empty ones dropped). */
    private static float[][] cut(Collection<BoundingBox> boxes) {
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
}
