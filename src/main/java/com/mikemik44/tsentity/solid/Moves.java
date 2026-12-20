package com.mikemik44.tsentity.solid;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import com.mikemik44.tsentity.culling.Culling;

import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.ComponentBuilder;
import net.md_5.bungee.api.chat.HoverEvent;
import net.md_5.bungee.api.chat.TextComponent;

/**
 * Making a command's moves and putting them back ({@code /tsentity shift undo}, {@code /tsentity settle undo}). Each
 * command has its own instance and file.
 * <p>
 * The last run is kept, for the whole server (as /tsentity removeclone does), in memory and in
 * plugins/TSEntity/&lt;name&gt;-undo.txt, so undo still works after a restart; the next run replaces it. Undo puts back
 * position, transformation, culling box, view range and the fitted-for record, and leaves alone a display that was
 * edited since.
 */
public final class Moves {

    private final JavaPlugin plugin;
    private final Culling culling;
    private final String name;
    private final File file;
    private final NamespacedKey fittedFor;
    private final List<Entry> last = new ArrayList<>();

    /** @param name the subcommand ("shift"): names the undo file and the undo command */
    public Moves(JavaPlugin plugin, Culling culling, String name) {
        this.plugin = plugin;
        this.culling = culling;
        this.name = name;
        this.file = new File(plugin.getDataFolder(), name + "-undo.txt");
        this.fittedFor = new NamespacedKey(plugin, "fitted_for");
    }

    /**
     * One display before and after its move. {@code base}: not riding another display, so its own position counts (a
     * rider's follows its base). x y z and ax ay az: the entity before and after.
     */
    public record Entry(UUID id, boolean base, double x, double y, double z, float[] before, float width, float height,
                        float range, String fitted, double ax, double ay, double az, float[] after) {

        String line() {
            return id + "\t" + (base ? 1 : 0) + "\t" + x + "\t" + y + "\t" + z + "\t" + join(before) + "\t" + width + "\t"
                    + height + "\t" + range + "\t"
                    + (fitted == null ? "-" : Base64.getEncoder().encodeToString(fitted.getBytes(StandardCharsets.UTF_8)))
                    + "\t" + ax + "\t" + ay + "\t" + az + "\t" + join(after);
        }

        static Entry parse(String line) {
            String[] f = line.split("\t");
            return new Entry(UUID.fromString(f[0]), f[1].equals("1"), Double.parseDouble(f[2]), Double.parseDouble(f[3]),
                    Double.parseDouble(f[4]), split(f[5]), Float.parseFloat(f[6]), Float.parseFloat(f[7]), Float.parseFloat(f[8]),
                    f[9].equals("-") ? null : new String(Base64.getDecoder().decode(f[9]), StandardCharsets.UTF_8),
                    Double.parseDouble(f[10]), Double.parseDouble(f[11]), Double.parseDouble(f[12]), split(f[13]));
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

    /** A display as it is now, and as it will be: entity up by dy, transformation {@code after} (null: as it is). */
    public Entry entry(Display d, boolean base, double dy, float[] after) {
        return entry(d, base, 0, dy, 0, after);
    }

    /** The same, with the entity moved by dx, dy, dz. */
    public Entry entry(Display d, boolean base, double dx, double dy, double dz, float[] after) {
        Location l = d.getLocation();
        float[] now = floats(d.getTransformation());
        return new Entry(d.getUniqueId(), base, l.getX(), l.getY(), l.getZ(), now, d.getDisplayWidth(), d.getDisplayHeight(),
                d.getViewRange(), d.getPersistentDataContainer().get(fittedFor, PersistentDataType.STRING),
                l.getX() + dx, l.getY() + dy, l.getZ() + dz, after == null ? now : after);
    }

    /**
     * Remember these as the last run. Called before anything moves, so a crash halfway still leaves an undo; false (and
     * nothing should be moved) when the file can't be written.
     */
    public boolean remember(List<Entry> entries) {
        try {
            plugin.getDataFolder().mkdirs();
            List<String> lines = new ArrayList<>();
            for (Entry u : entries) lines.add(u.line());
            Files.write(file.toPath(), lines, StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            plugin.getLogger().warning(name + ": couldn't write " + file + ": " + e.getMessage());
            return false;
        }
        List<Entry> kept = List.copyOf(entries);
        last.clear();
        last.addAll(kept);
        return true;
    }

    /** Drop the last run: nothing came of it, so there is nothing to undo. */
    public void forget() {
        last.clear();
        file.delete();
    }

    /**
     * Give a display its new transformation and fit its culling box again, as a newly placed one is fitted.
     *
     * @param t   the new transformation (null: as it is)
     * @param far how far its model moved. A view range counts from the entity, as a share of 64 blocks, so one below 1
     *            (set by the wand or /tsentity cullrange) grows by far / 64, never past 1, to reach as far from the model
     *            as before; ranges of 1 and above are left alone
     */
    public Culling.Fit set(Display d, float[] t, double far) {
        if (t != null) d.setTransformation(transformation(t));
        float range = d.getViewRange();
        if (range > 0 && range < 1 && far > 0) d.setViewRange((float) Math.min(1.0, range + far / 64.0));
        return culling.refitInPlace(d);
    }

    /** Move a display without the client gliding it there. Its riders come along (a teleport repositions them). */
    public static boolean teleport(Display d, Location to) {
        int dur = d.getTeleportDuration();
        d.setTeleportDuration(0);
        boolean ok = d.teleport(to);
        d.setTeleportDuration(dur);
        return ok;
    }

    /** The clickable [Undo]. */
    public void offerUndo(Player p) {
        TextComponent u = new TextComponent(ChatColor.GRAY + "[" + ChatColor.RED + "Undo" + ChatColor.GRAY + "]");
        u.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/tsentity " + name + " undo"));
        u.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, new ComponentBuilder("Put it back as it was").create()));
        p.spigot().sendMessage(u);
    }

    /**
     * Put the last run back: bases first (with their riders), then every display's transformation, culling box, view
     * range and fitted-for record. One that isn't loaded stays in the list for a later undo.
     */
    public void undo(Player p) {
        List<Entry> todo = new ArrayList<>(last.isEmpty() ? read() : last);
        if (todo.isEmpty()) {
            p.sendMessage(ChatColor.YELLOW + "No " + name + " to undo.");
            return;
        }
        todo.sort(Comparator.comparing(u -> !u.base()));
        List<Entry> waiting = new ArrayList<>();
        int n = 0, edited = 0;
        String where = null;
        for (Entry u : todo) {
            if (!(Bukkit.getEntity(u.id()) instanceof Display d) || !d.isValid()) {
                waiting.add(u);
                continue;
            }
            Location l = d.getLocation();
            boolean same = same(floats(d.getTransformation()), u.after()) && (!u.base()
                    || (Math.abs(l.getX() - u.ax()) < 1e-6 && Math.abs(l.getY() - u.ay()) < 1e-6 && Math.abs(l.getZ() - u.az()) < 1e-6));
            if (!same) {
                edited++;
                continue;
            }
            if (u.base() && (Math.abs(l.getX() - u.x()) > 1e-9 || Math.abs(l.getY() - u.y()) > 1e-9 || Math.abs(l.getZ() - u.z()) > 1e-9)) {
                Location to = l.clone();
                to.set(u.x(), u.y(), u.z());
                teleport(d, to);
            }
            d.setTransformation(transformation(u.before()));
            d.setDisplayWidth(u.width());
            d.setDisplayHeight(u.height());
            d.setViewRange(u.range());
            if (u.fitted() == null) d.getPersistentDataContainer().remove(fittedFor);
            else d.getPersistentDataContainer().set(fittedFor, PersistentDataType.STRING, u.fitted());
            culling.watchIfFitted(d);
            if (where == null) where = Surroundings.where(d);
            n++;
        }
        last.clear();
        if (waiting.isEmpty()) file.delete();
        else remember(waiting);
        p.sendMessage(ChatColor.GREEN + "Put back " + n + " display(s)" + (where == null ? "" : " at " + where + (n > 1 ? " and around" : "")) + "."
                + (edited > 0 ? ChatColor.GRAY + " " + edited + " edited since, left as they are." : "")
                + (waiting.isEmpty() ? "" : ChatColor.GRAY + " " + waiting.size() + " not loaded; undo again near them."));
    }

    private List<Entry> read() {
        List<Entry> out = new ArrayList<>();
        if (!file.isFile()) return out;
        try {
            for (String line : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8)) {
                if (!line.isBlank()) out.add(Entry.parse(line));
            }
        } catch (IOException | RuntimeException e) {
            plugin.getLogger().warning(name + ": couldn't read " + file + ": " + e.getMessage());
        }
        return out;
    }

