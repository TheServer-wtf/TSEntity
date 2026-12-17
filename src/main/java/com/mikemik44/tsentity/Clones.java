package com.mikemik44.tsentity;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.IntFunction;
import java.util.function.IntPredicate;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntitySnapshot;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Transformation;
import org.joml.Matrix4f;

import com.mikemik44.tsentity.culling.Culling;

import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.ComponentBuilder;
import net.md_5.bungee.api.chat.HoverEvent;
import net.md_5.bungee.api.chat.TextComponent;

/**
 * /tsentity removeclone [radius] [confirm] | undo (1.4.0): removes item and block displays that are exact copies of
 * another one in the same place (pasted twice, a schematic placed over itself, an editor's duplicate left behind). A
 * clone costs as much to draw as the prop itself and flickers against it (z-fighting).
 * <p>
 * Two displays are clones when all of these hold:
 * <ul>
 *   <li>the same world and the same position (within {@link #EPS} blocks on each axis);</li>
 *   <li>the same billboard, and the same effective transform: what the client multiplies the drawn model by that
 *       doesn't depend on the viewer. With a FIXED billboard that is Ry(-yaw)·Rx(pitch)·M, where M is the
 *       transformation (translation, left rotation, scale, right rotation), so a display turned by its yaw and one
 *       turned by its left rotation the same way are clones. Compared entry by entry within {@link #EPS}. VERTICAL:
 *       Rx(pitch)·M (the viewer's yaw goes in front); HORIZONTAL: the yaw and M (the viewer's pitch sits between
 *       them); CENTER: M;</li>
 *   <li>the same display type, drawing the same thing: item displays a similar item (ItemStack.isSimilar: type and
 *       every component, so model, custom model data and tint) in the same item display mode; block displays the same
 *       block state.</li>
 * </ul>
 * The same prop in another place, or turned or scaled differently, is never a clone. Displays that draw nothing (air)
 * are never touched: they are usually anchors other entities ride on. Text displays aren't looked at.
 * <p>
 * <b>Which one stays.</b> In each group of clones one display is kept: the first that carries passengers, else the
 * one carrying the most data other plugins may use (scoreboard tags, and persistent data keys other than this
 * plugin's own), else the one with the lowest entity id (in practice the one that was loaded or spawned first). Another
 * member is only removed if it carries no passengers and no scoreboard tag or data key the kept one lacks; otherwise it
 * is left alone and counted.
 * <p>
 * Without "confirm" it is a dry run: it reports the groups and how many would go, and marks them with particles only
 * the player sees (red: would be removed, green: stays). With "confirm" it removes them and remembers each one whole
 * (an entity snapshot: type, place, rotation, transformation, item or block, brightness, view range, shadow, glow
 * colour, billboard, width and height, persistent data and scoreboard tags) plus the entity it rode, for
 * "/tsentity removeclone undo". The last run is also written to plugins/TSEntity/removeclone-undo.txt, so undo works
 * after a restart too; undo puts them back (loading their chunks), re-mounts riders and deletes the file.
 */
final class Clones {
    static final int DEFAULT_RADIUS = 16;
    static final int MAX_RADIUS = 128;
    /** How close two positions, and two transforms' entries, must be to count as the same. */
    static final double EPS = 1e-4;
    /** Grid cell size (blocks) for finding displays at the same place: within EPS means the same or a neighbouring cell. */
    static final double CELL = 1e-3;
    /** How many groups the dry run lists. */
    static final int LISTED = 10;

    private final JavaPlugin plugin;
    private final Culling culling;
    private final File undoFile;
    /** The last removal, for undo (also kept in undoFile). */
    private final List<Removed> undo = new ArrayList<>();

    Clones(JavaPlugin plugin, Culling culling) {
        this.plugin = plugin;
        this.culling = culling;
        this.undoFile = new File(plugin.getDataFolder(), "removeclone-undo.txt");
    }

    // matching (pure) -----------------------------------------------------------------------------------------------

    /** Where and how a display is drawn: everything clone matching compares except what it draws. */
    record Pose(String world, double x, double y, double z, Display.Billboard billboard, float yaw, float pitch,
                Transformation transformation) {

        static Pose of(Display d) {
            Location l = d.getLocation();
            return new Pose(l.getWorld() == null ? "" : l.getWorld().getName(), l.getX(), l.getY(), l.getZ(),
                    d.getBillboard(), l.getYaw(), l.getPitch(), d.getTransformation());
        }
    }

