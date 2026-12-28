package com.mikemik44.tsentity.culling;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.google.gson.JsonObject;
import io.papermc.paper.datacomponent.DataComponentTypes;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.Bed;
import org.bukkit.block.data.type.Door;
import org.bukkit.block.data.type.Fence;
import org.bukkit.block.data.type.Gate;
import org.bukkit.block.data.type.GlassPane;
import org.bukkit.block.data.type.Slab;
import org.bukkit.block.data.type.Snow;
import org.bukkit.block.data.type.Stairs;
import org.bukkit.block.data.type.TrapDoor;
import org.bukkit.block.data.type.Wall;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Fits displays' culling boxes (display width / height) to what they draw. A display's box is square from above,
 * centred on the entity, and runs from its feet up `height` blocks; with both at 0 it's never culled, which is what
 * costs frames with many props. The plugin works out the drawn shape, puts it through the same transforms the client
 * does and sets the smallest box that holds every corner:
 * <ul>
 *   <li>item displays with a model in the resource packs: the model read from the packs, through the model's display
 *       transform for the display's context, the entity's transformation and its yaw/pitch;</li>
 *   <li>item displays showing a plain vanilla item (no item definition in the packs, since 1.4.0): a stand-in shape
 *       from {@link Vanilla} (a block and/or a flat sprite through vanilla's block/block and item/generated
 *       transforms), in contexts NONE and FIXED;</li>
 *   <li>block displays (since 1.4.0): the block's shape ({@link #blockCorners}), which a block display draws from its
 *       corner (0..1 from the entity, not centred like an item), through the transformation and yaw/pitch.</li>
 * </ul>
 * All three go through the same {@link #fit} and box rules ({@link #size}), and the same automatic path: new
 * displays are fitted on spawn, fitted ones are refitted when their look changes, and /tsentity fit, near and look
 * fit them on request.
 */
public final class Culling implements Listener {

    final JavaPlugin plugin;

    public Culling(JavaPlugin plugin) {
        this.plugin = plugin;
    }


    /**
     * The client pads every entity's culling box by this much on every side before it checks the screen
     * (`inflate(0.5)`), so a display's real box is width + 1 across and runs from 0.5 below it to height + 0.5 above
     * it. The developer's rule: a 3-wide model needs width 2.
     */
    public static final float PAD = 0.5f;
    /** Width or height 0 means "never cull": the smallest size that still culls (developer: 0.0001). */
    public static final float MIN = 0.0001f;

    /** The `/tsentity` subcommands this part answers. */
    public static final List<String> SUBCOMMANDS = List.of("look", "near", "center", "centre", "fit", "ignore", "feet",
            "report", "reload");

    /** What a fit found: the box, and anything the box can't cover. */
    public record Fit(float width, float height, float below, float centerX, float centerZ, String model, List<String> notes,
               String detail) {}

    /**
     * Displays another part just placed exactly where they belong (frame conversion): their first fit only sizes the
     * box, it never centres or shifts them.
     */
    public static final java.util.Set<java.util.UUID> placedExactly = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * Displays put back exactly as they were (/tsentity removeclone undo): their spawn must not fit, centre, shift or
     * recolour them, since they come back with their old box and look. The restoring part removes them again a few
     * ticks later.
     */
    public static final java.util.Set<java.util.UUID> restored = java.util.concurrent.ConcurrentHashMap.newKeySet();

    Models models;
    /** On a display this plugin looks after: what it was last fitted for. A change in it means fit again. */
    NamespacedKey fittedFor;
    /** On a display made from an item frame (Frames): the frame it was, so it can be put back or corrected. */
    NamespacedKey fromFrame;

    /** The pack reader (item definitions, models, tints). */
    public Models models() {
        return models;
    }

    /** Called from TSEntity's onEnable (after its saveDefaultConfig). */
    public void enable() {
        load();
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        fittedFor = new NamespacedKey(plugin, "fitted_for");
        fromFrame = new NamespacedKey(plugin, "from_frame");
        // editors (Axiom, Display Entity Editor) place a display first and scale/turn/retexture it after: follow along.
        // Phase 9 perf: no more full scans of every display in every world twice a second (0.9 ms a tick with 32k
        // displays loaded): fitted displays are watched (loaded chunks only), recent ones every 10 ticks, the rest a
        // slice per tick within a time budget.
        Bukkit.getScheduler().runTaskTimer(plugin, this::refitChanged, 20, 1);
        Bukkit.getScheduler().runTask(plugin, this::watchLoaded);
        long every = Math.max(0, plugin.getConfig().getLong("pack-refresh-minutes", 30)) * 60 * 20;
        if (every > 0) Bukkit.getScheduler().runTaskTimer(plugin, () -> refreshPacks(null), every, every);
    }

    /** What decides a display's box: its item, mode, billboard, rotation and transformation. */
    static String signature(ItemDisplay d) {
        ItemStack item = d.getItemStack();
        return (item == null ? "" : item.getType() + String.valueOf(item.getData(DataComponentTypes.ITEM_MODEL))
                + item.getData(DataComponentTypes.CUSTOM_MODEL_DATA)) + "|" + look(d);
    }

    /** The signature without the item: mode, billboard, rotation and transformation. */
    static String look(ItemDisplay d) {
        Location l = d.getLocation();
        return d.getItemDisplayTransform() + "|" + d.getBillboard() + "|" + l.getYaw() + "|" + l.getPitch() + "|" + d.getTransformation();
    }

    /**
     * What decides any fitted display's box: {@link #signature(ItemDisplay)} for item displays (unchanged, so boxes
     * fitted by earlier versions aren't all refitted), for block displays their block state and look.
     */
    public static String signatureOf(Display d) {
        if (d instanceof ItemDisplay i) return signature(i);
        return d instanceof BlockDisplay b ? "block:" + b.getBlock().getAsString() + "|" + lookOf(b) : "";
    }

    /** The signature without what is drawn (item or block): for an item display {@link #look(ItemDisplay)}. */
    static String lookOf(Display d) {
        if (d instanceof ItemDisplay i) return look(i);
        Location l = d.getLocation();
        return d.getBillboard() + "|" + l.getYaw() + "|" + l.getPitch() + "|" + d.getTransformation();
    }

    /** The displays this part fits: item displays and block displays (not text). */
    static boolean fittable(Entity e) {
        return e instanceof ItemDisplay || e instanceof BlockDisplay;
    }

    /** Fit again every display this plugin fitted whose look has changed since. Ones it never fitted are left alone. */
    /**
     * Fitted displays in loaded chunks (the ones refitChanged follows). Filled from chunk entity loads, the start-up
     * scan and every fit; emptied on unload. Recently fitted or loaded ones (an editor still at work) are "hot".
     */
    private final java.util.Set<java.util.UUID> watched = new java.util.LinkedHashSet<>();
    private final java.util.Map<java.util.UUID, Long> hot = new java.util.HashMap<>();
    private java.util.Iterator<java.util.UUID> cursor = java.util.Collections.emptyIterator();
    private long tick;
    /** How long a display stays hot (ticks) and the per-tick budget for the slow round (nanoseconds). */
    static final long HOT_TICKS = 20 * 60, BUDGET_NS = 250_000;

    void watch(Display d) {
        if (watched.add(d.getUniqueId()) || !hot.containsKey(d.getUniqueId())) hot.put(d.getUniqueId(), tick + HOT_TICKS);
    }

    /** Follow a display that came back with a fitted box (/tsentity removeclone undo), as if its chunk had loaded. */
    public void watchIfFitted(Display d) {
        if (fittable(d) && d.getPersistentDataContainer().has(fittedFor, PersistentDataType.STRING)) watched.add(d.getUniqueId());
    }

    /** Once at start: what is already loaded (spawn chunks, forceloaded test areas). */
    void watchLoaded() {
        for (World w : Bukkit.getWorlds())
            for (Display d : w.getEntitiesByClass(Display.class))
                if (fittable(d) && d.getPersistentDataContainer().has(fittedFor, PersistentDataType.STRING)) watched.add(d.getUniqueId());
    }

    @EventHandler
    public void onLoad(org.bukkit.event.world.EntitiesLoadEvent e) {
        for (Entity en : e.getEntities())
            if (fittable(en) && en.getPersistentDataContainer().has(fittedFor, PersistentDataType.STRING))
                watched.add(en.getUniqueId());
    }

    @EventHandler
    public void onUnload(org.bukkit.event.world.EntitiesUnloadEvent e) {
        for (Entity en : e.getEntities()) {
            if (watched.remove(en.getUniqueId())) cursor = java.util.Collections.emptyIterator();
            hot.remove(en.getUniqueId());
        }
    }

    /**
     * Every tick: hot displays every 10 ticks; the rest in a round over the watch list, as many as fit in the budget.
     * A display whose signature changed is fitted again (see check).
     */
    void refitChanged() {
        tick++;
        if (!plugin.getConfig().getBoolean("auto", true)) return;
        if (tick % 10 == 0) {
            for (var it = hot.entrySet().iterator(); it.hasNext(); ) {
                var h = it.next();
                if (h.getValue() < tick) { it.remove(); continue; }
                if (Bukkit.getEntity(h.getKey()) instanceof Display d && fittable(d) && d.isValid()) check(d);
            }
        }
        long until = System.nanoTime() + BUDGET_NS;
        int n = 0;
        while (System.nanoTime() < until && n < watched.size()) {
            if (!cursor.hasNext()) cursor = new java.util.ArrayList<>(watched).iterator();
            if (!cursor.hasNext()) return;
            java.util.UUID u = cursor.next();
            n++;
            if (Bukkit.getEntity(u) instanceof Display d && fittable(d) && d.isValid()) check(d);
            else watched.remove(u);
        }
    }

    private void check(Display d) {
        String was = d.getPersistentDataContainer().get(fittedFor, PersistentDataType.STRING);
        if (was != null && !was.equals(signatureOf(d))) {
            // made from an item frame (/tsentity frames, or corrected by TSUpdater update13): it is placed to draw
            // exactly what the frame drew, so a refit only sizes its box. Centring with `stay` would move the model
            // off the frame's look, and shifting would move the entity into another block (another light level)
            if (d.getPersistentDataContainer().has(fromFrame, PersistentDataType.STRING)) {
                apply(d, false, false, true);
                return;
            }
            // only its item changed (a door swinging open, a sink filling: a plugin showing another model): the
            // entity moves to the new model, as when placed, so nothing shifts on screen (2026-11-01: with
            // `stay` the model jumped by the difference between the two models' middles). A rescale or a turn
            // keeps the entity and centres the model on it.
            boolean onlyItem = was.endsWith("|" + lookOf(d));
            apply(d, plugin.getConfig().getBoolean("shift-below", false), plugin.getConfig().getBoolean("shift-sideways", false),
                    !onlyItem);
        }
    }

    /**
     * Read the config and the packs. A pack is a folder, a .zip, or a URL (for a pack hosted online): a URL is
     * downloaded in the background to the plugin's folder and read from there; until the first download finishes
     * (or when it fails) the last downloaded copy is used.
     */
    void load() {
        load(null);
    }

    void load(CommandSender tell) {
        plugin.reloadConfig();
        List<File> packs = new ArrayList<>();
        List<String> urls = new ArrayList<>();
        for (String p : plugin.getConfig().getStringList("packs")) {
            if (p.startsWith("http://") || p.startsWith("https://")) {
                urls.add(p);
                packs.add(cached(p));
                continue;
            }
            File f = new File(p);
            if (!f.exists()) plugin.getLogger().warning("pack not found: " + p);
            packs.add(f);
        }
        models = new Models(packs);
        generation++;
        blockShapes.clear();
        vanillaItems.clear();
        if (!urls.isEmpty()) download(urls, tell);
    }

    /** Where a URL's pack is kept: plugins/TSEntity/packs/<hash of the URL>.zip. */
    File cached(String url) {
        return new File(new File(plugin.getDataFolder(), "packs"), Integer.toHexString(url.hashCode()) + ".zip");
    }

    /**
     * Fetch the URL packs off the main thread (redirects, as file hosts' download links use, are followed). A new copy
     * replaces the old one only once it's complete and is a zip; then the models are read again on the main thread.
     */
    void download(List<String> urls, CommandSender tell) {
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            java.net.http.HttpClient http = java.net.http.HttpClient.newBuilder()
                    .followRedirects(java.net.http.HttpClient.Redirect.ALWAYS)
                    .connectTimeout(java.time.Duration.ofSeconds(20)).build();
            List<String> results = new ArrayList<>();
            boolean changed = false;
            for (String url : urls) {
                File target = cached(url);
                File part = new File(target.getPath() + ".part");
                try {
                    target.getParentFile().mkdirs();
                    var req = java.net.http.HttpRequest.newBuilder(java.net.URI.create(url))
                            .timeout(java.time.Duration.ofMinutes(5)).GET().build();
                    var res = http.send(req, java.net.http.HttpResponse.BodyHandlers.ofFile(part.toPath()));
                    if (res.statusCode() != 200) throw new java.io.IOException("HTTP " + res.statusCode());
                    try (var z = new java.util.zip.ZipFile(part)) {
                        if (z.getEntry("pack.mcmeta") == null && z.stream().noneMatch(e -> e.getName().endsWith("/pack.mcmeta"))) {
                            throw new java.io.IOException("not a resource pack (no pack.mcmeta)");
                        }
                    }
                    java.nio.file.Files.move(part.toPath(), target.toPath(),
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    changed = true;
                    results.add(String.format(Locale.ROOT, "pack downloaded (%.1f MB)", target.length() / 1048576.0));
                } catch (Exception e) {
                    part.delete();
                    results.add("pack download failed (" + e.getMessage() + ")"
                            + (target.isFile() ? ", using the last copy" : ", no copy yet"));
                }
            }
            boolean reread = changed;
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (reread) {
                    generation++;
                    models.clear();
                    blockShapes.clear();
                    vanillaItems.clear();
                }
                for (String r : results) {
                    plugin.getLogger().info(r);
                    if (tell != null) tell.sendMessage(Component.text(r, NamedTextColor.YELLOW));
                }
            });
        });
    }

    /** Fetch the URL packs again now (/tsentity reload, and every pack-refresh-minutes). */
    void refreshPacks(CommandSender tell) {
        List<String> urls = plugin.getConfig().getStringList("packs").stream()
                .filter(p -> p.startsWith("http://") || p.startsWith("https://")).toList();
        if (!urls.isEmpty()) download(urls, tell);
    }

    // automatic -----------------------------------------------------------------------------------------------------

    /** New displays only (summoned, placed, spawned by a plugin): ones loading in with their chunk are left as they are. */
    @EventHandler
    public void onSpawn(EntitySpawnEvent ev) {
        if (!plugin.getConfig().getBoolean("auto", true)) return;
        // block displays (1.4.0): sized only, never moved (see apply), unless fit-block-displays is off
        if (ev.getEntity() instanceof BlockDisplay b) {
            if (!plugin.getConfig().getBoolean("fit-block-displays", true)) return;
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (!b.isValid() || restored.contains(b.getUniqueId())) return;
                if (plugin.getConfig().getBoolean("keep-manual", false) && (b.getDisplayWidth() != 0 || b.getDisplayHeight() != 0)) return;
                apply(b);
            });
            return;
        }
        if (!(ev.getEntity() instanceof ItemDisplay d)) return;
        // next tick: a summon or a plugin may still be filling in the item and transformation
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!d.isValid() || restored.contains(d.getUniqueId())) return;
            // converted from an item frame: never shifted down, but centred unless center-frames is off (2026-11-06:
            // centring off by default, except for what was originally an item frame). Centring moves the entity and
            // the model back by the same amount, so the prop doesn't move; it is only done while the entity stays in
            // the frame's block, because a display is lit by the block it stands in, as the frame was
            if (placedExactly.remove(d.getUniqueId())) {
                apply(d, false, plugin.getConfig().getBoolean("center-frames", true) && centresInItsBlock(d));
                return;
            }
            if (plugin.getConfig().getBoolean("keep-manual", false) && (d.getDisplayWidth() != 0 || d.getDisplayHeight() != 0)) return;
            apply(d);
        });
    }

    /** True when centring the display (moving it sideways onto its model's middle) keeps it in the block it's in. */
    private boolean centresInItsBlock(Display d) {
        Fit f = fit(d);
        if (f == null) return false;
        Location l = d.getLocation();
        return Math.floor(l.getX() + f.centerX()) == Math.floor(l.getX())
                && Math.floor(l.getZ() + f.centerZ()) == Math.floor(l.getZ());
    }

    /**
     * Fit one display (item or block display). Null when nothing is known about what it draws: an item no pack has a
     * model for and no vanilla stand-in covers, a block drawn by the client's code (see {@link Vanilla.BlockKind}),
     * a text display.
     */
    public Fit apply(Display d) {
        return apply(d, plugin.getConfig().getBoolean("shift-below", false), plugin.getConfig().getBoolean("shift-sideways", false));
    }

    /**
     * Fit one display; with `shift`, a model hanging below the entity is fixed first: the entity moves down by the
     * overhang and its transformation lifts the model back up by the same amount, so it looks the same but now sits
     * on top of the entity, where the box can reach it. Block displays are only sized, never shifted or centred.
     */
    public Fit apply(Display d, boolean shift, boolean center) {
        return apply(d, shift, center, false);
    }

    /**
     * `stay`: the entity keeps its place and only the model moves to be centred on it. Used after an edit (rescale,
     * turn), so the model grows or shrinks around where it was instead of drifting toward its origin (the developer's ask);
     * on placement the entity moves to the model instead, so nothing shifts on screen.
     */
    Fit apply(Display d, boolean shift, boolean center, boolean stay) {
        Fit f = fit(d);
        if (f == null) return null;
        // a passenger sits where its vehicle puts it: it can't be moved, so it's never centred or shifted. A block
        // display is never moved either: builders line its corner up with the grid, and it is lit by the block it's in
        if (!(d instanceof ItemDisplay) || ignored(d) || d.isInsideVehicle()) { shift = false; center = false; }
        // sideways: the box is a square around the entity, so a model off to one side makes it wider than the model.
        // Move the entity to the model's middle and the model back by the same amount (in the entity's own turned frame)
        if (center && Math.hypot(f.centerX(), f.centerZ()) > 0.01 && Math.abs(d.getLocation().getPitch()) < 0.01) {
            Vector3f local = new Vector3f(f.centerX(), 0, f.centerZ())
                    .rotate(new Quaternionf().rotationY(rad(d.getLocation().getYaw())));
            Transformation t = d.getTransformation();
            d.setTransformation(new Transformation(new Vector3f(t.getTranslation()).sub(local),
                    t.getLeftRotation(), t.getScale(), t.getRightRotation()));
            if (!stay) move(d, f.centerX(), 0, f.centerZ());
            f = fit(d);
            if (f == null) return null;
        }
        if (shift && f.below() > 0.01 && Math.abs(d.getLocation().getPitch()) < 0.01) {
            Transformation t = d.getTransformation();
            Vector3f lifted = new Vector3f(t.getTranslation()).add(0, f.below(), 0);
            d.setTransformation(new Transformation(lifted, t.getLeftRotation(), t.getScale(), t.getRightRotation()));
            move(d, 0, -f.below(), 0);
            f = fit(d);
            if (f == null) return null;
        }
        d.setDisplayWidth(f.width());
        d.setDisplayHeight(f.height());
        d.getPersistentDataContainer().set(fittedFor, PersistentDataType.STRING, signatureOf(d));
        watch(d);                                   // followed from now on (hot for a minute: editors at work)
        return f;
    }

    /** The item model id an item shows: its item_model component, else minecraft:&lt;its type&gt;. */
    public static String itemId(ItemStack item) {
        Key key = item.getData(DataComponentTypes.ITEM_MODEL);
        return key != null ? key.asString() : "minecraft:" + item.getType().getKey().getKey();
    }

    /** An item's custom model data as the packs' item definitions read it (floats, flags, strings). */
    static Models.Cmd cmd(ItemStack item) {
        var data = item.getData(DataComponentTypes.CUSTOM_MODEL_DATA);
        return data == null ? Models.Cmd.NONE : new Models.Cmd(data.floats(), data.flags(), data.strings());
    }

    /**
     * The custom_model_data range_dispatches the item's definition goes through with its current custom model data
     * (see Models.dispatches), or null when no pack has its item definition.
     */
    public List<Models.Dispatch> dispatches(ItemStack item) {
        if (item == null || item.getType().isAir()) return null;
        return models.dispatches(itemId(item), cmd(item));
    }

    /** The legacy custom_model_data overrides of the item's model in the packs (see Models.legacyOverrides). */
    public List<Models.LegacyOverride> legacyOverrides(ItemStack item) {
        if (item == null || item.getType().isAir()) return List.of();
        return models.legacyOverrides(itemId(item));
    }

    /**
     * Fit a display again after its item was changed by a command (/tsentity fixcmd and its undo), as the automatic
     * refit does after an edit: one made from an item frame only gets its box resized; any other is fitted as when
     * placed (shift-below / shift-sideways from the config).
     */
    public Fit refit(ItemDisplay d) {
        if (d.getPersistentDataContainer().has(fromFrame, PersistentDataType.STRING)) return apply(d, false, false, true);
        return apply(d, plugin.getConfig().getBoolean("shift-below", false),
                plugin.getConfig().getBoolean("shift-sideways", false), false);
    }

    /** The model an item shows (after its custom model data is read): the name the ignore list uses. */
    public String modelKey(ItemStack item) {
        if (item == null || item.getType().isAir()) return null;
        Key key = item.getData(DataComponentTypes.ITEM_MODEL);
        String id = key != null ? key.asString() : "minecraft:" + item.getType().getKey().getKey();
        var data = item.getData(DataComponentTypes.CUSTOM_MODEL_DATA);
        Models.Cmd cmd = data == null ? Models.Cmd.NONE : new Models.Cmd(data.floats(), data.flags(), data.strings());
        Models.Shape shape = models.item(id, cmd);
        return shape == null || shape.models().isEmpty() ? id : String.join("+", shape.models());
    }

    /** Models on the ignore list keep their offset: no centring or shifting, only the box is fitted. */
    public boolean ignored(Display d) {
        if (!(d instanceof ItemDisplay i)) return false;
        String k = modelKey(i.getItemStack());
        return k != null && plugin.getConfig().getStringList("ignore-offset").contains(k);
    }

    /** Move the entity without the client gliding it there. */
    static void move(Display d, double dx, double dy, double dz) {
        int dur = d.getTeleportDuration();
        d.setTeleportDuration(0);
        d.teleport(d.getLocation().add(dx, dy, dz));
        d.setTeleportDuration(dur);
    }

    /**
     * A model's own display transform for a mode (identity for NONE, or when the model sets none for it), read the way
     * the client reads it (FramePlacement.itemTransform: translation in pixels clamped to +-5 blocks, rotation X-Y-Z
     * in degrees, scale clamped to +-4).
     */
    static Matrix4f modeMatrix(Models.Shape shape, String context) {
        JsonObject t = shape.display().get(context);
        if (t == null || context.equals("none")) return new Matrix4f();
        return com.mikemik44.tsentity.FramePlacement.itemTransform(
                t.has("translation") ? Models.floats(t.getAsJsonArray("translation")) : null,
                t.has("rotation") ? Models.floats(t.getAsJsonArray("rotation")) : null,
                t.has("scale") ? Models.floats(t.getAsJsonArray("scale")) : null);
    }

    /** The packs' view of an item's model(s), or null when no pack has its item definition. */
    private Models.Shape shape(ItemStack item) {
        if (item == null || item.getType().isAir()) return null;
        Key key = item.getData(DataComponentTypes.ITEM_MODEL);
        String id = key != null ? key.asString() : "minecraft:" + item.getType().getKey().getKey();
        var data = item.getData(DataComponentTypes.CUSTOM_MODEL_DATA);
        Models.Cmd cmd = data == null ? Models.Cmd.NONE : new Models.Cmd(data.floats(), data.flags(), data.strings());
        return models.item(id, cmd);
    }

    /** Whether a pack has this item's definition; without one nobody can say which colour slots its model reads. */
    public boolean known(ItemStack item) {
        return shape(item) != null;
    }

    /**
     * The item's frame transform (its model's display.fixed, through its parents) when the packs give it exactly,
     * else null (see {@link #fixedProblem}). Frame conversion in NONE mode bakes this into the transformation, so it
     * is only used when exact; FIXED mode lets the client apply it and needs no pack.
     */
    public Matrix4f exactFixed(ItemStack item) {
        Models.Shape shape = shape(item);
        return shape == null || shape.fixedProblem() != null ? null : modeMatrix(shape, "fixed");
    }

    /** Why {@link #exactFixed} has no answer for this item (null when it has one). */
    public String fixedProblem(ItemStack item) {
        Models.Shape shape = shape(item);
        return shape == null ? "no pack has its item definition" : shape.fixedProblem();
    }

    /**
     * What sits between the display's transformation and the model's centred geometry for this item in this mode:
     * the item display's 180° turn, then the model's display transform for the mode. Lets variant conversion compare
     * models drawn in different modes (fixed vs none).
     */
    public Matrix4f itemMatrix(ItemStack item, ItemDisplay.ItemDisplayTransform mode) {
        Matrix4f m = new Matrix4f().rotateY((float) Math.PI);
        if (item == null || item.getType().isAir()) return m;
        Key key = item.getData(DataComponentTypes.ITEM_MODEL);
        String id = key != null ? key.asString() : "minecraft:" + item.getType().getKey().getKey();
        var data = item.getData(DataComponentTypes.CUSTOM_MODEL_DATA);
        Models.Cmd cmd = data == null ? Models.Cmd.NONE : new Models.Cmd(data.floats(), data.flags(), data.strings());
        Models.Shape shape = models.item(id, cmd);
        return shape == null ? m : m.mul(modeMatrix(shape, mode.name().toLowerCase(Locale.ROOT)));
    }

    /**
     * Models that stand on tilted feet (rotated cubes as legs): their lowest point is a leg's corner, so resting that on
     * the floor leaves the flat feet floating. These may sink until each leg's highest bottom corner is on the floor.
     * Automatic for anything named seating or chair, plus the feet-models list (/tsentity feet add|remove|list).
     */
    public boolean feet(ItemStack item) {
        String k = modelKey(item);
        if (k == null) return false;
        String low = k.toLowerCase(Locale.ROOT);
        return low.contains("seating") || low.contains("chair") || plugin.getConfig().getStringList("feet-models").contains(k);
    }

    /** The corners of an item's model in model pixels (0..16 for a full block), or null when the packs don't know it. */
    public List<Vector3f> corners(ItemStack item) {
        if (item == null || item.getType().isAir()) return null;
        Key key = item.getData(DataComponentTypes.ITEM_MODEL);
        String id = key != null ? key.asString() : "minecraft:" + item.getType().getKey().getKey();
        var data = item.getData(DataComponentTypes.CUSTOM_MODEL_DATA);
        Models.Cmd cmd = data == null ? Models.Cmd.NONE : new Models.Cmd(data.floats(), data.flags(), data.strings());
        Models.Shape shape = models.item(id, cmd);
        return shape == null || shape.corners().isEmpty() ? null : shape.corners();
    }

    // what a display draws ------------------------------------------------------------------------------------------

    /**
     * Corners (in whatever units the matrix expects, model pixels here) and the matrix taking them to blocks from the
     * entity. The corners are whole model elements, 8 each in {@link Models#box} order (Models.Shape), which is what
     * /tsentity settle builds its collision boxes from. Read only: the matrix is the one the fit uses.
     */
    public record Part(List<Vector3f> corners, Matrix4f matrix) {}

    /**
     * What a display draws, ready to measure: its parts, the name it is fitted under (the item model id, or the
     * block's id), notes known before measuring, and a description of what was measured for /tsentity look.
     */
    record Drawn(List<Part> parts, String id, List<String> notes, String what) {}

    /** How a block display's block is sized: its corners (model pixels, null = not fitted) and where they came from. */
    record BlockShape(List<Vector3f> corners, String how) {}

    /** Block shapes by block state (BlockData.getAsString), worked out once; cleared when the packs are read again. */
    private final Map<String, BlockShape> blockShapes = new HashMap<>();
    /** Vanilla items' stand-in shapes by "item path|context" (empty = not fitted); cleared with the packs. */
    private final Map<String, List<Models.Shape>> vanillaItems = new HashMap<>();

    /**
     * What a display draws, as the fit measures it (1.6.0, for /tsentity settle): its parts, or null when nothing is
     * known about it. The same corners and matrices the culling box is fitted from, so settle's "never below the
     * culling box" rule measures exactly what the box holds.
     */
    public List<Part> parts(Display d) {
        Drawn drawn = drawn(d);
        return drawn == null ? null : drawn.parts();
    }

    /** True for a display made from an item frame (/tsentity frames): it sits exactly where its frame was. */
    public boolean madeFromFrame(Display d) {
        return d.getPersistentDataContainer().has(fromFrame, PersistentDataType.STRING);
    }

    /**
     * Fit a display's culling box again after /tsentity settle moved its model (1.6.0): the same fit a newly placed
     * display gets (same model corners, margin, padding and assume-positioned rules; it is followed from then on),
     * but without the optional shift-below / shift-sideways entity moves: settle decides where the entity stands
     * itself (plain mode never moves it, withphysics keeps it in its block cell).
     */
    public Fit refitInPlace(Display d) {
        return apply(d, false, false, true);
    }

    /** Goes up by one every time the packs are read again, so caches built from models know to start over. */
    public int generation() {
        return generation;
    }

    private volatile int generation;

    /** What this display draws, or null when nothing is known about it (it is then left unfitted). */
    Drawn drawn(Display d) {
        if (d instanceof ItemDisplay i) return drawnItem(i);
        if (d instanceof BlockDisplay b) return drawnBlock(b);
        return null;
    }

    /** An item display: its model from the packs, else (1.4.0) a vanilla stand-in (see drawnVanillaItem). */
    private Drawn drawnItem(ItemDisplay d) {
        ItemStack item = d.getItemStack();
        if (item == null || item.getType().isAir()) return null;
        String id = itemId(item);
        Models.Cmd cmd = cmd(item);
        Models.Shape shape = models.item(id, cmd);
        String context = d.getItemDisplayTransform().name().toLowerCase(Locale.ROOT);
        if (shape == null) return drawnVanillaItem(d, id, cmd, context);

        // the model's display transform for this display's context (none for NONE)
        Matrix4f m = entityMatrix(d);
        Matrix4f item3 = modeMatrix(shape, context);
        m.mul(item3).translate(-0.5f, -0.5f, -0.5f).scale(1 / 16f);   // model units, centred like an item
        List<String> notes = new ArrayList<>(shape.problems());
        // FIXED (item frames, converted frames): the client applies the model's display.fixed, through vanilla parents
        // the packs may not include; then this fit (and shift) works from a guess
        if (context.equals("fixed") && shape.fixedProblem() != null) {
            notes.add("mode fixed: " + shape.fixedProblem() + ", so this size (and shift) can be off");
        }
        String what = String.format(Locale.ROOT, "model %s%s, context %s", String.join(" + ", shape.models()),
                cmd == Models.Cmd.NONE ? "" : " (custom_model_data " + cmd.floats() + cmd.flags() + cmd.strings() + ")",
                context);
        return new Drawn(List.of(new Part(shape.corners(), m)), id, notes, what);
    }

    /**
     * A plain vanilla item, which no pack has an item definition for (1.4.0): sized by {@link Vanilla#item}'s
     * stand-in shapes, each through its own vanilla parent's display transform for the context. Only when
     * fit-vanilla-items is on, the item shows a minecraft: model of a real item and has no custom model data (data
     * with no pack to read it usually means a prop whose pack isn't loaded here, so it is left alone as before).
     */
    private Drawn drawnVanillaItem(ItemDisplay d, String id, Models.Cmd cmd, String context) {
        if (!plugin.getConfig().getBoolean("fit-vanilla-items", true)) return null;
        if (!id.startsWith("minecraft:") || !cmd.floats().isEmpty() || !cmd.flags().isEmpty() || !cmd.strings().isEmpty()) {
            return null;
        }
        String path = id.substring("minecraft:".length());
        List<Models.Shape> shapes = vanillaItems.computeIfAbsent(path + "|" + context, k -> vanillaShapes(path, context));
        if (shapes.isEmpty()) return null;
        Matrix4f base = entityMatrix(d);
        List<Part> parts = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (Models.Shape s : shapes) {
            parts.add(new Part(s.corners(), new Matrix4f(base).mul(modeMatrix(s, context))
                    .translate(-0.5f, -0.5f, -0.5f).scale(1 / 16f)));
            names.addAll(s.models());
        }
        List<String> notes = new ArrayList<>();
        notes.add("no pack has its item definition: sized for what vanilla can draw for it (" + String.join(" + ", names) + ")");
        return new Drawn(parts, id, notes, "vanilla item " + id + ", context " + context);
    }

    /**
     * The stand-in shapes for a vanilla item model (its path, e.g. "oak_stairs") in a context, empty when it isn't
     * fitted. A model a pack redraws (models/item/&lt;path&gt; or models/block/&lt;path&gt; in a pack) adds that
     * model's own corners; its display transforms aren't read, so then only NONE (which applies none) is fitted.
     */
    private List<Models.Shape> vanillaShapes(String path, String context) {
        Material type = Material.matchMaterial("minecraft:" + path);
        if (type == null || !type.isItem()) return List.of();
        List<Models.Shape> shapes = Vanilla.item(type.name(), type.isBlock(), context);
        if (shapes == null) return List.of();
        String itemModel = "assets/minecraft/models/item/" + path + ".json", blockModel = "assets/minecraft/models/block/" + path + ".json";
        boolean redrawnItem = models.has(itemModel), redrawnBlock = type.isBlock() && models.has(blockModel);
        if (!redrawnItem && !redrawnBlock) return shapes;
        if (!context.equals("none")) return List.of();
        List<Models.Shape> out = new ArrayList<>(shapes);
        if (redrawnItem) {
            out.add(new Models.Shape(models.modelCorners("minecraft:item/" + path), Map.of(),
                    List.of("minecraft:item/" + path + " (pack)"), List.of(), null));
        }
        if (redrawnBlock) {
            out.add(new Models.Shape(models.modelCorners("minecraft:block/" + path), Map.of(),
                    List.of("minecraft:block/" + path + " (pack)"), List.of(), null));
        }
        return out;
    }

    /**
     * A block display (1.4.0): its block's shape ({@link #blockShape}) drawn from the display's corner. The client
     * draws the block at 0..1 in the display's own frame (its rotation, then its transformation), with no half turn
     * and nothing centred, unlike an item. Null when fit-block-displays is off or the block draws nothing from a model.
     */
    private Drawn drawnBlock(BlockDisplay d) {
        if (!plugin.getConfig().getBoolean("fit-block-displays", true)) return null;
        BlockData data = d.getBlock();
        BlockShape shape = blockShape(data, d.getLocation());
        if (shape.corners() == null) return null;
        Matrix4f m = displayMatrix(d).scale(1 / 16f);                    // model pixels to blocks, from the corner
        return new Drawn(List.of(new Part(shape.corners(), m)), data.getMaterial().getKey().asString(), List.of(),
                "block " + data.getAsString() + " (" + shape.how() + ")");
    }

    /**
     * A block state's shape for a block display, in model pixels from the display's corner (0..16 a block), worked out
     * once per block state (block displays are many, their states few) and kept until the packs are read again:
     * <ol>
     *   <li>blocks drawn by the client's code or not at all ({@link Vanilla.BlockKind#NOT_DRAWN}): no shape, left
     *       unfitted as before;</li>
     *   <li>a block state file in the packs (TS redraws note blocks, some doors...): every model it shows for this
     *       state, as the cube around the block's middle that holds them however the state turns them;</li>
     *   <li>otherwise vanilla's shape ({@link #vanillaBlockCorners}), plus, when a pack redraws the block's main model
     *       (models/block/&lt;name&gt;), that model as a cube around the middle.</li>
     * </ol>
     *
     * @param at where the display is; only for Bukkit's collision shapes, which need a world (the shapes used don't
     *           depend on the place)
     */
    BlockShape blockShape(BlockData data, Location at) {
        String key = data.getAsString();
        BlockShape s = blockShapes.get(key);
        if (s == null) {
            s = computeBlockShape(data, at);
            blockShapes.put(key, s);
        }
        return s;
    }

    /** The corners of {@link #blockShape}, or null when the block isn't fitted. */
    public List<Vector3f> blockCorners(BlockData data, Location at) {
        return blockShape(data, at).corners();
    }

    private BlockShape computeBlockShape(BlockData data, Location at) {
        Material type = data.getMaterial();
        String path = type.getKey().getKey();
        if (Vanilla.blockKind(type.name()) == Vanilla.BlockKind.NOT_DRAWN) return new BlockShape(null, "drawn by code");
        Models.StateModels state = models.blockStateModels("minecraft:" + path, properties(data.getAsString()));
        if (state != null) {
            if (state.models().isEmpty()) return new BlockShape(null, "the pack's block state shows no model");
            List<Vector3f> all = new ArrayList<>();
            for (String m : state.models()) all.addAll(models.modelCorners(m));
            return new BlockShape(Vanilla.reachCube(all, state.quarterTurnsOnly()), "the pack's block state");
        }
        BlockShape own = vanillaBlockCorners(data, at);
        if (!models.has("assets/minecraft/models/block/" + path + ".json")) return own;
        // vanilla's block state (quarter turns only) still picks and turns it
        List<Vector3f> all = new ArrayList<>(own.corners());
        all.addAll(Vanilla.reachCube(models.modelCorners("minecraft:block/" + path), true));
        return new BlockShape(all, own.how() + " and the pack's block/" + path);
    }

    /**
     * A vanilla block's own shape (no pack involved), by {@link Vanilla#blockKind}: models reaching out of their block
     * get the cube from -0.5 to 1.5, carpets one pixel, snow its layers; slabs, stairs, doors, trapdoors, fences,
     * walls, panes, gates and beds Bukkit's collision shape, cut to the block (fences' and walls' collision is 1.5
     * high, their model 1; an open gate has none and gets the block); everything else the full block, which every
     * other vanilla block model fits in.
     */
    private static BlockShape vanillaBlockCorners(BlockData data, Location at) {
        switch (Vanilla.blockKind(data.getMaterial().name())) {
            case OVERREACH: return new BlockShape(Models.box(-8, -8, -8, 24, 24, 24), "reaches out of its block");
            case CARPET: return new BlockShape(Models.box(0, 0, 0, 16, 1, 16), "carpet");
            default: break;
        }
        if (data instanceof Snow s) return new BlockShape(Models.box(0, 0, 0, 16, 2 * s.getLayers(), 16), "snow layers");
        if (data instanceof Slab || data instanceof Stairs || data instanceof TrapDoor || data instanceof Door
                || data instanceof Fence || data instanceof Wall || data instanceof GlassPane || data instanceof Gate
                || data instanceof Bed) {
            List<Vector3f> c = collisionCorners(data, at);
            if (!c.isEmpty()) return new BlockShape(c, "its collision shape");
        }
        return new BlockShape(Vanilla.CUBE, "full block");
    }

    /** Bukkit's collision shape for a block state, cut to its block, as the corners of its boxes in model pixels. */
    private static List<Vector3f> collisionCorners(BlockData data, Location at) {
        List<Vector3f> out = new ArrayList<>();
        for (BoundingBox b : data.getCollisionShape(at).getBoundingBoxes()) {
            float x0 = clamp01(b.getMinX()), y0 = clamp01(b.getMinY()), z0 = clamp01(b.getMinZ());
            float x1 = clamp01(b.getMaxX()), y1 = clamp01(b.getMaxY()), z1 = clamp01(b.getMaxZ());
            if (x1 < x0 || y1 < y0 || z1 < z0) continue;
            out.addAll(Models.box(16 * x0, 16 * y0, 16 * z0, 16 * x1, 16 * y1, 16 * z1));
        }
        return out;
    }

    private static float clamp01(double v) {
        return (float) Math.max(0, Math.min(1, v));
    }

    /** A block state string's properties ("minecraft:oak_stairs[facing=north,half=top]" -> facing, half). */
    static Map<String, String> properties(String state) {
        Map<String, String> out = new HashMap<>();
        int open = state.indexOf('['), close = state.lastIndexOf(']');
        if (open < 0 || close < open) return out;
        for (String kv : state.substring(open + 1, close).split(",")) {
            int eq = kv.indexOf('=');
            if (eq > 0) out.put(kv.substring(0, eq).trim(), kv.substring(eq + 1).trim());
        }
        return out;
    }

    // measuring -----------------------------------------------------------------------------------------------------

    /**
     * Where a display's parts reach on screen, in blocks from the entity. Gathered with the same comparisons in the
     * same order as the fit always has, so a model's box comes out the same to the last bit as before 1.4.0.
     */
    static final class Extent {
        float maxH = 0, maxY = 0, minY = Float.MAX_VALUE, maxR = 0;
        float minX = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, minZ = Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        private final Vector3f v = new Vector3f();

        /** Take in these corners through this matrix. */
        void add(Matrix4f m, List<Vector3f> corners) {
            for (Vector3f c : corners) {
                m.transformPosition(c, v);
                minX = Math.min(minX, v.x); maxX = Math.max(maxX, v.x);
                minZ = Math.min(minZ, v.z); maxZ = Math.max(maxZ, v.z);
                // the furthest along x or z: half the side of the square box that reaches every corner from the entity
                maxH = Math.max(maxH, Math.max(Math.abs(v.x), Math.abs(v.z)));
                maxY = Math.max(maxY, v.y);
                minY = Math.min(minY, v.y);
                maxR = Math.max(maxR, v.length());        // the furthest in any direction (billboards turn)
            }
        }
    }

    /**
     * The box for an extent, as {width, height, below}: the display width and height to set (with the margin added and
     * the client's padding taken off, never under {@link #MIN}) and how far the parts hang below what the box reaches.
     * The same rules for every kind of display.
     *
     * @param assumePositioned the assume-positioned setting
     * @param riding           whether the display rides another entity
     * @param margin           the margin setting (blocks added around the parts)
     */
    static float[] size(Extent e, Display.Billboard billboard, boolean assumePositioned, boolean riding, float margin) {
        float width, height;
        if (billboard != Display.Billboard.FIXED) {
            // it turns to face each viewer: the box has to hold the model at every angle
            width = 2 * e.maxR;
            height = e.maxR;
        } else if (assumePositioned && !riding) {
            // (riding displays skip this: they're placed by their translation around the vehicle's spot, so their box
            // has to reach the model where it really is, rotation and all; see the branch below)
            // the developer's rule: the builder places the model properly, so size it as if it already were: centred on X/Z
            // (its own span, not its reach from the entity) and, if it sinks into the floor, with its bottom 0.5 below
            // the entity (its own height). A model already in place gives the same numbers either way.
            width = Math.max(e.maxX - e.minX, e.maxZ - e.minZ);
            // ...unless it stays off-centre (centring is off by default since 2026-11-06; block displays are drawn from
            // their corner and never centred): the square box is centred on the entity, so it has to reach the model's
            // far side or the model is culled while still on screen (developer's ask)
            if (Math.hypot((e.minX + e.maxX) / 2, (e.minZ + e.maxZ) / 2) > 0.05) width = 2 * e.maxH;
            height = Math.max(e.maxY, e.maxY - e.minY - PAD);
        } else {
            width = 2 * e.maxH;
            height = e.maxY;
        }
        // the padding already reaches PAD below the entity: only what hangs further down is out of the box
        float below = Math.max(0, -e.minY - PAD);
        return new float[] {Math.max(MIN, width + 2 * margin - 2 * PAD), Math.max(MIN, height + margin - PAD), below};
    }

    /** Measure what a display draws and work out its box. Null when nothing is known about what it draws. */
    Fit fit(Display d) {
        Drawn drawn = drawn(d);
        if (drawn == null) return null;
        Extent e = new Extent();
        for (Part p : drawn.parts()) e.add(p.matrix(), p.corners());
        List<String> notes = new ArrayList<>(drawn.notes());
        boolean riding = d.isInsideVehicle();
        float[] box = size(e, d.getBillboard(), plugin.getConfig().getBoolean("assume-positioned", true), riding,
                (float) plugin.getConfig().getDouble("margin", 0.05));
        if (d.getBillboard() != Display.Billboard.FIXED) {
            notes.add("billboard " + d.getBillboard().name().toLowerCase(Locale.ROOT) + ": sized for every angle");
        }
        float below = box[2];
        if (riding) {
            notes.add("riding " + d.getVehicle().getType().name().toLowerCase(Locale.ROOT)
                    + ": sized around the model where it really is (translation, rotation, scale), never moved");
        }
        if (below > 0.01) {
            notes.add(String.format(Locale.ROOT, "%.2f blocks hang below the entity: the box can't reach under its feet"
                    + (d instanceof ItemDisplay ? " (/tsentity look shift moves the entity down and the model up to fix it)"
                    : " (block displays aren't moved: lower the entity and raise its translation by as much)"), below));
        }
        float cx = (e.minX + e.maxX) / 2, cz = (e.minZ + e.maxZ) / 2;
        // (a block display is drawn from its corner, so it's always off its middle; it's never centred)
        if (d instanceof ItemDisplay && d.getBillboard() == Display.Billboard.FIXED && Math.hypot(cx, cz) > 0.05) {
            notes.add(String.format(Locale.ROOT, "the model sits %.2f blocks off the entity's middle, so the square box"
                    + " is wider than the model (/tsentity look center moves the entity to the middle and the model back)",
                    Math.hypot(cx, cz)));
        }
        String detail = String.format(Locale.ROOT, "%s; on screen x %.3f..%.3f, y %.3f..%.3f, z %.3f..%.3f"
                + " (blocks from the entity)", drawn.what(), e.minX, e.maxX, e.minY, e.maxY, e.minZ, e.maxZ);
        return new Fit(box[0], box[1], below, cx, cz, drawn.id(), notes, detail);
    }

    /**
     * Where a display's model really is (2026-11-12, for /tsentity cullrange): the box around its model's corners as
     * offsets from the entity, in blocks {minX, minY, minZ, maxX, maxY, maxZ}, through the entity's rotation, its
     * transformation and (item displays) the model's display transform. Whatever {@link #fit} measures (pack models,
     * vanilla items, block shapes), and the full block for a block display it doesn't fit; null for anything else
     * (text, unknown models), which is then traced from its origin only.
     */
    public float[] modelBox(Display d) {
        Drawn drawn = drawn(d);
        if (drawn == null && d instanceof BlockDisplay) {
            drawn = new Drawn(List.of(new Part(Vanilla.CUBE, displayMatrix(d).scale(1 / 16f))), "", List.of(), "");
        }
        if (drawn == null) return null;
        float[] b = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
        boolean any = false;
        Vector3f v = new Vector3f();
        for (Part p : drawn.parts()) {
            for (Vector3f c : p.corners()) {
                any = true;
                p.matrix().transformPosition(c, v);
                b[0] = Math.min(b[0], v.x); b[1] = Math.min(b[1], v.y); b[2] = Math.min(b[2], v.z);
                b[3] = Math.max(b[3], v.x); b[4] = Math.max(b[4], v.y); b[5] = Math.max(b[5], v.z);
            }
        }
        return any ? b : null;
    }

    /**
     * The entity's own rotation and transformation, as the display renderer applies them before drawing what it shows:
     * with a FIXED billboard its yaw and pitch (Ry(-yaw)·Rx(pitch)), then the transformation (translation, left
     * rotation, scale, right rotation). A block display draws its block right in this frame.
     */
    public static Matrix4f displayMatrix(Display d) {
        Location l = d.getLocation();
        return displayMatrix(d.getBillboard(), l.getYaw(), l.getPitch(), d.getTransformation());
    }

    /** {@link #displayMatrix(Display)} from its parts (for tests and for comparing poses). */
    static Matrix4f displayMatrix(Display.Billboard billboard, float yaw, float pitch, Transformation t) {
        Matrix4f m = new Matrix4f();
        if (billboard == Display.Billboard.FIXED) {
            m.rotate(new Quaternionf().rotationY(rad(-yaw)).rotateX(rad(pitch)));
        }
        m.translate(t.getTranslation()).rotate(t.getLeftRotation()).scale(t.getScale()).rotate(t.getRightRotation());
        return m;
    }

    /** {@link #displayMatrix(Display)} and the half turn item displays add before the item's model. */
    static Matrix4f entityMatrix(Display d) {
        return displayMatrix(d).rotateY((float) Math.PI);
    }

    static float rad(float deg) { return (float) Math.toRadians(deg); }

    // commands ------------------------------------------------------------------------------------------------------

    /** `/tsentity <culling subcommand> ...`: a[0] is the subcommand. */
    public boolean onCommand(CommandSender s, String[] a) {
        String sub = a.length > 0 ? a[0].toLowerCase(Locale.ROOT) : "";
        if (sub.equals("reload")) {
            load(s);
            s.sendMessage(Component.text("Config reloaded; models are read again"
                    + (plugin.getConfig().getStringList("packs").stream().anyMatch(x -> x.startsWith("http"))
                            ? " (downloading the pack in the background)" : "") + ".", NamedTextColor.GREEN));
            return true;
        }
        if (sub.equals("feet")) {
            // /tsentity feet add|remove [model]|list: models that rest on tilted feet (seating/chair ones are automatic)
            List<String> list = new ArrayList<>(plugin.getConfig().getStringList("feet-models"));
            String what = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "list";
            if (what.equals("add") || (what.equals("remove") && a.length < 3)) {
                if (!(s instanceof Player p)) { s.sendMessage("Look at the display in game."); return true; }
                ItemDisplay d = looked(p);
                String k = modelKey(d != null ? d.getItemStack() : p.getInventory().getItemInMainHand());
                if (k == null) { p.sendMessage(Component.text("Look at a display (or hold its item) first.", NamedTextColor.RED)); return true; }
                if (what.equals("add")) { if (!list.contains(k)) list.add(k); }
                else if (!list.remove(k)) { p.sendMessage(Component.text("Not on the list: " + k, NamedTextColor.RED)); return true; }
                plugin.getConfig().set("feet-models", list);
                plugin.saveConfig();
                p.sendMessage(Component.text((what.equals("add") ? "Rests on its feet: " : "Removed: ") + k, NamedTextColor.GREEN));
            } else if (what.equals("remove")) {
                if (!list.remove(a[2])) { s.sendMessage(Component.text("Not on the list: " + a[2], NamedTextColor.RED)); return true; }
                plugin.getConfig().set("feet-models", list);
                plugin.saveConfig();
                s.sendMessage(Component.text("Removed: " + a[2], NamedTextColor.GREEN));
            } else {
                s.sendMessage(Component.text("Rest on tilted feet: anything named seating or chair"
                        + (list.isEmpty() ? "" : ", plus " + String.join(", ", list))
                        + ". /tsentity feet add (the display you look at) | remove [model]", NamedTextColor.YELLOW));
            }
            return true;
        }
        if (sub.equals("ignore")) {
            List<String> list = new ArrayList<>(plugin.getConfig().getStringList("ignore-offset"));
            String what = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "list";
            if (what.equals("add")) {
                if (!(s instanceof Player p)) { s.sendMessage("Hold the item in game."); return true; }
                String k = modelKey(p.getInventory().getItemInMainHand());
                if (k == null) { p.sendMessage(Component.text("Hold the item whose model to ignore.", NamedTextColor.RED)); return true; }
                if (!list.contains(k)) list.add(k);
                plugin.getConfig().set("ignore-offset", list);
                plugin.saveConfig();
                p.sendMessage(Component.text("Ignored for auto-offset: " + k + " (its box is still fitted).", NamedTextColor.GREEN));
            } else if (what.equals("remove")) {
                String k = a.length > 2 ? a[2] : null;
                if (k == null || !list.remove(k)) {
                    s.sendMessage(Component.text("Not on the list: " + k + " (tab completes the names).", NamedTextColor.RED));
                    return true;
                }
                plugin.getConfig().set("ignore-offset", list);
                plugin.saveConfig();
                s.sendMessage(Component.text("Removed: " + k + ". Auto-offset applies to it again.", NamedTextColor.GREEN));
            } else {
                s.sendMessage(Component.text(list.isEmpty() ? "Nothing ignored. Hold an item and /tsentity ignore add."
                        : "Ignored for auto-offset: " + String.join(", ", list), NamedTextColor.YELLOW));
            }
            return true;
        }
        if (sub.equals("report")) {
            Report.run(this, s);
            return true;
        }
        if (!(s instanceof Player p)) {
            s.sendMessage("Run it in game.");
            return true;
        }
        if (sub.equals("near") || sub.isEmpty()) {
            double r = 16;
            for (int i = 1; i < a.length; i++) if (a[i].matches("[0-9.]+")) r = Double.parseDouble(a[i]);
            boolean shift = flag(a, "shift", "shift-below"), center = flag(a, "center", "shift-sideways");
            int fitted = 0, unknown = 0;
            for (Entity e : p.getNearbyEntities(r, r, r)) {
                if (!fittable(e)) continue;
                if (apply((Display) e, shift, center) != null) fitted++; else unknown++;
            }
            p.sendMessage(Component.text("Fitted " + fitted + " display(s) within " + (int) r + " blocks"
                    + (unknown > 0 ? "; " + unknown + " with nothing known to fit them to (no model in the packs, or a"
                    + " block drawn by the client's code)" : "") + ".", NamedTextColor.GREEN));
            return true;
        }
        // `/tsentity center`, `/tsentity centre`: the same as `/tsentity look center` (`/tsentity shift` was the same as
        // `look shift` until 1.6.0; it moves the model instead now: shift/Shift.java)
        if (sub.equals("center") || sub.equals("centre")) {
            String[] b = new String[a.length + 1];
            b[0] = "look";
            System.arraycopy(a, 0, b, 1, a.length);
            for (int i = 1; i < b.length; i++) if (b[i].equalsIgnoreCase("centre")) b[i] = "center";
            a = b;
            sub = "look";
        }
        if (sub.equals("look")) {
            Display d = looked(p, Display.class);
            if (d == null) {
                p.sendMessage(Component.text("Look at an item or block display within 8 blocks.", NamedTextColor.RED));
                return true;
            }
            float oldW = d.getDisplayWidth(), oldH = d.getDisplayHeight();
            boolean wantShift = flag(a, "shift", "shift-below"), wantCenter = flag(a, "center", "shift-sideways");
            Location before = d.getLocation();
            Fit f = apply(d, wantShift, wantCenter);
            if (f == null) {
                p.sendMessage(Component.text(d instanceof BlockDisplay
                        ? "Its block is drawn by the client's code (or fit-block-displays is off): left as it is."
                        : "No model for its item in the packs.", NamedTextColor.RED));
                return true;
            }
            p.sendMessage(Component.text(String.format(Locale.ROOT, "%s: width %.2f, height %.2f (was %.2f x %.2f)",
                    f.model(), f.width(), f.height(), oldW, oldH), NamedTextColor.GREEN));
            p.sendMessage(Component.text(" " + f.detail(), NamedTextColor.GRAY));
            for (String n : f.notes()) p.sendMessage(Component.text(" • " + n, NamedTextColor.YELLOW));
            for (String n : moveReport(d, before, f, wantShift, wantCenter)) {
                p.sendMessage(Component.text(" » " + n, NamedTextColor.AQUA));
            }
            outline(p, d, f);
            return true;
        }
        s.sendMessage(Component.text("/tsentity near [radius] [shift] [center] | look [shift] [center] | center | ignore <add|remove|list> | feet <add|remove|list> | report | reload",
                NamedTextColor.YELLOW));
        return true;
    }

    /**
     * What {@code shift} / {@code center} did to a display, or why they left it alone. Both skip some displays without a
     * word otherwise (2026-12-03: "some models work with shift, some don't"): a tilted display (its turn is in the
     * entity, so moving it would move the model), a rider, a model on the ignore list, or nothing to fix.
     */
    List<String> moveReport(Display d, Location before, Fit f, boolean shift, boolean center) {
        List<String> out = new ArrayList<>();
        if (!shift && !center) return out;
        Location now = d.getLocation();
        double down = before.getY() - now.getY();
        double sideways = Math.hypot(now.getX() - before.getX(), now.getZ() - before.getZ());
        String blocked = null;
        if (!(d instanceof ItemDisplay)) blocked = "block displays are only sized, never moved";
        else if (ignored(d)) blocked = "its model is on the ignore list (/tsentity ignore list), so it keeps its offset";
        else if (d.isInsideVehicle()) blocked = "it rides another entity, which decides where it stands";
        else if (Math.abs(before.getPitch()) >= 0.01) {
            blocked = String.format(Locale.ROOT, "it is tilted (pitch %.1f°); only upright displays are moved",
                    before.getPitch());
        }
        if (center) {
            if (sideways > 0.001) {
                out.add(String.format(Locale.ROOT, "center: moved the entity %.2f sideways onto the model's middle"
                        + " (the model stays where it was)", sideways));
            } else if (blocked != null) {
                out.add("center: not done: " + blocked);
            } else {
                out.add("center: nothing to do, the model is already centred on the entity");
            }
        }
        if (shift) {
            if (down > 0.001) {
                out.add(String.format(Locale.ROOT, "shift: moved the entity down %.2f and lifted the model as much"
                        + " (the model stays where it was)", down));
            } else if (blocked != null) {
                out.add("shift: not done: " + blocked);
            } else {
                out.add(String.format(Locale.ROOT, "shift: nothing to do: no part of the model is more than %.1f below"
                        + " the entity (y in the line above), and the box already reaches that far down", PAD));
            }
        }
        return out;
    }

    /** Completions for the culling subcommands (a[0] is the subcommand). */
    public List<String> onTabComplete(CommandSender s, String[] a) {
        List<String> options;
        if (a.length == 1) options = SUBCOMMANDS;
        else if (a.length == 2 && a[0].equalsIgnoreCase("ignore")) options = List.of("add", "remove", "list");
        else if (a.length == 2 && a[0].equalsIgnoreCase("feet")) options = List.of("add", "remove", "list");
        else if (a.length == 3 && a[0].equalsIgnoreCase("feet") && a[1].equalsIgnoreCase("remove")) {
            options = plugin.getConfig().getStringList("feet-models");
        }
        else if (a.length == 3 && a[0].equalsIgnoreCase("ignore") && a[1].equalsIgnoreCase("remove")) {
            options = plugin.getConfig().getStringList("ignore-offset");
        } else if (a.length >= 2 && (a[0].equalsIgnoreCase("look") || a[0].equalsIgnoreCase("near"))) {
            options = List.of("shift", "center");
        } else options = List.of();
        String typed = a[a.length - 1].toLowerCase(Locale.ROOT);
        return options.stream().filter(o -> o.toLowerCase(Locale.ROOT).startsWith(typed)).toList();
    }

    /** A word in the command, or its config switch. */
    boolean flag(String[] a, String word, String setting) {
        for (int i = 1; i < a.length; i++) if (a[i].equalsIgnoreCase(word)) return true;
        return plugin.getConfig().getBoolean(setting, false);
    }

    /** The item display nearest the player's line of sight. */
    ItemDisplay looked(Player p) {
        return looked(p, ItemDisplay.class);
    }

    /** The display of this kind (item or block displays, or Display for both) nearest the player's line of sight. */
    public <T extends Display> T looked(Player p, Class<T> kind) {
        Vector eye = p.getEyeLocation().toVector(), dir = p.getEyeLocation().getDirection();
        T best = null;
        double bestOff = 1.5;
        for (Entity e : p.getNearbyEntities(8, 8, 8)) {
            if (!fittable(e) || !kind.isInstance(e)) continue;
            T d = kind.cast(e);
            Vector to = aim(d).subtract(eye);
            double along = to.dot(dir);
            if (along <= 0) continue;
            double off = to.clone().subtract(dir.clone().multiply(along)).length();
            if (off < bestOff) { bestOff = off; best = d; }
        }
        return best;
    }

    /** Where to aim at a display: an item display's middle height, a block display's block's middle. */
    static Vector aim(Display d) {
        if (d instanceof BlockDisplay) {
            Vector3f mid = displayMatrix(d).transformPosition(new Vector3f(0.5f, 0.5f, 0.5f));
            return d.getLocation().toVector().add(new Vector(mid.x, mid.y, mid.z));
        }
        return d.getLocation().toVector().add(new Vector(0, Math.max(0.2, d.getDisplayHeight() / 2), 0));
    }

    /** Draw the culling box with particles for a few seconds, only for this player. */
    public void outline(Player p, Display d, Fit f) {
        Location base = d.getLocation();
        double hw = f.width() / 2 + PAD;    // draw the box the client really uses
        Particle.DustOptions dust = new Particle.DustOptions(Color.fromRGB(80, 255, 120), 0.6f);
        int[] runs = {0};
        boolean wasGlowing = d.isGlowing();
        d.setGlowing(true);                    // the item itself lights up while its box is drawn
        Bukkit.getScheduler().runTaskTimer(plugin, task -> {
            if (runs[0]++ >= 10 || !p.isOnline()) {
                if (d.isValid()) d.setGlowing(wasGlowing);
                task.cancel();
                return;
            }
            double y0 = -PAD, y1 = f.height() + PAD;
            double[] xs = {-hw, hw}, ys = {y0, y1}, zs = {-hw, hw};
            for (double x : xs) for (double z : zs) line(p, base, x, y0, z, x, y1, z, dust);
            for (double y : ys) {
                line(p, base, -hw, y, -hw, hw, y, -hw, dust);
                line(p, base, -hw, y, hw, hw, y, hw, dust);
                line(p, base, -hw, y, -hw, -hw, y, hw, dust);
                line(p, base, hw, y, -hw, hw, y, hw, dust);
            }
        }, 0, 10);
    }

    static void line(Player p, Location base, double x0, double y0, double z0, double x1, double y1, double z1,
                     Particle.DustOptions dust) {
        double len = Math.sqrt((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0) + (z1 - z0) * (z1 - z0));
        int n = Math.max(2, (int) (len * 6));
        for (int i = 0; i <= n; i++) {
            double t = i / (double) n;
            p.spawnParticle(Particle.DUST, base.clone().add(x0 + (x1 - x0) * t, y0 + (y1 - y0) * t, z0 + (z1 - z0) * t),
                    1, 0, 0, 0, 0, dust);
        }
    }
}