    // transformations as numbers -------------------------------------------------------------------------------------

    /** Translation (3), left rotation (4), scale (3), right rotation (4). */
    public static float[] floats(Transformation t) {
        Vector3f tr = t.getTranslation(), sc = t.getScale();
        Quaternionf l = t.getLeftRotation(), r = t.getRightRotation();
        return new float[] {tr.x, tr.y, tr.z, l.x, l.y, l.z, l.w, sc.x, sc.y, sc.z, r.x, r.y, r.z, r.w};
    }

    static Transformation transformation(float[] f) {
        return new Transformation(new Vector3f(f[0], f[1], f[2]), new Quaternionf(f[3], f[4], f[5], f[6]),
                new Vector3f(f[7], f[8], f[9]), new Quaternionf(f[10], f[11], f[12], f[13]));
    }

    /**
     * Whether two transformations are the same within 0.0001. Not bit for bit: a rotation can come back from a saved
     * chunk rescaled to length 1, and that isn't an edit. (q and -q are the same turn.)
     */
    public static boolean same(float[] a, float[] b) {
        for (int i : new int[] {0, 1, 2, 7, 8, 9}) if (Math.abs(a[i] - b[i]) > 1e-4) return false;
        return sameTurn(a, b, 3) && sameTurn(a, b, 10);
    }

    private static boolean sameTurn(float[] a, float[] b, int at) {
        Quaternionf p = new Quaternionf(a[at], a[at + 1], a[at + 2], a[at + 3]).normalize();
        Quaternionf q = new Quaternionf(b[at], b[at + 1], b[at + 2], b[at + 3]).normalize();
        if (p.dot(q) < 0) q.set(-q.x, -q.y, -q.z, -q.w);
        return Math.abs(p.x - q.x) <= 1e-4 && Math.abs(p.y - q.y) <= 1e-4 && Math.abs(p.z - q.z) <= 1e-4 && Math.abs(p.w - q.w) <= 1e-4;
    }
}