    /** The same world and position, within EPS on each axis. */
    static boolean samePlace(Pose a, Pose b) {
        return a.world().equals(b.world()) && Math.abs(a.x() - b.x()) <= EPS && Math.abs(a.y() - b.y()) <= EPS
                && Math.abs(a.z() - b.z()) <= EPS;
    }

    /** The same billboard and effective transform (see the class comment). */
    static boolean sameTransform(Pose a, Pose b) {
        if (a.billboard() != b.billboard()) return false;
        if (a.billboard() == Display.Billboard.HORIZONTAL && !sameAngle(a.yaw(), b.yaw())) return false;
        return close(ownPart(a), ownPart(b));
    }

    /**
     * The part of the client's display rotation that doesn't depend on the viewer, times the transformation. The
     * client's orientation is rotationYXZ(-yaw, pitch, 0), with the viewer's yaw or pitch standing in for the entity's
     * depending on the billboard (DisplayRenderer.calculateOrientation).
     */
    static Matrix4f ownPart(Pose p) {
        Matrix4f m = new Matrix4f();
        switch (p.billboard()) {
            case FIXED -> m.rotateY(rad(-p.yaw())).rotateX(rad(p.pitch()));
            case VERTICAL -> m.rotateX(rad(p.pitch()));     // the viewer's yaw comes before it
            default -> { }                                   // HORIZONTAL: the yaw is compared apart; CENTER: none
        }
        Transformation t = p.transformation();
        return m.translate(t.getTranslation()).rotate(t.getLeftRotation()).scale(t.getScale()).rotate(t.getRightRotation());
    }

    /** Every entry within EPS. */
    static boolean close(Matrix4f a, Matrix4f b) {
        for (int c = 0; c < 4; c++) {
            for (int r = 0; r < 4; r++) if (Math.abs(a.get(c, r) - b.get(c, r)) > EPS) return false;
        }
        return true;
    }

    /** Two angles in degrees that turn the same way (350 and -10), within EPS radians. */
    static boolean sameAngle(float a, float b) {
        double d = ((a - b) % 360.0 + 540.0) % 360.0 - 180.0;
        return Math.abs(Math.toRadians(d)) <= EPS;
    }

    static float rad(float deg) {
        return (float) Math.toRadians(deg);
    }

    /**
     * Groups of clones among these displays, as indexes into the list. Each display joins the first group whose first
     * member is a clone of it (same place, same transform, and sameLook), else starts a new one, so a group's first
     * member is the one earliest in the list. Only groups of two or more are returned. Displays are found through a
     * grid of {@link #CELL}-sized cells (a match is in the same or a neighbouring cell), so this stays fast with
     * thousands of displays.
     *
     * @param poses    the displays' poses, in the order that decides a group's first member
     * @param sameLook whether two displays (by index) are the same type drawing the same thing
     */
    static List<List<Integer>> group(List<Pose> poses, BiPredicate<Integer, Integer> sameLook) {
        record Cell(String world, long x, long y, long z) {}
        Map<Cell, List<List<Integer>>> byCell = new HashMap<>();
        List<List<Integer>> groups = new ArrayList<>();
        for (int i = 0; i < poses.size(); i++) {
            Pose p = poses.get(i);
            long cx = (long) Math.floor(p.x() / CELL), cy = (long) Math.floor(p.y() / CELL), cz = (long) Math.floor(p.z() / CELL);
            List<Integer> joined = null;
            search:
            for (long dx = -1; dx <= 1; dx++) {
                for (long dy = -1; dy <= 1; dy++) {
                    for (long dz = -1; dz <= 1; dz++) {
                        List<List<Integer>> there = byCell.get(new Cell(p.world(), cx + dx, cy + dy, cz + dz));
                        if (there == null) continue;
                        for (List<Integer> g : there) {
                            int first = g.get(0);
                            Pose q = poses.get(first);
                            if (samePlace(p, q) && sameTransform(p, q) && sameLook.test(first, i)) {
                                joined = g;
                                break search;
                            }
                        }
                    }
                }
            }
            if (joined != null) {
                joined.add(i);
            } else {
                List<Integer> g = new ArrayList<>();
                g.add(i);
                groups.add(g);
                byCell.computeIfAbsent(new Cell(p.world(), cx, cy, cz), k -> new ArrayList<>()).add(g);
            }
        }
        groups.removeIf(g -> g.size() < 2);
        return groups;
    }

