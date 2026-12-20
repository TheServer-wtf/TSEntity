package com.mikemik44.tsentity;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.ZipFile;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.papermc.paper.datacomponent.DataComponentTypes;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Transformation;
import org.joml.Matrix4d;
import org.joml.Quaterniond;
import org.joml.Vector3d;

import com.mikemik44.tsentity.culling.Culling;
import com.mikemik44.tsentity.culling.Vanilla;

/**
 * /tsentity export [name] [radius] (1.5.0): a build made of block and item displays becomes one Java block model
 * (.json) to edit in Blockbench. Ported from the /bm export command of TheServer's BuilderMenu plugin (a developer's
 * request, 2026-10-31); what it draws and how is unchanged, only where it reads from and writes to is TSEntity's.
 * <p>
 * <b>Which displays.</b> In this order: the wand's selection, if the player has one (the selected display and its
 * whole stack, from the display it rides on up through every rider, as /tsentity fit takes it); else, with a radius,
 * every block and item display within it; else the cluster of displays joined to the one the player looks at (each
 * within {@link #LINK} blocks of another, from its drawn middle).
 * <p>
 * Each display is drawn the way the client draws it: the block's blockstate model (pack first, then vanilla) or the
 * item's item-definition model with its display-context transform, under the entity's yaw/pitch and its
 * transformation. Every cuboid element becomes one element of the export with its size and an Euler rotation
 * (26.x models take "rotation": {origin, x, y, z}, applied Z*Y*X, any angle). Faces keep their texture, UV, rotation
 * and tint index; the textures are listed once each under readable names ("oak_planks": "minecraft:block/oak_planks"),
 * the particle is the most used one, and every texture's PNG is copied next to the model so Blockbench shows it with
 * no pack loaded. Elements must sit within -16..32: a bigger build is scaled down to fit and its "display" scales it
 * back up (up to 4x). Billboarded displays (which turn to face the viewer in game) are drawn as placed.
 * <p>
 * Tints are baked in: a face with a tintindex gets the colour it shows in game (the item definition's tints from the
 * item's custom_model_data colours or dyed colour, else their defaults; vanilla's plains colours for grass, leaves,
 * water...) multiplied into a copy of its texture, &lt;ns&gt;:exported/&lt;name&gt;/&lt;texture&gt;_&lt;rrggbb&gt;,
 * with no tintindex.
 * <p>
 * Written to plugins/TSEntity/exports/&lt;name&gt;/: assets/&lt;ns&gt;/models/exported/&lt;name&gt;.json (+ an item
 * definition at assets/&lt;ns&gt;/items/exported/&lt;name&gt;.json and the textures under
 * assets/&lt;their ns&gt;/textures/), and a copy as &lt;name&gt;.json; &lt;ns&gt; is the config's export.namespace
 * (default tsentity).
 * <p>
 * <b>Where models and textures come from.</b> TSEntity's own packs (config "packs": folders, zips, and URL packs as
 * their downloaded copy), in their order, then the Minecraft client jar (config "export.client-jar", a .jar or a
 * folder holding its assets) for vanilla's. The first that has a file wins. Without a client jar the export still
 * works: vanilla blocks and items, and pack models built on a vanilla parent that holds their cubes (block/cube_all...),
 * are left out and listed; faces showing a vanilla texture keep its name, which Blockbench shows as missing; and
 * vanilla's block/block and item/generated display transforms come from {@link Vanilla}'s copies, as for culling.
 */
final class ModelExport {

    static final double LINK = 1.6;
    static final int MAX_DISPLAYS = 4000;
    /** The largest radius /tsentity export takes (blocks). */
    static final double MAX_RADIUS = 64;
    /** The longest export name (it is a folder and a file name). */
    static final int MAX_NAME = 64;
    /** export.namespace when the config sets none (or nothing usable). */
    static final String DEFAULT_NAMESPACE = "tsentity";

    private final JavaPlugin plugin;
    private final Culling culling;

    ModelExport(JavaPlugin plugin, Culling culling) {
        this.plugin = plugin;
        this.culling = culling;
    }

    // --- the command -----------------------------------------------------------------------------------------

    /** What /tsentity export was asked for: the export's name and radius (null: none), or why it can't run. */
    record Request(String name, Double radius, String error) { }

    /**
     * Reads /tsentity export [name] [radius] (a[0] is "export"). The name is lower-cased and anything but a-z, 0-9 and
     * _ becomes _; no name gives a dated one (build_YYYYMMDD_HHMMSS). A first argument that is only a number, with
     * nothing after it, is the radius: /tsentity export 8. The radius is in blocks, at most {@link #MAX_RADIUS}.
     */
    static Request parse(String[] a, LocalDateTime now) {
        String rawName = a.length > 1 ? a[1] : "";
        String rawRadius = a.length > 2 ? a[2] : null;
        if (a.length == 2 && number(a[1]) != null) {
            rawName = "";
            rawRadius = a[1];
        }
        Double radius = null;
        if (rawRadius != null) {
            Double r = number(rawRadius);
            if (r == null || r.isNaN() || r.isInfinite()) {
                return new Request(null, null, "Not a radius: " + rawRadius + " (a number of blocks, at most "
                        + (int) MAX_RADIUS + ")");
            }
            radius = Math.min(MAX_RADIUS, Math.abs(r));
        }
        return new Request(name(rawName, now), radius, null);
    }