    /**
     * The member of a group that stays (see the class comment): the first carrying passengers, else the first carrying
     * the most data, else the first.
     *
     * @param data what each member carries that other plugins may use (scoreboard tags, data keys)
     */
    static int keeper(List<Integer> group, IntPredicate carriesPassengers, IntFunction<Set<String>> data) {
        for (int i : group) if (carriesPassengers.test(i)) return i;
        int best = group.get(0);
        for (int i : group) if (data.apply(i).size() > data.apply(best).size()) best = i;
        return best;
    }

    /** Whether a member other than the keeper may go: it carries no passengers and nothing the keeper lacks. */
    static boolean removable(Set<String> keeperData, Set<String> memberData, boolean carriesPassengers) {
        return !carriesPassengers && keeperData.containsAll(memberData);
    }

    // the Bukkit side -----------------------------------------------------------------------------------------------

    /** Item and block displays that draw something (not air). */
    static boolean candidate(Entity e) {
        if (e instanceof ItemDisplay i) {
            ItemStack item = i.getItemStack();
            return item != null && !item.getType().isAir();
        }
        return e instanceof BlockDisplay b && !b.getBlock().getMaterial().isAir();
    }

    /** The same display type drawing the same thing (see the class comment). */
    static boolean sameLook(Display a, Display b) {
        if (a instanceof ItemDisplay ia && b instanceof ItemDisplay ib) {
            return ia.getItemDisplayTransform() == ib.getItemDisplayTransform() && ia.getItemStack().isSimilar(ib.getItemStack());
        }
        if (a instanceof BlockDisplay ba && b instanceof BlockDisplay bb) return ba.getBlock().equals(bb.getBlock());
        return false;
    }

    /** What a display carries that other plugins may use: its scoreboard tags and persistent data keys not ours. */
    Set<String> data(Display d) {
        String ours = new NamespacedKey(plugin, "x").getNamespace();
        Set<String> out = new HashSet<>();
        for (String t : d.getScoreboardTags()) out.add("tag " + t);
        for (NamespacedKey k : d.getPersistentDataContainer().getKeys()) {
            if (!k.getNamespace().equals(ours)) out.add("data " + k);
        }
        return out;
    }

    /** A group found by a scan: the display that stays, the ones to remove, and how many are left alone. */
    record Group(Display keeper, List<Display> remove, int leftAlone) {}

    /** Find the clone groups within the radius of a spot (only nearby entities are looked at). */
    List<Group> scan(Location at, int radius) {
        World w = at.getWorld();
        double r2 = (double) radius * radius;
        List<Display> displays = new ArrayList<>();
        for (Entity e : w.getNearbyEntities(at, radius, radius, radius, Clones::candidate)) {
            if (e.getLocation().distanceSquared(at) <= r2) displays.add((Display) e);
        }
        displays.sort(Comparator.comparingInt(Entity::getEntityId));
        List<Pose> poses = new ArrayList<>(displays.size());
        for (Display d : displays) poses.add(Pose.of(d));
        List<Group> out = new ArrayList<>();
        for (List<Integer> g : group(poses, (i, j) -> sameLook(displays.get(i), displays.get(j)))) {
            Map<Integer, Set<String>> data = new HashMap<>();
            for (int i : g) data.put(i, data(displays.get(i)));
            int keep = keeper(g, i -> !displays.get(i).getPassengers().isEmpty(), data::get);
            List<Display> remove = new ArrayList<>();
            int alone = 0;
            for (int i : g) {
                if (i == keep) continue;
                if (removable(data.get(keep), data.get(i), !displays.get(i).getPassengers().isEmpty())) remove.add(displays.get(i));
                else alone++;
            }
            out.add(new Group(displays.get(keep), remove, alone));
        }
        return out;
    }