    static Double number(String s) {
        try {
            return Double.parseDouble(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** The export's name: what was typed, made safe for a file name, or a dated one when nothing usable was typed. */
    static String name(String raw, LocalDateTime now) {
        String typed = raw.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "_");
        if (typed.length() > MAX_NAME) typed = typed.substring(0, MAX_NAME);
        return !typed.isBlank() ? typed       // nothing typed (/tsentity export alone): a dated name
                : "build_" + now.format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"));
    }

    /**
     * The namespace the export's model, item definition and tinted textures go in (config export.namespace):
     * lower-cased, anything but a-z, 0-9, _ . - becomes _; {@link #DEFAULT_NAMESPACE} when empty or only dots.
     */
    static String namespace(String configured) {
        String ns = configured == null ? "" : configured.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_.-]", "_");
        return ns.replace(".", "").isEmpty() ? DEFAULT_NAMESPACE : ns;
    }

    /** /tsentity export ... : {@code selection} is the wand's selection (null: none; empty: nothing it can export). */
    void command(Player p, String[] a, List<Display> selection) {
        if (a.length == 2 && a[1].equalsIgnoreCase(GET_VANILLA)) {
            getVanilla(p);
            return;
        }
        Request r = parse(a, LocalDateTime.now());
        if (r.error() != null) {
            p.sendMessage(Component.text(r.error(), NamedTextColor.RED));
            return;
        }
        export(p, r.name(), r.radius(), selection);
    }

    /** The word that fetches Minecraft's own models (no export can have this name: "-" isn't allowed in one). */
    static final String GET_VANILLA = "--vanilla";

    /** The client jar to read vanilla's models from: the config's, else the fetched one; null when there is none. */
    private File clientJar() {
        String set = plugin.getConfig().getString("export.client-jar", "");
        if (set != null && !set.isBlank()) return new File(set.trim());
        File f = VanillaJar.file(plugin.getDataFolder(), Bukkit.getMinecraftVersion());
        return f.isFile() ? f : null;
    }

    private volatile boolean fetching;

    /** /tsentity export --vanilla: download the client jar of the server's version from Mojang. */
    private void getVanilla(Player p) {
        if (!p.hasPermission(TSEntity.ADMIN_PERMISSION)) {
            p.sendMessage(Component.text("You don't have permission to use that.", NamedTextColor.RED));
            return;
        }
        File have = clientJar();
        if (have != null && have.exists()) {
            p.sendMessage(Component.text("Minecraft's own models are already here (" + have.getName() + ").", NamedTextColor.GRAY));
            return;
        }
        if (fetching) {
            p.sendMessage(Component.text("Already downloading them.", NamedTextColor.GRAY));
            return;
        }
        fetching = true;
        String version = Bukkit.getMinecraftVersion();
        File target = VanillaJar.file(plugin.getDataFolder(), version);
        p.sendMessage(Component.text("Downloading Minecraft " + version + "'s models from Mojang...", NamedTextColor.GRAY));
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            Component said;
            try {
                VanillaJar.fetch(VanillaJar.VERSIONS, version, target);
                said = Component.text(String.format(Locale.ROOT, "Done (%.0f MB). Vanilla blocks and items are exported from now on:"
                        + " run /tsentity export again.", target.length() / 1048576.0), NamedTextColor.GREEN);
            } catch (Exception ex) {
                plugin.getLogger().warning("export: couldn't download Minecraft's models: " + ex);
                said = Component.text("Couldn't download them: " + ex.getMessage() + ". You can also set export.client-jar in"
                        + " the config to a client jar you have.", NamedTextColor.RED);
            } finally {
                fetching = false;
            }
            Component c = said;
            Bukkit.getScheduler().runTask(plugin, () -> p.sendMessage(c));
        });
    }

    /** Said after an export that missed vanilla's models: how to get them, as a click for whoever may. */
    private static void offerVanilla(Player p) {
        if (!p.hasPermission(TSEntity.ADMIN_PERMISSION)) return;
        p.sendMessage(Component.text("Vanilla blocks and items need Minecraft's own models, which a server doesn't have. ", NamedTextColor.YELLOW)
                .append(Component.text("[Get them from Mojang]", NamedTextColor.AQUA)
                        .clickEvent(net.kyori.adventure.text.event.ClickEvent.runCommand("/tsentity export " + GET_VANILLA))
                        .hoverEvent(net.kyori.adventure.text.event.HoverEvent.showText(Component.text("Downloads Minecraft "
                                + Bukkit.getMinecraftVersion() + "'s client jar into plugins/TSEntity/vanilla (once)")))));
    }

    /** Tab completion after "export": earlier exports' names (to write over one) and radii. */
    List<String> tabs(String[] a) {
        List<String> out = new ArrayList<>();
        if (a.length == 2) {
            if (clientJar() == null) out.add(GET_VANILLA);
            File[] done = new File(plugin.getDataFolder(), "exports").listFiles(File::isDirectory);
            if (done != null) for (File f : done) out.add(f.getName());
            out.addAll(List.of("8", "16", "32"));
        } else if (a.length == 3 && number(a[1]) == null) {
            out.addAll(List.of("8", "16", "32", "64"));
        }
        return out;
    }

    // --- what's in the world (read on the main thread) -------------------------------------------------------

    /** One display, frozen: what it shows and where its model's 0..16 cube lands in the export (block units). */
    record Shot(boolean block, String what, String context, Matrix4d place, List<Integer> modelColours, Integer dyed) { }

    void export(Player p, String name, Double radius, List<Display> selection) {
        List<Display> ds;
        String from;
        if (selection != null) {
            if (selection.isEmpty()) {
                p.sendMessage(Component.text("The wand's selection has no block or item display to export (text displays"
                        + " can't be). /tsentity cancel clears it; then export the build you look at, or add a radius.",
                        NamedTextColor.GRAY));
                return;
            }
            ds = selection;
            from = "the wand's selection and its stack" + (radius != null
                    ? "; the radius is ignored while the wand has a selection, /tsentity cancel clears it" : "");
        } else if (radius != null) {
            ds = around(p, radius);
            from = "every display within " + blocks(radius) + " blocks";
        } else {
            ds = cluster(p);
            from = "the build joined to the display you look at";
        }
        if (ds.isEmpty()) {
            p.sendMessage(Component.text(radius != null ? "No block or item displays within " + blocks(radius) + " blocks"
                    : "Look at a block or item display of the build first (or add a radius: /tsentity export " + name + " 8)",
                    NamedTextColor.GRAY));
            return;
        }
        // origin: the block corner below/west/north of every display, so the model keeps its place on the grid
        double ox = Double.MAX_VALUE, oy = Double.MAX_VALUE, oz = Double.MAX_VALUE;
        for (Display d : ds) {
            Location l = d.getLocation();
            ox = Math.min(ox, l.getX()); oy = Math.min(oy, l.getY()); oz = Math.min(oz, l.getZ());
        }
        Vector3d origin = new Vector3d(Math.floor(ox), Math.floor(oy), Math.floor(oz));
        List<Shot> shots = new ArrayList<>();
        int billboarded = 0;
        for (Display d : ds) {
            shots.add(shot(d, origin));
            if (d.getBillboard() != Display.Billboard.FIXED) billboarded++;
        }
        p.sendMessage(Component.text("Exporting " + shots.size() + " displays (" + from + ") as " + name + ".json...",
                NamedTextColor.GRAY));
        File out = new File(plugin.getDataFolder(), "exports/" + name);
        String where = "plugins/" + plugin.getDataFolder().getName() + "/exports/" + name;
        String ns = namespace(plugin.getConfig().getString("export.namespace", DEFAULT_NAMESPACE));
        File jar = clientJar();
        List<File> packs = culling.models().packs();
        int facing = billboarded;
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            String msg;
            NamedTextColor colour = NamedTextColor.GREEN;
            boolean needsVanilla = jar == null && packs.stream().noneMatch(File::exists);
            try (Assets a = new Assets(packs, jar)) {
                Builder b = new Builder(a, name, ns);
                msg = b.build(shots, out, where);
                needsVanilla |= b.needsVanilla();
                if (b.elements.isEmpty()) colour = NamedTextColor.YELLOW;
                else if (facing > 0) msg += " (" + facing + " of the displays turn to face the viewer in game: drawn as placed)";
            } catch (Exception ex) {
                msg = "Export failed: " + ex.getMessage();
                colour = NamedTextColor.RED;
                plugin.getLogger().warning("export " + name + ": " + ex);
            }
            String m = msg;
            NamedTextColor c = colour;
            boolean offer = needsVanilla;
            Bukkit.getScheduler().runTask(plugin, () -> {
                p.sendMessage(Component.text(m, c));
                if (offer) offerVanilla(p);
            });
        });
    }

    static boolean shown(Object e) {
        return e instanceof BlockDisplay || e instanceof ItemDisplay;
    }

    List<Display> around(Player p, double r) {
        List<Display> out = new ArrayList<>();
        for (var e : p.getWorld().getNearbyEntities(p.getLocation(), r, r, r, ModelExport::shown))
            if (e.getLocation().distance(p.getLocation()) <= r) out.add((Display) e);
        return out;
    }

    /** The displays joined to the one in sight: each within LINK blocks (from its drawn middle) of another. */
    List<Display> cluster(Player p) {
        Display start = inSight(p, 12);
        if (start == null) return List.of();
        List<Display> out = new ArrayList<>();
        Set<java.util.UUID> seen = new HashSet<>();
        ArrayDeque<Display> todo = new ArrayDeque<>(List.of(start));
        seen.add(start.getUniqueId());
        while (!todo.isEmpty() && out.size() < MAX_DISPLAYS) {
            Display d = todo.poll();
            out.add(d);
            Location mid = middle(d);
            for (var e : d.getWorld().getNearbyEntities(mid, LINK + 2, LINK + 2, LINK + 2, ModelExport::shown)) {
                if (seen.contains(e.getUniqueId()) || middle((Display) e).distance(mid) > LINK) continue;
                seen.add(e.getUniqueId());
                todo.add((Display) e);
            }
        }
        return out;
    }

    static Location middle(Display d) {
        var t = d.getTransformation().getTranslation();
        Location l = d.getLocation().add(t.x(), t.y(), t.z());
        return d instanceof BlockDisplay ? l.add(0.5, 0.5, 0.5) : l;
    }

    static Display inSight(Player p, double range) {
        Location eye = p.getEyeLocation();
        org.bukkit.util.Vector dir = eye.getDirection().normalize();
        Display best = null;
        double bestScore = Double.MAX_VALUE;
        for (var e : p.getWorld().getNearbyEntities(eye, range + 1, range + 1, range + 1, ModelExport::shown)) {
            Display d = (Display) e;
            org.bukkit.util.Vector to = middle(d).toVector().subtract(eye.toVector());
            double along = to.dot(dir);
            if (along <= 0 || along > range) continue;
            var sc = d.getTransformation().getScale();
            double size = Math.max(0.5, 0.6 * Math.max(sc.x(), Math.max(sc.y(), sc.z())));
            double off = to.clone().subtract(dir.clone().multiply(along)).length();
            if (off > size) continue;
            double score = off / size + along * 0.02;
            if (score < bestScore) { best = d; bestScore = score; }
        }
        return best;
    }

    /** Where a display's model cube goes, relative to the export's origin (see {@link #place}). */
    static Shot shot(Display d, Vector3d origin) {
        Location l = d.getLocation();
        Matrix4d m = place(l.getX() - origin.x, l.getY() - origin.y, l.getZ() - origin.z, l.getYaw(), l.getPitch(),
                d.getTransformation());
        if (d instanceof BlockDisplay b) return new Shot(true, b.getBlock().getAsString(), null, m, List.of(), null);
        ItemDisplay i = (ItemDisplay) d;
        var it = i.getItemStack();
        var key = it.getData(DataComponentTypes.ITEM_MODEL);
        String id = key != null ? key.asString() : it.getType().getKey().asString();
        var cmd = it.getData(DataComponentTypes.CUSTOM_MODEL_DATA);
        List<Integer> colours = cmd == null ? List.of() : cmd.colors().stream().map(org.bukkit.Color::asRGB).toList();
        var dyed = it.getData(DataComponentTypes.DYED_COLOR);
        return new Shot(false, id, i.getItemDisplayTransform().name().toLowerCase(Locale.ROOT), m, colours,
                dyed == null ? null : dyed.color().asRGB());
    }

    /**
     * The client's own order for a display at (x, y, z) from the export's origin: the entity's yaw/pitch, then the
     * transformation's translation, left rotation, scale and right rotation. A block display draws its block's 0..1
     * cube in this frame; an item display then turns half a turn and applies its display context (see Builder.item).
     */
    static Matrix4d place(double x, double y, double z, float yaw, float pitch, Transformation t) {
        Matrix4d m = new Matrix4d().translation(x, y, z)
                .rotateY(Math.toRadians(-yaw)).rotateX(Math.toRadians(pitch));
        var tr = t.getTranslation();
        var lr = t.getLeftRotation();
        var sc = t.getScale();
        var rr = t.getRightRotation();
        return m.translate(tr.x(), tr.y(), tr.z())
                .rotate(new Quaterniond(lr.x(), lr.y(), lr.z(), lr.w()))
                .scale(sc.x(), sc.y(), sc.z())
                .rotate(new Quaterniond(rr.x(), rr.y(), rr.z(), rr.w()));
    }

    // --- assets ----------------------------------------------------------------------------------------------

    /**
     * TSEntity's packs (folders and zips, in their order), then the client jar (a .jar, or a folder holding its
     * assets): the first one holding a path wins, so the packs override vanilla. Sources that don't exist (a URL pack
     * not downloaded yet) are passed over.
     */
    static final class Assets implements AutoCloseable {
        /** Each source: a pack folder (File) or an open zip (ZipFile). */
        final List<Object> sources = new ArrayList<>();
        final Map<String, JsonObject> cache = new HashMap<>();
        /** True when the client jar was opened: vanilla's block states, models and textures can be read. */
        final boolean vanilla;
        /** What couldn't be opened, for the chat result. */
        final List<String> problems = new ArrayList<>();

        Assets(List<File> packs, File clientJar) throws IOException {
            for (File f : packs) open(f, "pack");
            if (clientJar == null) {
                vanilla = false;
            } else if (!clientJar.exists()) {
                vanilla = false;
                problems.add("export.client-jar not found (" + clientJar.getPath() + ")");
            } else {
                vanilla = open(clientJar, "export.client-jar");
            }
            if (sources.isEmpty()) {
                close();
                throw new IOException("nothing to read models from: add your resource pack to packs: in plugins/TSEntity/"
                        + "config.yml (a URL pack may still be downloading), and/or set export.client-jar for vanilla's");
            }
        }

        private boolean open(File f, String what) {
            if (f.isDirectory()) {
                sources.add(f);
                return true;
            }
            if (!f.isFile()) return false;
            try {
                sources.add(new ZipFile(f));
                return true;
            } catch (IOException ex) {
                problems.add(what + " " + f.getName() + " can't be read (" + ex.getMessage() + ")");
                return false;
            }
        }

        byte[] bytes(String path) {
            for (Object s : sources) {
                if (s instanceof File dir) {
                    File f = new File(dir, path);
                    if (!f.isFile()) continue;
                    try {
                        return Files.readAllBytes(f.toPath());
                    } catch (IOException ex) {
                        return null;
                    }
                }
                ZipFile z = (ZipFile) s;
                var e = z.getEntry(path);
                if (e == null) continue;
                try (var in = z.getInputStream(e)) {
                    return in.readAllBytes();
                } catch (IOException ex) {
                    return null;
                }
            }
            return null;
        }

        JsonObject json(String path) {
            if (cache.containsKey(path)) return cache.get(path);
            byte[] b = bytes(path);
            JsonObject o = null;
            if (b != null) {
                try {
                    o = JsonParser.parseString(new String(b, StandardCharsets.UTF_8)).getAsJsonObject();
                } catch (Exception ignored) { }
            }
            cache.put(path, o);
            return o;
        }

        @Override
        public void close() throws IOException {
            for (Object s : sources) if (s instanceof ZipFile z) z.close();
        }
    }

    static String[] id(String s) {
        int c = s.indexOf(':');
        return c < 0 ? new String[] {"minecraft", s} : new String[] {s.substring(0, c), s.substring(c + 1)};
    }

    static String full(String s) {
        String[] i = id(s);
        return i[0] + ":" + i[1];
    }

    static boolean isVanilla(String s) {
        return id(s)[0].equals("minecraft");
    }

    /** A resource id that is safe as a path under the export's folder (Minecraft's own characters, no "..", no "/x"). */
    static boolean safeId(String s) {
        String[] i = id(s);
        return i[0].matches("[a-z0-9_.-]+") && i[1].matches("[a-z0-9_./-]+") && !i[0].matches("\\.+")
                && !i[1].startsWith("/") && List.of(i[1].split("/")).stream().noneMatch(p -> p.equals("..") || p.equals("."));
    }

    // --- building the model (off the main thread) ------------------------------------------------------------

    static final class Builder {
        /** Why a display was left out: its vanilla block state, item definition or model needs the client jar. */
        static final String NEEDS_JAR = "vanilla: needs Minecraft's own models";
        /** Why a display was left out: the client draws it in code (chests, heads, banners...), there is no model. */
        static final String BY_CODE = "drawn by code, no model";
        /** Why a texture wasn't copied: it is vanilla's and there is no client jar. */
        static final String TEXTURE_NEEDS_JAR = "vanilla: needs Minecraft's own models";
        /** Displays showing these draw nothing (anchors other entities ride on): left out, not drawn. */
        static final Set<String> AIR = Set.of("air", "cave_air", "void_air");
        /** How many names the chat result lists per reason. */
        static final int LISTED = 12;

        final Assets a;
        final String name;
        final String ns;
        final List<JsonObject> elements = new ArrayList<>();
        final Map<String, Integer> uses = new TreeMap<>();
        /** Displays left out: block or item id -> how many, and why (the first reason seen). */
        final Map<String, Integer> skipped = new TreeMap<>();
        final Map<String, String> why = new HashMap<>();
        final Map<String, Object[]> tinted = new LinkedHashMap<>();   // baked texture id -> {source texture, rgb}
        /** Textures no source has (their faces stay, Blockbench shows its missing texture): id -> why. */
        final Map<String, String> missing = new TreeMap<>();
        int mirrored = 0;
        /** Why the last add() drew nothing (null: it drew, or no reason known). */
        String problem;

        Builder(Assets a, String name, String ns) {
            this.a = a;
            this.name = name;
            this.ns = ns;
        }

        void skip(String what, String reason) {
            skipped.merge(what, 1, Integer::sum);
            why.putIfAbsent(what, reason);
        }

        /** The texture a face shows with its tint baked in: a new texture id, made once per texture and colour. */
        String tinted(String tex, int rgb) {
            String baked = bakedName(ns, name, tex, rgb);
            tinted.putIfAbsent(baked, new Object[] {tex, rgb & 0xFFFFFF});
            return baked;
        }

        /** &lt;ns&gt;:exported/&lt;export&gt;/&lt;texture's file name&gt;_&lt;rrggbb&gt;. */
        static String bakedName(String ns, String export, String tex, int rgb) {
            String[] parts = id(tex)[1].split("/");
            return ns + ":exported/" + export + "/" + parts[parts.length - 1] + String.format("_%06x", rgb & 0xFFFFFF);
        }

        /** Vanilla's block colours where a block display has no biome to ask: the plains ones. */
        static Integer blockTint(String block) {
            String b = id(block)[1];
            if (b.equals("birch_leaves")) return 0x80A755;
            if (b.equals("spruce_leaves")) return 0x619961;
            if (b.endsWith("_leaves") && !b.startsWith("cherry") && !b.startsWith("azalea") && !b.startsWith("flowering")
                    && !b.startsWith("pale")) return 0x77AB2F;
            if (b.equals("vine")) return 0x77AB2F;
            if (List.of("grass_block", "short_grass", "tall_grass", "fern", "large_fern", "potted_fern", "sugar_cane",
                    "bush").contains(b)) return 0x91BD59;
            if (List.of("water", "water_cauldron", "bubble_column").contains(b)) return 0x3F76E4;
            if (b.equals("lily_pad")) return 0x208030;
            return null;
        }

        /** One tint source of an item definition, for this item: its own colour, else the source's default. */
        static Integer tintOf(JsonObject src, Shot s) {
            String type = src.has("type") ? full(src.get("type").getAsString()) : "";
            switch (type) {
                case "minecraft:constant" -> { return colour(src.get("value")); }
                case "minecraft:custom_model_data" -> {
                    int i = src.has("index") ? src.get("index").getAsInt() : 0;
                    if (i < s.modelColours().size()) return s.modelColours().get(i);
                }
                case "minecraft:dye" -> { if (s.dyed() != null) return s.dyed(); }
                case "minecraft:grass" -> { return 0x91BD59; }
                default -> { }
            }
            return src.has("default") ? colour(src.get("default")) : null;
        }

        /** A colour as an item definition writes it: an int (A)RGB, or [r, g, b] from 0 to 1. */
        static Integer colour(JsonElement e) {
            if (e == null) return null;
            if (e.isJsonPrimitive()) return e.getAsInt() & 0xFFFFFF;
            if (e.isJsonArray() && e.getAsJsonArray().size() >= 3) {
                JsonArray a = e.getAsJsonArray();
                int r = (int) Math.round(a.get(0).getAsDouble() * 255), g = (int) Math.round(a.get(1).getAsDouble() * 255),
                        b = (int) Math.round(a.get(2).getAsDouble() * 255);
                return (Math.max(0, Math.min(255, r)) << 16) | (Math.max(0, Math.min(255, g)) << 8) | Math.max(0, Math.min(255, b));
            }
            return null;
        }

        /**
         * A model with its parents followed: textures (child first), the nearest elements and display. {@code missing}:
         * the model the chain stopped at because no source has it (null when the chain was complete).
         */
        record Model(Map<String, String> textures, JsonArray elements, Map<String, JsonObject> display, boolean generated,
                     String missing) { }

        Model model(String ref) {
            Map<String, String> tex = new LinkedHashMap<>();
            Map<String, JsonObject> display = new HashMap<>();
            JsonArray els = null;
            boolean generated = false;
            String missing = null;
            String cur = ref;
            for (int guard = 0; cur != null && guard < 40; guard++) {
                if (cur.endsWith("builtin/generated")) { generated = true; break; }
                if (cur.contains("builtin/")) break;
                String[] i = id(cur);
                JsonObject m = a.json("assets/" + i[0] + "/models/" + i[1] + ".json");
                if (m == null) {
                    // no client jar: vanilla's two display parents from TSEntity's own copies (Vanilla), as culling uses
                    if (!a.vanilla && i[0].equals("minecraft") && STAND_INS.contains(i[1])) generated = standIn(i[1], display);
                    else missing = full(cur);
                    break;
                }
                if (m.has("textures"))
                    for (var e : m.getAsJsonObject("textures").entrySet())
                        if (e.getValue().isJsonPrimitive()) tex.putIfAbsent(e.getKey(), e.getValue().getAsString());
                        else if (e.getValue().isJsonObject() && e.getValue().getAsJsonObject().has("sprite"))
                            tex.putIfAbsent(e.getKey(), e.getValue().getAsJsonObject().get("sprite").getAsString());
                if (els == null && m.has("elements")) els = m.getAsJsonArray("elements");
                if (m.has("display"))
                    for (var e : m.getAsJsonObject("display").entrySet())
                        display.putIfAbsent(e.getKey(), e.getValue().getAsJsonObject());
                cur = m.has("parent") ? m.get("parent").getAsString() : null;
            }
            return new Model(tex, els, display, generated, missing);
        }

        /** The vanilla parents {@link #standIn} knows without the client jar. */
        static final Set<String> STAND_INS = Set.of("block/block", "item/generated", "item/handheld");

        /**
         * Without the client jar: vanilla's block/block (display transforms only; it has no cubes) and item/generated /
         * item/handheld (a flat sprite; handheld only differs in the hands, which are left to the model's own) from
         * {@link Vanilla}.
         *
         * @return true for a flat sprite (builtin/generated)
         */
        static boolean standIn(String path, Map<String, JsonObject> display) {
            switch (path) {
                case "block/block" -> Vanilla.BLOCK_BLOCK.forEach(display::putIfAbsent);
                case "item/generated" -> Vanilla.ITEM_GENERATED.forEach(display::putIfAbsent);
                case "item/handheld" -> Vanilla.ITEM_GENERATED.forEach((k, v) -> {
                    if (!k.contains("person_")) display.putIfAbsent(k, v);
                });
                default -> { return false; }
            }
            return !path.equals("block/block");
        }

        static String texture(Map<String, String> tex, String ref) {
            for (int guard = 0; ref != null && ref.startsWith("#") && guard < 20; guard++) ref = tex.get(ref.substring(1));
            return ref == null || ref.startsWith("#") ? null : full(ref);
        }

        /**
         * Texture keys for the model's "textures": each texture's file name, made unique with its folder, then a
         * number ("oak_planks", "item_oak_planks", "oak_planks_2").
         */
        static Map<String, String> textureKeys(Collection<String> ids) {
            Map<String, String> key = new LinkedHashMap<>();
            Set<String> taken = new HashSet<>();
            for (String t : ids) {
                String[] parts = id(t)[1].split("/");
                String k = parts[parts.length - 1];
                if (taken.contains(k) && parts.length > 1) k = parts[parts.length - 2] + "_" + k;
                for (int n = 2; taken.contains(k); n++) k = parts[parts.length - 1] + "_" + n;
                taken.add(k);
                key.put(t, k);
            }
            return key;
        }

        /** Draws every shot, writes the files under {@code out} and returns the chat result ({@code where}: out's name). */
        String build(List<Shot> shots, File out, String where) throws IOException {
            for (Shot s : shots) {
                String what = s.block() && s.what().contains("[") ? s.what().substring(0, s.what().indexOf('[')) : s.what();
                if (isVanilla(what) && AIR.contains(id(what)[1])) skip(full(what), "shows nothing");
                else if (s.block()) block(s);
                else item(s);
            }
            if (elements.isEmpty()) return "Nothing to export: none of those " + shots.size()
                    + " displays has model elements" + leftOut() + problems() + ".";
            Map<String, String> key = textureKeys(uses.keySet());
            for (JsonObject el : elements)
                for (var f : el.getAsJsonObject("faces").entrySet()) {
                    JsonObject face = f.getValue().getAsJsonObject();
                    face.addProperty("texture", "#" + key.get(face.get("texture").getAsString()));
                }
            double scale = fit();
            JsonObject textures = new JsonObject();
            String particle = uses.entrySet().stream().max(Map.Entry.comparingByValue()).get().getKey();
            textures.addProperty("particle", particle);
            for (var e : key.entrySet()) textures.addProperty(e.getValue(), e.getKey());
            JsonObject root = new JsonObject();
            root.addProperty("credit", "Exported by TSEntity from " + shots.size() + " displays");
            root.add("textures", textures);
            JsonArray arr = new JsonArray();
            elements.forEach(arr::add);
            root.add("elements", arr);
            if (scale != 1) {
                JsonObject display = new JsonObject();
                double up = Math.min(4, 1 / scale);
                for (String ctx : List.of("fixed", "ground", "head", "gui", "thirdperson_righthand", "firstperson_righthand")) {
                    JsonObject c = new JsonObject();
                    JsonArray sc = new JsonArray();
                    for (int k = 0; k < 3; k++) sc.add(round(up));
                    c.add("scale", sc);
                    display.add(ctx, c);
                }
                root.add("display", display);
            }
            String json = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root);
            write(out, "assets/" + ns + "/models/exported/" + name + ".json", json.getBytes(StandardCharsets.UTF_8));
            write(out, name + ".json", json.getBytes(StandardCharsets.UTF_8));
            write(out, "assets/" + ns + "/items/exported/" + name + ".json", ("{\n  \"model\": {\n    \"type\": "
                    + "\"minecraft:model\",\n    \"model\": \"" + ns + ":exported/" + name + "\"\n  }\n}\n")
                    .getBytes(StandardCharsets.UTF_8));
            int copied = 0;
            int baked = 0;
            for (String t : uses.keySet()) {
                Object[] job = tinted.get(t);
                String source = job != null ? (String) job[0] : t;
                if (!safeId(source) || !safeId(t)) {
                    missing.put(source, "not a valid texture name");
                    continue;
                }
                String[] i = id(t);
                String path = "assets/" + i[0] + "/textures/" + i[1] + ".png";
                String[] si = id(source);
                String spath = "assets/" + si[0] + "/textures/" + si[1] + ".png";
                byte[] src = a.bytes(spath);
                if (src == null) {
                    missing.put(source, isVanilla(source) && !a.vanilla ? TEXTURE_NEEDS_JAR
                            : a.vanilla ? "not in the packs or the client jar" : "not in the packs");
                    continue;
                }
                byte[] meta = a.bytes(spath + ".mcmeta");
                if (job != null) {
                    write(out, path, multiply(src, (Integer) job[1]));
                    baked++;
                } else {
                    write(out, path, src);
                    copied++;
                }
                if (meta != null) write(out, path + ".mcmeta", meta);
            }
            StringBuilder sb = new StringBuilder("Exported " + name + ".json: " + elements.size() + " elements, "
                    + uses.size() + " textures (" + copied + " copied, " + baked + " tinted) from " + shots.size() + " displays");
            if (scale != 1) sb.append("; scaled to ").append(round(scale)).append("x to fit, its display scales it back");
            if (mirrored > 0) sb.append("; ").append(mirrored).append(" mirrored parts drawn unmirrored");
            sb.append(leftOut());
            if (!missing.isEmpty()) {
                sb.append("; textures not found (Blockbench shows them as missing): ").append(listed(missing));
            }
            sb.append(problems());
            sb.append(". In ").append(where).append(" (open assets/").append(ns).append("/models/exported/").append(name)
                    .append(".json in Blockbench)");
            return sb.toString();
        }

        /** "; left out: a x2, b (why); c (why)", or "" when nothing was. */
        String leftOut() {
            if (skipped.isEmpty()) return "";
            Map<String, String> named = new TreeMap<>();
            for (var e : skipped.entrySet()) named.put(e.getKey() + (e.getValue() > 1 ? " x" + e.getValue() : ""), why.get(e.getKey()));
            return "; left out: " + listed(named);
        }

        /** Whether anything was left out, or stayed without its texture, for want of vanilla's own files. */
        boolean needsVanilla() {
            return !a.vanilla && (why.values().stream().anyMatch(w -> w.contains("needs Minecraft's own models"))
                    || missing.containsValue(TEXTURE_NEEDS_JAR));
        }

        String problems() {
            return a.problems.isEmpty() ? "" : "; " + String.join("; ", a.problems);
        }

        /** Names grouped by why: "a, b (why); c (other why)", at most LISTED names per reason. */
        static String listed(Map<String, String> whyOf) {
            Map<String, List<String>> by = new TreeMap<>();
            for (var e : whyOf.entrySet()) by.computeIfAbsent(e.getValue(), k -> new ArrayList<>()).add(e.getKey());
            List<String> parts = new ArrayList<>();
            for (var e : by.entrySet()) {
                List<String> names = e.getValue();
                String shown = String.join(", ", names.subList(0, Math.min(LISTED, names.size())))
                        + (names.size() > LISTED ? " and " + (names.size() - LISTED) + " more" : "");
                parts.add(shown + " (" + e.getKey() + ")");
            }
            return String.join("; ", parts);
        }

        /** A texture with a colour multiplied in, the way the game tints it (alpha untouched). */
        static byte[] multiply(byte[] png, int rgb) throws IOException {
            var img = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(png));
            if (img == null) throw new IOException("not a PNG");
            var outImg = new java.awt.image.BufferedImage(img.getWidth(), img.getHeight(), java.awt.image.BufferedImage.TYPE_INT_ARGB);
            int tr = rgb >> 16 & 255, tg = rgb >> 8 & 255, tb = rgb & 255;
            for (int y = 0; y < img.getHeight(); y++)
                for (int x = 0; x < img.getWidth(); x++) {
                    int c = img.getRGB(x, y);
                    int r = (c >> 16 & 255) * tr / 255, g = (c >> 8 & 255) * tg / 255, b = (c & 255) * tb / 255;
                    outImg.setRGB(x, y, (c & 0xFF000000) | r << 16 | g << 8 | b);
                }
            var bytes = new java.io.ByteArrayOutputStream();
            javax.imageio.ImageIO.write(outImg, "png", bytes);
            return bytes.toByteArray();
        }

        /** Writes a file under the export's folder; a path that would leave it is refused. */
        static void write(File root, String rel, byte[] b) throws IOException {
            File f = new File(root, rel);
            String base = root.getCanonicalPath() + File.separator;
            if (!f.getCanonicalPath().startsWith(base)) throw new IOException("refused to write outside the export: " + rel);
            f.getParentFile().mkdirs();
            Files.write(f.toPath(), b);
        }

        // block displays: the blockstate's variant or multipart models, each turned by its x/y around the middle
        void block(Shot s) {
            String st = s.what();
            int br = st.indexOf('[');
            String block = br < 0 ? st : st.substring(0, br);
            Map<String, String> props = new HashMap<>();
            if (br >= 0)
                for (String kv : st.substring(br + 1, st.length() - 1).split(","))
                    if (kv.contains("=")) props.put(kv.substring(0, kv.indexOf('=')), kv.substring(kv.indexOf('=') + 1));
            String[] i = id(block);
            JsonObject bs = a.json("assets/" + i[0] + "/blockstates/" + i[1] + ".json");
            if (bs == null) {
                skip(full(block), isVanilla(block) && !a.vanilla ? NEEDS_JAR : "no block state file found");
                return;
            }
            List<JsonObject> parts = new ArrayList<>();
            if (bs.has("variants")) {
                for (var e : bs.getAsJsonObject("variants").entrySet())
                    if (matches(e.getKey(), props)) { parts.add(first(e.getValue())); break; }
            }
            if (bs.has("multipart"))
                for (JsonElement el : bs.getAsJsonArray("multipart")) {
                    JsonObject part = el.getAsJsonObject();
                    if (!part.has("when") || when(part.getAsJsonObject("when"), props)) parts.add(first(part.get("apply")));
                }
            int before = elements.size();
            problem = null;
            for (JsonObject v : parts) {
                int x = v.has("x") ? v.get("x").getAsInt() : 0, y = v.has("y") ? v.get("y").getAsInt() : 0;
                Matrix4d m = new Matrix4d(s.place()).translate(0.5, 0.5, 0.5)
                        .rotateY(Math.toRadians(-y)).rotateX(Math.toRadians(-x)).translate(-0.5, -0.5, -0.5).scale(1 / 16.0);
                Integer tint = blockTint(block);
                add(model(v.get("model").getAsString()), m, slot -> tint);
            }
            if (elements.size() == before) skip(full(block), problem != null ? problem : BY_CODE);
        }

        static JsonObject first(JsonElement e) {
            return e.isJsonArray() ? e.getAsJsonArray().get(0).getAsJsonObject() : e.getAsJsonObject();
        }

        static boolean matches(String key, Map<String, String> props) {
            if (key.isEmpty()) return true;
            for (String kv : key.split(",")) {
                int eq = kv.indexOf('=');
                if (eq < 0 || !kv.substring(eq + 1).equals(props.get(kv.substring(0, eq)))) return false;
            }
            return true;
        }

        static boolean when(JsonObject w, Map<String, String> props) {
            if (w.has("OR")) {
                for (JsonElement e : w.getAsJsonArray("OR")) if (when(e.getAsJsonObject(), props)) return true;
                return false;
            }
            if (w.has("AND")) {
                for (JsonElement e : w.getAsJsonArray("AND")) if (!when(e.getAsJsonObject(), props)) return false;
                return true;
            }
            for (var e : w.entrySet()) {
                String have = props.get(e.getKey());
                if (have == null || !List.of(e.getValue().getAsString().split("\\|")).contains(have)) return false;
            }
            return true;
        }

        // item displays: the item definition's model(s), turned half a turn, its display context, centred
        void item(Shot s) {
            String[] i = id(s.what());
            JsonObject def = a.json("assets/" + i[0] + "/items/" + i[1] + ".json");
            if (def == null) {
                skip(full(s.what()), isVanilla(s.what()) && !a.vanilla ? NEEDS_JAR : "no item definition found");
                return;
            }
            List<Ref> models = new ArrayList<>();
            if (def.has("model")) models(def.getAsJsonObject("model"), models);
            int before = elements.size();
            problem = null;
            for (Ref ref : models) {
                Model m = model(ref.model());
                Matrix4d mat = new Matrix4d(s.place()).rotateY(Math.PI);
                JsonObject ctx = m.display().get(s.context());
                if (ctx == null && s.context().endsWith("lefthand")) ctx = m.display().get(s.context().replace("left", "right"));
                if (ctx != null && !s.context().equals("none")) {
                    double[] t = vec(ctx, "translation", 0), r = vec(ctx, "rotation", 0), sc = vec(ctx, "scale", 1);
                    mat.translate(clamp(t[0] / 16, 5), clamp(t[1] / 16, 5), clamp(t[2] / 16, 5))
                            .rotateXYZ(Math.toRadians(r[0]), Math.toRadians(r[1]), Math.toRadians(r[2]))
                            .scale(clamp(sc[0], 4), clamp(sc[1], 4), clamp(sc[2], 4));
                }
                mat.translate(-0.5, -0.5, -0.5).scale(1 / 16.0);
                JsonArray tints = ref.tints();
                add(m, mat, slot -> tints == null || slot >= tints.size() || !tints.get(slot).isJsonObject() ? null
                        : tintOf(tints.get(slot).getAsJsonObject(), s));
            }
            if (elements.size() == before) skip(full(s.what()), problem != null ? problem : BY_CODE);
        }

        /** One model an item definition draws, with that entry's tint sources. */
        record Ref(String model, JsonArray tints) { }

        /** The models an item definition draws in its plain state: composites all, the rest their fallback. */
        static void models(JsonObject m, List<Ref> out) {
            String type = m.has("type") ? full(m.get("type").getAsString()) : "minecraft:model";
            switch (type) {
                case "minecraft:model" -> {
                    if (m.has("model")) out.add(new Ref(m.get("model").getAsString(), m.has("tints") ? m.getAsJsonArray("tints") : null));
                }
                case "minecraft:composite" -> { for (JsonElement e : m.getAsJsonArray("models")) models(e.getAsJsonObject(), out); }
                case "minecraft:condition" -> models(m.getAsJsonObject("on_false"), out);
                case "minecraft:select" -> {
                    if (m.has("fallback")) models(m.getAsJsonObject("fallback"), out);
                    else if (m.has("cases") && !m.getAsJsonArray("cases").isEmpty())
                        models(m.getAsJsonArray("cases").get(0).getAsJsonObject().getAsJsonObject("model"), out);
                }
                case "minecraft:range_dispatch" -> {
                    if (m.has("fallback")) models(m.getAsJsonObject("fallback"), out);
                    else if (m.has("entries") && !m.getAsJsonArray("entries").isEmpty())
                        models(m.getAsJsonArray("entries").get(0).getAsJsonObject().getAsJsonObject("model"), out);
                }
                default -> { }      // special (chests, heads, banners...) and empty: drawn by code, nothing to copy
            }
        }

        static double[] vec(JsonObject o, String k, double dflt) {
            if (!o.has(k)) return new double[] {dflt, dflt, dflt};
            JsonArray a = o.getAsJsonArray(k);
            return new double[] {a.get(0).getAsDouble(), a.get(1).getAsDouble(), a.get(2).getAsDouble()};
        }

        static double clamp(double v, double lim) {
            return Math.max(-lim, Math.min(lim, v));
        }

        /** One model's elements under matrix m (model units in, block units out), into the export; tintOf gives a
         *  tint slot's colour (null: keep the tintindex). */
        void add(Model m, Matrix4d place, java.util.function.IntFunction<Integer> tintOf) {
            JsonArray els = m.elements();
            if (els == null && m.generated()) els = generated(m.textures());
            if (els == null) {
                if (m.missing() != null) {
                    problem = isVanilla(m.missing()) && !a.vanilla
                            ? "built on vanilla's " + m.missing() + ": needs Minecraft's own models"
                            : "model " + m.missing() + " not found";
                }
                return;
            }
            for (JsonElement je : els) {
                JsonObject el = je.getAsJsonObject();
                double[] from = arr(el.getAsJsonArray("from")), to = arr(el.getAsJsonArray("to"));
                Matrix4d f = new Matrix4d().scale(16).mul(place).mul(elementMatrix(el));
                Vector3d c = f.transformPosition(new Vector3d((from[0] + to[0]) / 2, (from[1] + to[1]) / 2, (from[2] + to[2]) / 2));
                Vector3d cx = f.transformDirection(new Vector3d(1, 0, 0)), cy = f.transformDirection(new Vector3d(0, 1, 0)),
                        cz = f.transformDirection(new Vector3d(0, 0, 1));
                double sx = cx.length(), sy = cy.length(), sz = cz.length();
                if (sx < 1e-9 || sy < 1e-9 || sz < 1e-9) continue;
                Vector3d r1 = new Vector3d(cx).normalize();
                Vector3d r2 = new Vector3d(cy).sub(new Vector3d(r1).mul(r1.dot(cy))).normalize();
                Vector3d r3 = new Vector3d(r1).cross(r2);
                if (r3.dot(cz) < 0) mirrored++;
                double hx = (to[0] - from[0]) / 2 * sx, hy = (to[1] - from[1]) / 2 * sy, hz = (to[2] - from[2]) / 2 * sz;
                JsonObject out = new JsonObject();
                out.add("from", jarr(c.x - hx, c.y - hy, c.z - hz));
                out.add("to", jarr(c.x + hx, c.y + hy, c.z + hz));
                // R = Rz * Ry * Rx (how 26.x applies "x", "y", "z")
                double b = Math.asin(clamp(-r1.z, 1)), ax, gz;
                if (Math.abs(Math.cos(b)) > 1e-6) {
                    ax = Math.atan2(r2.z, r3.z);
                    gz = Math.atan2(r1.y, r1.x);
                } else {
                    ax = Math.atan2(-r3.y, r2.y);
                    gz = 0;
                }
                double dx = Math.toDegrees(ax), dy = Math.toDegrees(b), dz = Math.toDegrees(gz);
                // the same turn has a second set of angles (x+180, 180-y, z+180): keep the smaller, so a half turn
                // reads y 180 rather than x 180, z 180
                double ex = wrap(dx + 180), ey = wrap(180 - dy), ez = wrap(dz + 180);
                if (Math.abs(ex) + Math.abs(ey) + Math.abs(ez) < Math.abs(dx) + Math.abs(dy) + Math.abs(dz) - 1e-6) {
                    dx = ex; dy = ey; dz = ez;
                }
                if (Math.abs(dx) > 1e-4 || Math.abs(dy) > 1e-4 || Math.abs(dz) > 1e-4) {
                    JsonObject rot = new JsonObject();
                    rot.add("origin", jarr(c.x, c.y, c.z));
                    rot.addProperty("x", round(dx));
                    rot.addProperty("y", round(dy));
                    rot.addProperty("z", round(dz));
                    out.add("rotation", rot);
                }
                if (el.has("shade")) out.add("shade", el.get("shade"));
                if (el.has("light_emission")) out.add("light_emission", el.get("light_emission"));
                JsonObject faces = new JsonObject();
                for (var fe : el.getAsJsonObject("faces").entrySet()) {
                    JsonObject src = fe.getValue().getAsJsonObject();
                    String tex = texture(m.textures(), src.get("texture").getAsString());
                    if (tex == null) continue;
                    JsonObject face = new JsonObject();
                    face.add("uv", src.has("uv") ? src.get("uv") : uv(fe.getKey(), from, to));
                    Integer rgb = src.has("tintindex") ? tintOf.apply(src.get("tintindex").getAsInt()) : null;
                    if (rgb != null) tex = tinted(tex, rgb);
                    face.addProperty("texture", tex);
                    if (src.has("rotation")) face.add("rotation", src.get("rotation"));
                    if (src.has("tintindex") && rgb == null) face.add("tintindex", src.get("tintindex"));
                    faces.add(fe.getKey(), face);
                    uses.merge(tex, 1, Integer::sum);
                }
                if (faces.isEmpty()) continue;
                out.add("faces", faces);
                elements.add(out);
            }
        }

        /** An element's own rotation (old axis/angle with rescale, or 26.x x/y/z) around its origin, model units. */
        static Matrix4d elementMatrix(JsonObject el) {
            Matrix4d m = new Matrix4d();
            if (!el.has("rotation")) return m;
            JsonObject r = el.getAsJsonObject("rotation");
            double[] o = r.has("origin") ? arr(r.getAsJsonArray("origin")) : new double[] {8, 8, 8};
            Matrix4d rot = new Matrix4d();
            if (r.has("axis")) {
                double ang = Math.toRadians(r.get("angle").getAsDouble());
                switch (r.get("axis").getAsString()) {
                    case "x" -> rot.rotationX(ang);
                    case "y" -> rot.rotationY(ang);
                    default -> rot.rotationZ(ang);
                }
            } else {
                rot.rotationZYX(Math.toRadians(num(r, "z")), Math.toRadians(num(r, "y")), Math.toRadians(num(r, "x")));
            }
            if (r.has("rescale") && r.get("rescale").getAsBoolean()) {
                double[] f = new double[3];
                for (int k = 0; k < 3; k++) {
                    Vector3d v = rot.transformDirection(new Vector3d(k == 0 ? 1 : 0, k == 1 ? 1 : 0, k == 2 ? 1 : 0));
                    f[k] = 1 / Math.max(Math.abs(v.x), Math.max(Math.abs(v.y), Math.abs(v.z)));
                }
                rot.scale(f[0], f[1], f[2]);
            }
            return m.translation(o[0], o[1], o[2]).mul(rot).translate(-o[0], -o[1], -o[2]);
        }

        /** An angle in degrees, in (-180, 180]. */
        static double wrap(double d) {
            d = ((d % 360) + 360) % 360;
            return d > 180 ? d - 360 : d;
        }

        static double num(JsonObject o, String k) {
            return o.has(k) ? o.get(k).getAsDouble() : 0;
        }

        /** The UV the client gives a face that names none, from the element's own box. */
        static JsonArray uv(String face, double[] f, double[] t) {
            return switch (face) {
                case "down" -> jarr(f[0], 16 - t[2], t[0], 16 - f[2]);
                case "up" -> jarr(f[0], f[2], t[0], t[2]);
                case "north" -> jarr(16 - t[0], 16 - t[1], 16 - f[0], 16 - f[1]);
                case "south" -> jarr(f[0], 16 - t[1], t[0], 16 - f[1]);
                case "west" -> jarr(f[2], 16 - t[1], t[2], 16 - f[1]);
                default -> jarr(16 - t[2], 16 - t[1], 16 - f[2], 16 - f[1]);
            };
        }

        /** A flat item (builtin/generated): its layers as thin panes, front and back. */
        static JsonArray generated(Map<String, String> tex) {
            JsonArray out = new JsonArray();
            for (int layer = 0; tex.containsKey("layer" + layer); layer++) {
                JsonObject el = new JsonObject();
                double z = 7.5 - layer * 0.01;
                el.add("from", jarr(0, 0, z));
                el.add("to", jarr(16, 16, 16 - z));
                JsonObject faces = new JsonObject();
                for (String side : List.of("north", "south")) {
                    JsonObject f = new JsonObject();
                    f.add("uv", side.equals("south") ? jarr(0, 0, 16, 16) : jarr(16, 0, 0, 16));
                    f.addProperty("texture", "#layer" + layer);
                    f.addProperty("tintindex", layer);
                    faces.add(side, f);
                }
                el.add("faces", faces);
                out.add(el);
            }
            return out;
        }

        /** Elements must sit within -16..32: shift by whole blocks when the build spans 48 or less, else scale. */
        double fit() {
            double[] lo = {Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE}, hi = {-Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
            for (JsonObject el : elements) {
                double[] f = arr(el.getAsJsonArray("from")), t = arr(el.getAsJsonArray("to"));
                for (int k = 0; k < 3; k++) {
                    lo[k] = Math.min(lo[k], Math.min(f[k], t[k]));
                    hi[k] = Math.max(hi[k], Math.max(f[k], t[k]));
                }
            }
            double span = Math.max(hi[0] - lo[0], Math.max(hi[1] - lo[1], hi[2] - lo[2]));
            double scale = span > 48 ? 48 / span : 1;
            double[] shift = new double[3];
            for (int k = 0; k < 3; k++) {
                if (scale == 1) {
                    double s = -Math.floor(lo[k] / 16) * 16;          // lowest part in the first block
                    if (hi[k] + s > 32) s -= 16;                        // or one block lower
                    if (lo[k] + s < -16 || hi[k] + s > 32) s = 8 - (lo[k] + hi[k]) / 2;
                    shift[k] = s;
                } else {
                    shift[k] = 8 - (lo[k] + hi[k]) / 2 * scale;        // centred, scaled about the origin
                }
            }
            for (JsonObject el : elements) {
                el.add("from", moved(el.getAsJsonArray("from"), scale, shift));
                el.add("to", moved(el.getAsJsonArray("to"), scale, shift));
                if (el.has("rotation")) {
                    JsonObject r = el.getAsJsonObject("rotation");
                    r.add("origin", moved(r.getAsJsonArray("origin"), scale, shift));
                }
            }
            return scale;
        }

        static JsonArray moved(JsonArray a, double scale, double[] shift) {
            double[] v = arr(a);
            return jarr(v[0] * scale + shift[0], v[1] * scale + shift[1], v[2] * scale + shift[2]);
        }

        static double[] arr(JsonArray a) {
            return new double[] {a.get(0).getAsDouble(), a.get(1).getAsDouble(), a.get(2).getAsDouble()};
        }

        static JsonArray jarr(double... v) {
            JsonArray a = new JsonArray();
            for (double d : v) a.add(round(d));
            return a;
        }
    }

    static double round(double v) {
        double r = Math.round(v * 10000) / 10000.0;
        return r == 0 ? 0 : r;      // no -0.0
    }

    /** A distance for chat: "8", "12.5". */
    static String blocks(double v) {
        double r = round(v);
        return r == Math.rint(r) ? String.valueOf((long) r) : String.valueOf(r);
    }
}