    /** `/tsentity removeclone [radius] [confirm] | undo` (a[0] is "removeclone"). */
    void command(Player p, String[] a) {
        if (a.length > 1 && a[1].equalsIgnoreCase("undo")) {
            undo(p);
            return;
        }
        int radius = DEFAULT_RADIUS;
        boolean confirm = false;
        for (int i = 1; i < a.length; i++) {
            if (a[i].equalsIgnoreCase("confirm")) confirm = true;
            else {
                try {
                    radius = Integer.parseInt(a[i]);
                } catch (NumberFormatException e) {
                    p.sendMessage(ChatColor.RED + "/tsentity removeclone [radius] [confirm]  |  /tsentity removeclone undo");
                    return;
                }
            }
        }
        radius = Math.max(1, Math.min(MAX_RADIUS, radius));
        List<Group> groups = scan(p.getLocation(), radius);
        int removable = 0, alone = 0;
        for (Group g : groups) {
            removable += g.remove().size();
            alone += g.leftAlone();
        }
        p.sendMessage(ChatColor.GOLD + "Clones" + ChatColor.GRAY + " within " + radius + " blocks: " + ChatColor.YELLOW
                + groups.size() + ChatColor.GRAY + " group(s) of the same prop in the same place, " + ChatColor.RED
                + removable + (confirm ? " removed" : " to remove") + ChatColor.GRAY
                + (alone > 0 ? ", " + alone + " left alone (they carry passengers, or tags or data the kept one lacks)" : "")
                + ".");
        int shown = 0;
        for (Group g : groups) {
            if (shown++ >= LISTED) {
                p.sendMessage(ChatColor.GRAY + " ... and " + (groups.size() - LISTED) + " more");
                break;
            }
            Location l = g.keeper().getLocation();
            p.sendMessage(ChatColor.YELLOW + " " + what(g.keeper()) + ChatColor.GRAY + " x" + (1 + g.remove().size() + g.leftAlone())
                    + String.format(Locale.ROOT, " at %.2f %.2f %.2f", l.getX(), l.getY(), l.getZ())
                    + (g.leftAlone() > 0 ? ChatColor.DARK_GRAY + " (" + g.leftAlone() + " left alone)" : ""));
        }
        if (!confirm) {
            if (removable == 0) return;
            List<Location> red = new ArrayList<>(), green = new ArrayList<>();
            for (Group g : groups) {
                green.add(middle(g.keeper()));
                for (Display d : g.remove()) red.add(middle(d).add(0, 0.9, 0));   // above the kept one's column
            }
            Markers.show(plugin, p, green, Color.fromRGB(80, 255, 120), 6);
            Markers.show(plugin, p, red, Color.fromRGB(255, 60, 60), 6);
            TextComponent go = new TextComponent(ChatColor.GRAY + "[" + ChatColor.RED + ChatColor.BOLD + "Remove"
                    + ChatColor.GRAY + "]");
            go.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/tsentity removeclone " + radius + " confirm"));
            go.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, new ComponentBuilder(
                    "Remove the clones (red; green ones stay); undo afterwards with /tsentity removeclone undo").create()));
            p.spigot().sendMessage(go);
            return;
        }
        if (removable == 0) return;
        // everything about each one is saved (memory and file) before any is removed
        List<Removed> removed = new ArrayList<>();
        List<Display> going = new ArrayList<>();
        int unsaved = 0;
        for (Group g : groups) {
            for (Display d : g.remove()) {
                EntitySnapshot snap = d.createSnapshot();
                if (snap == null) {             // can't be saved, so it couldn't be put back: left alone
                    unsaved++;
                    continue;
                }
                Location l = d.getLocation();
                Entity vehicle = d.getVehicle();
                removed.add(new Removed(l.getWorld().getUID(), l.getX(), l.getY(), l.getZ(), l.getYaw(), l.getPitch(),
                        vehicle == null ? null : vehicle.getUniqueId(), snap));
                going.add(d);
            }
        }
        if (!save(removed)) {
            p.sendMessage(ChatColor.RED + "Couldn't write " + undoFile.getName() + ", so nothing was removed (undo needs it).");
            return;
        }
        undo.clear();
        undo.addAll(removed);
        int n = 0;
        for (Display d : going) {
            d.remove();
            n++;
        }
        p.sendMessage(ChatColor.GREEN + "Removed " + n + " clone(s)." + (unsaved > 0 ? ChatColor.GRAY + " " + unsaved
                + " couldn't be saved for undo and were left alone." : ""));
        TextComponent u = new TextComponent(ChatColor.GRAY + "[" + ChatColor.GREEN + "Undo" + ChatColor.GRAY + "]");
        u.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/tsentity removeclone undo"));
        u.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, new ComponentBuilder("Put the removed clones back").create()));
        p.spigot().sendMessage(u);
    }

    /** What a display shows, for the list: its model (item displays) or block state. */
    private String what(Display d) {
        if (d instanceof ItemDisplay i) {
            String k = culling.modelKey(i.getItemStack());
            return k == null ? i.getItemStack().getType().name().toLowerCase(Locale.ROOT) : k;
        }
        return d instanceof BlockDisplay b ? b.getBlock().getAsString() : d.getType().name();
    }

    /** The middle of a display's model (where it's known), else its position: where its marker goes. */
    private Location middle(Display d) {
        Location l = d.getLocation();
        float[] b = culling.modelBox(d);
        return b == null ? l : l.clone().add((b[0] + b[3]) / 2, (b[1] + b[4]) / 2, (b[2] + b[5]) / 2);
    }

    // undo ----------------------------------------------------------------------------------------------------------

    /** A removed display: where it was, what it rode, and all of it (an entity snapshot). */
    record Removed(UUID world, double x, double y, double z, float yaw, float pitch, UUID vehicle, EntitySnapshot snapshot) {

        /** One line of the undo file: world, x, y, z, yaw, pitch, vehicle (or -), and the snapshot as base64 SNBT. */
        String line() {
            return world + "\t" + x + "\t" + y + "\t" + z + "\t" + yaw + "\t" + pitch + "\t" + (vehicle == null ? "-" : vehicle)
                    + "\t" + Base64.getEncoder().encodeToString(snapshot.getAsString().getBytes(StandardCharsets.UTF_8));
        }

        static Removed parse(String line) {
            String[] f = line.split("\t");
            String snbt = new String(Base64.getDecoder().decode(f[7]), StandardCharsets.UTF_8);
            return new Removed(UUID.fromString(f[0]), Double.parseDouble(f[1]), Double.parseDouble(f[2]),
                    Double.parseDouble(f[3]), Float.parseFloat(f[4]), Float.parseFloat(f[5]),
                    f[6].equals("-") ? null : UUID.fromString(f[6]), Bukkit.getEntityFactory().createEntitySnapshot(snbt));
        }
    }

    /** Write the run to the undo file before anything is removed. False when it can't be written. */
    private boolean save(List<Removed> removed) {
        try {
            plugin.getDataFolder().mkdirs();
            List<String> lines = new ArrayList<>();
            for (Removed r : removed) lines.add(r.line());
            Files.write(undoFile.toPath(), lines, StandardCharsets.UTF_8);
            return true;
        } catch (IOException | RuntimeException e) {
            plugin.getLogger().warning("removeclone: couldn't write " + undoFile + ": " + e.getMessage());
            return false;
        }
    }

    /** The last removal, from memory, or from the undo file after a restart. */
    private List<Removed> last() {
        if (!undo.isEmpty() || !undoFile.isFile()) return undo;
        List<Removed> out = new ArrayList<>();
        try {
            for (String line : Files.readAllLines(undoFile.toPath(), StandardCharsets.UTF_8)) {
                if (!line.isBlank()) out.add(Removed.parse(line));
            }
        } catch (IOException | RuntimeException e) {
            plugin.getLogger().warning("removeclone: couldn't read " + undoFile + ": " + e.getMessage());
        }
        return out;
    }

    /**
     * Put the last removal back: each display is created again from its snapshot at its place (its chunk is loaded
     * first), skipped by the automatic fit and the tint copy for a few ticks (it comes back with its own box and
     * colours, see Culling.restored), followed again if it was fitted, and put back on the entity it rode.
     */
    private void undo(Player p) {
        List<Removed> last = last();
        if (last.isEmpty()) {
            p.sendMessage(ChatColor.YELLOW + "Nothing to undo.");
            return;
        }
        int n = 0;
        List<UUID> back = new ArrayList<>();
        List<Removed> waiting = new ArrayList<>();          // in a world that isn't loaded: kept for a later undo
        for (Removed r : last) {
            World w = Bukkit.getWorld(r.world());
            if (w == null) {
                waiting.add(r);
                continue;
            }
            Location l = new Location(w, r.x(), r.y(), r.z(), r.yaw(), r.pitch());
            w.getChunkAt(l);                                     // loads it
            Entity e = r.snapshot().createEntity(l);
            Culling.restored.add(e.getUniqueId());               // before the spawn handlers' next-tick work runs
            back.add(e.getUniqueId());
            if (e instanceof Display d) culling.watchIfFitted(d);
            Entity vehicle = r.vehicle() == null ? null : Bukkit.getEntity(r.vehicle());
            if (vehicle != null && vehicle.isValid()) vehicle.addPassenger(e);
            n++;
        }
        Bukkit.getScheduler().runTaskLater(plugin, () -> back.forEach(Culling.restored::remove), 5);
        undo.clear();
        undo.addAll(waiting);
        if (waiting.isEmpty()) undoFile.delete();
        else save(waiting);
        p.sendMessage(ChatColor.GREEN + "Put back " + n + " display(s)." + (waiting.isEmpty() ? "" : ChatColor.GRAY + " "
                + waiting.size() + " are in a world that isn't loaded; undo again once it is."));
    }
}
