package com.mikemik44.tsentity.culling;

import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Reads models out of resource packs, the way the client would: an item model id (`ns:path`) -> its item definition
 * (`assets/ns/items/path.json`) -> every model that definition can show (conditions, selects and ranges all count, so
 * the box fits whichever one is on screen) -> each model's elements through its parents. The result is the model's
 * corners in block units, centred like the client centres an item, plus its display transforms per context.
 */
public final class Models {

    /**
     * A model as the client would draw it: its corners (model units, 0-16 a block) and display transforms.
     * {@code fixedProblem} is null when the packs give the item's frame transform ({@code display.fixed}) exactly, else
     * why they don't: it then comes from a vanilla parent the packs don't include (block/block's half size,
     * item/generated's half turn), or the item can show several models with different ones, or another model in
     * frames (a display_context select). Frame conversion only bakes the transform in (NONE mode) when it is exact.
     * <p>
     * The corners are whole elements: each element (a cube in the model file, after its own rotation) adds exactly 8
     * corners in {@link #box} order, as do the missing-model cube and the flat sprite. /tsentity settle (1.6.0) relies
     * on that to rebuild each element's box from its 8 corners, so keep every shape made of {@link #box} corners.
     */
    record Shape(List<Vector3f> corners, Map<String, JsonObject> display, List<String> models, List<String> problems,
                 String fixedProblem) {}

    private final List<File> packs;
    private final Map<String, Shape> cache = new HashMap<>();
    /**
     * Keys no pack has (ENT-K07, phase 9 perf): computeIfAbsent never stores a null, so every display of an item no
     * pack knows (a vanilla item, a car part) re-opened every pack zip, about 1.9 ms per spawn. Cleared with the cache.
     */
    private final java.util.Set<String> missing = new java.util.HashSet<>();

    Models(List<File> packs) {
        this.packs = packs;
    }

    /**
     * The packs this reads, in priority order: folders and zips, a URL pack as its downloaded copy (which may not
     * exist yet). /tsentity export reads its models and textures from the same list.
     */
    public List<File> packs() {
        return List.copyOf(packs);
    }

    void clear() {
        cache.clear();
        missing.clear();
        files.clear();
    }

    /**
     * Stands for the client's missing model, a plain full cube: what a custom_model_data range_dispatch or select shows
     * when nothing matches and it has no fallback (the 26.3 client's RangeSelectItemModel / SelectItemModel bake an
     * absent fallback as BakingContext.missingItemModel). Before 1.4.0 such an item counted as "no model" and got the
     * smallest box, which culls it while its cube is on screen.
     */
    static final String MISSING = "builtin/missing";

    /** The item's custom model data, as the item definition's custom_model_data properties read it. */
    record Cmd(List<Float> floats, List<Boolean> flags, List<String> strings) {
        static final Cmd NONE = new Cmd(List.of(), List.of(), List.of());
    }

    /** Every model an item could show, whatever its data (for the report). */
    Shape item(String id) {
        return cached(id + "|*", id, null);
    }

    /** The model an item shows with this custom model data, or null if no pack has the item. */
    Shape item(String id, Cmd cmd) {
        return cached(id + "|" + cmd, id, cmd);
    }

    private Shape cached(String key, String id, Cmd cmd) {
        if (missing.contains(key)) return null;
        Shape s = cache.computeIfAbsent(key, k -> load(id, cmd));
        if (s == null) missing.add(key);
        return s;
    }

    private Shape load(String id, Cmd cmd) {
        String[] k = split(id);
        JsonObject def = json("assets/" + k[0] + "/items/" + k[1] + ".json");
        if (def == null) return null;
        Set<String> refs = new java.util.LinkedHashSet<>();
        if (cmd == null) collect(def.get("model"), refs);
        else pick(def.get("model"), cmd, refs);
        List<Vector3f> corners = new ArrayList<>();
        Map<String, JsonObject> display = new HashMap<>();
        List<String> problems = new ArrayList<>();
        List<String> used = new ArrayList<>(refs);
        String fixedProblem = null;
        JsonObject firstFixed = null;
        for (int i = 0; i < used.size(); i++) {
            Resolved r = resolve(used.get(i), problems);
            corners.addAll(r.corners);
            r.display.forEach(display::putIfAbsent);
            // the frame transform: exact only if every model the item can show has the same one, all of it in the packs
            JsonObject fixed = r.display.get("fixed");
            if (fixedProblem == null && r.fixedGap != null) {
                fixedProblem = "its frame transform (display.fixed) comes from " + r.fixedGap + ", which the packs don't include";
            }
            if (i == 0) firstFixed = fixed;
            else if (fixedProblem == null && !java.util.Objects.equals(firstFixed, fixed)) {
                fixedProblem = "it can show several models with different frame transforms";
            }
        }
        if (refs.isEmpty()) {
            problems.add("its item definition names no model (special or empty)");
            fixedProblem = "its item definition names no model";
        } else if (fixedProblem == null && selects(def.get("model"), "display_context")) {
            fixedProblem = "its item definition shows another model in some contexts (display_context)";
        }
        return new Shape(corners, display, used, problems, fixedProblem);
    }

    /** True if an item definition (or any part of it) is a select on this property. */
    private static boolean selects(JsonElement e, String property) {
        if (e == null) return false;
        if (e.isJsonArray()) {
            for (JsonElement c : e.getAsJsonArray()) if (selects(c, property)) return true;
            return false;
        }
        if (!e.isJsonObject()) return false;
        JsonObject o = e.getAsJsonObject();
        String type = o.has("type") && o.get("type").isJsonPrimitive() ? o.get("type").getAsString().replace("minecraft:", "") : "";
        String prop = o.has("property") && o.get("property").isJsonPrimitive()
                ? o.get("property").getAsString().replace("minecraft:", "") : "";
        if (type.equals("select") && prop.equals(property)) return true;
        for (var entry : o.entrySet()) if (selects(entry.getValue(), property)) return true;
        return false;
    }

    /**
     * The model(s) this item definition shows for the given custom model data, the way the client picks: a
     * range_dispatch takes the entry with the highest threshold at or under the value, a select the case that matches,
     * a condition its branch. Properties other than custom_model_data (damage, time, ...) can't be known here, so
     * every branch of those counts, as does each part of a composite.
     */
    private static void pick(JsonElement e, Cmd cmd, Set<String> out) {
        if (e == null || !e.isJsonObject()) return;
        JsonObject o = e.getAsJsonObject();
        String type = o.has("type") ? o.get("type").getAsString().replace("minecraft:", "") : "";
        String prop = o.has("property") ? o.get("property").getAsString().replace("minecraft:", "") : "";
        int index = o.has("index") ? o.get("index").getAsInt() : 0;
        switch (type) {
            case "model" -> { if (o.has("model")) out.add(o.get("model").getAsString()); }
            case "special" -> { if (o.has("base")) out.add(o.get("base").getAsString()); }
            case "composite" -> { if (o.has("models")) for (JsonElement m : o.getAsJsonArray("models")) pick(m, cmd, out); }
            case "range_dispatch" -> {
                if (!prop.equals("custom_model_data")) { collect(e, out); return; }
                float scale = o.has("scale") ? o.get("scale").getAsFloat() : 1;
                float value = (index < cmd.floats().size() ? cmd.floats().get(index) : 0) * scale;
                JsonElement chosen = o.get("fallback");
                float best = -Float.MAX_VALUE;
                if (o.has("entries")) {
                    // the client sorts the entries by threshold (stable, so equal ones keep their order) and shows the
                    // last one at or under the value: ">=" lets a later equal threshold win the same way
                    for (JsonElement en : o.getAsJsonArray("entries")) {
                        float th = en.getAsJsonObject().get("threshold").getAsFloat();
                        if (th <= value && th >= best) { best = th; chosen = en.getAsJsonObject().get("model"); }
                    }
                }
                if (chosen == null) out.add(MISSING);
                else pick(chosen, cmd, out);
            }
            case "select" -> {
                if (!prop.equals("custom_model_data")) { collect(e, out); return; }
                String value = index < cmd.strings().size() ? cmd.strings().get(index) : null;
                JsonElement chosen = o.get("fallback");
                if (value != null && o.has("cases")) {
                    for (JsonElement c : o.getAsJsonArray("cases")) {
                        JsonElement when = c.getAsJsonObject().get("when");
                        boolean hit = when.isJsonArray()
                                ? when.getAsJsonArray().asList().stream().anyMatch(w -> w.getAsString().equals(value))
                                : when.getAsString().equals(value);
                        if (hit) { chosen = c.getAsJsonObject().get("model"); break; }
                    }
                }
                if (chosen == null) out.add(MISSING);
                else pick(chosen, cmd, out);
            }
            case "condition" -> {
                if (!prop.equals("custom_model_data")) { collect(e, out); return; }
                boolean flag = index < cmd.flags().size() && cmd.flags().get(index);
                pick(o.get(flag ? "on_true" : "on_false"), cmd, out);
            }
            default -> collect(e, out);
        }
    }

    /** Every model an item definition can show: `model` types, and a `special` type's `base`. */
    private static void collect(JsonElement e, Set<String> out) {
        if (e == null) return;
        if (e.isJsonArray()) {
            for (JsonElement c : e.getAsJsonArray()) collect(c, out);
            return;
        }
        if (!e.isJsonObject()) return;
        JsonObject o = e.getAsJsonObject();
        String type = o.has("type") ? o.get("type").getAsString().replace("minecraft:", "") : "";
        if (type.equals("model") && o.has("model") && o.get("model").isJsonPrimitive()) out.add(o.get("model").getAsString());
        if (type.equals("special") && o.has("base")) out.add(o.get("base").getAsString());
        for (var entry : o.entrySet()) if (!entry.getKey().equals("type")) collect(entry.getValue(), out);
    }

    /**
     * One model resolved through its parents. {@code fixedGap}: the model the chain stopped at because no pack has it
     * (a vanilla parent) before any "fixed" display entry turned up, so the real frame transform isn't known; null when
     * the chain was complete (a "fixed" entry found, or a model without a parent: then there is none).
     */
    private record Resolved(List<Vector3f> corners, Map<String, JsonObject> display, String fixedGap) {}

    /**
     * A model's elements and display transforms through its parents (the nearest elements / display entry wins, per
     * context, as the client's ResolvedModel.findTopTransform does).
     */
    private Resolved resolve(String ref, List<String> problems) {
        List<Vector3f> corners = null;
        Map<String, JsonObject> display = new HashMap<>();
        String fixedGap = null;
        String at = ref;
        for (int depth = 0; at != null && depth < 32; depth++) {
            String plain = at.replace("minecraft:", "");
            // the missing model: a full cube, no display transforms
            if (plain.equals(MISSING)) {
                if (corners == null) corners = box(0, 0, 0, 16, 16, 16);
                break;
            }
            if (plain.equals("builtin/generated") || plain.equals("item/generated") || plain.equals("item/handheld")) {
                // a flat sprite: the full 16x16 face, one pixel thick
                if (corners == null) corners = box(0, 0, 7.5f, 16, 16, 8.5f);
            }
            // built into the client: no file and no display transforms of its own
            if (plain.startsWith("builtin/")) break;
            String[] k = split(at);
            JsonObject m = json("assets/" + k[0] + "/models/" + k[1] + ".json");
            if (m == null) {
                if (corners == null) problems.add("model " + at + " isn't in the packs");
                // vanilla's own file (item/generated turns sprites 180° in frames, block/block halves blocks): what it
                // says isn't known here
                if (!display.containsKey("fixed")) fixedGap = at;
                break;
            }
            if (corners == null && m.has("elements")) corners = elements(m.getAsJsonArray("elements"));
            if (m.has("display")) {
                for (var d : m.getAsJsonObject("display").entrySet()) display.putIfAbsent(d.getKey(), d.getValue().getAsJsonObject());
            }
            at = m.has("parent") ? m.get("parent").getAsString() : null;
        }
        if (corners == null) {
            problems.add("model " + ref + " has no elements (a vanilla parent the packs don't include?)");
            corners = box(0, 0, 0, 16, 16, 16);
        }
        return new Resolved(corners, display, fixedGap);
    }

    private static List<Vector3f> elements(JsonArray els) {
        List<Vector3f> out = new ArrayList<>();
        for (JsonElement e : els) {
            JsonObject el = e.getAsJsonObject();
            float[] f = floats(el.getAsJsonArray("from")), t = floats(el.getAsJsonArray("to"));
            List<Vector3f> c = box(f[0], f[1], f[2], t[0], t[1], t[2]);
            if (el.has("rotation")) {
                JsonObject r = el.getAsJsonObject("rotation");
                float[] o = r.has("origin") ? floats(r.getAsJsonArray("origin")) : new float[]{8, 8, 8};
                float angle = (float) Math.toRadians(r.has("angle") ? r.get("angle").getAsFloat() : 0);
                String axis = r.has("axis") ? r.get("axis").getAsString() : "y";
                Quaternionf q = switch (axis) {
                    case "x" -> new Quaternionf().rotationX(angle);
                    case "z" -> new Quaternionf().rotationZ(angle);
                    default -> new Quaternionf().rotationY(angle);
                };
                for (Vector3f v : c) v.sub(o[0], o[1], o[2]).rotate(q).add(o[0], o[1], o[2]);
            }
            out.addAll(c);
        }
        return out;
    }

    public static List<Vector3f> box(float x0, float y0, float z0, float x1, float y1, float z1) {
        List<Vector3f> c = new ArrayList<>(8);
        for (int i = 0; i < 8; i++) {
            c.add(new Vector3f((i & 1) == 0 ? x0 : x1, (i & 2) == 0 ? y0 : y1, (i & 4) == 0 ? z0 : z1));
        }
        return c;
    }

    static float[] floats(JsonArray a) {
        float[] f = new float[a.size()];
        for (int i = 0; i < f.length; i++) f[i] = a.get(i).getAsFloat();
        return f;
    }

    private static String[] split(String id) {
        int i = id.indexOf(':');
        return i < 0 ? new String[]{"minecraft", id} : new String[]{id.substring(0, i), id.substring(i + 1)};
    }

    /**
     * The colour slots an item definition reads (its "tints"): a custom_model_data tint (index into the item's
     * custom_model_data colors) or a dye tint (dyed_color), with its default colour as 0xRRGGBB. In tintindex order.
     */
    public record Tint(int tintIndex, boolean dye, int cmdIndex, int defaultRgb) {}

    public List<Tint> tints(String id) {
        String[] k = split(id);
        JsonObject def = json("assets/" + k[0] + "/items/" + k[1] + ".json");
        List<Tint> out = new ArrayList<>();
        if (def != null) findTints(def.get("model"), out);
        return out;
    }

    private static void findTints(JsonElement e, List<Tint> out) {
        if (e == null) return;
        if (e.isJsonArray()) { for (JsonElement c : e.getAsJsonArray()) findTints(c, out); return; }
        if (!e.isJsonObject()) return;
        JsonObject o = e.getAsJsonObject();
        if (o.has("tints") && o.get("tints").isJsonArray() && out.isEmpty()) {
            JsonArray ts = o.getAsJsonArray("tints");
            for (int i = 0; i < ts.size(); i++) {
                JsonObject t = ts.get(i).getAsJsonObject();
                String type = t.has("type") ? t.get("type").getAsString().replace("minecraft:", "") : "";
                int def = t.has("default") ? rgb(t.get("default")) : 0xFFFFFF;
                if (type.equals("custom_model_data")) out.add(new Tint(i, false, t.has("index") ? t.get("index").getAsInt() : 0, def));
                else if (type.equals("dye")) out.add(new Tint(i, true, -1, def));
            }
        }
        for (var en : o.entrySet()) if (!en.getKey().equals("tints")) findTints(en.getValue(), out);
    }

    /** A tint default: [r, g, b] floats 0-1, or a packed int. */
    static int rgb(JsonElement v) {
        if (v.isJsonArray()) {
            JsonArray a = v.getAsJsonArray();
            int r = Math.round(a.get(0).getAsFloat() * 255), g = Math.round(a.get(1).getAsFloat() * 255),
                    b = Math.round(a.get(2).getAsFloat() * 255);
            return (r << 16) | (g << 8) | b;
        }
        return v.getAsInt() & 0xFFFFFF;
    }

    /** Every item model id the packs define (`assets/<ns>/items/<path>.json`). */
    List<String> itemIds() {
        Set<String> ids = new java.util.TreeSet<>();
        for (File pack : packs) {
            try {
                if (pack.isDirectory()) {
                    File assets = new File(pack, "assets");
                    File[] spaces = assets.listFiles(File::isDirectory);
                    if (spaces == null) continue;
                    for (File ns : spaces) {
                        java.nio.file.Path items = new File(ns, "items").toPath();
                        if (!Files.isDirectory(items)) continue;
                        try (var walk = Files.walk(items)) {
                            walk.filter(f -> f.toString().endsWith(".json")).forEach(f -> {
                                String rel = items.relativize(f).toString().replace(File.separatorChar, '/');
                                ids.add(ns.getName() + ":" + rel.substring(0, rel.length() - 5));
                            });
                        }
                    }
                } else if (pack.isFile()) {
                    try (ZipFile z = new ZipFile(pack)) {
                        z.stream().map(ZipEntry::getName)
                                .filter(n -> n.startsWith("assets/") && n.endsWith(".json") && n.split("/").length > 3
                                        && n.split("/")[2].equals("items"))
                                .forEach(n -> {
                                    String[] parts = n.split("/", 4);
                                    ids.add(parts[1] + ":" + parts[3].substring(0, parts[3].length() - 5));
                                });
                    }
                }
            } catch (Exception ignored) {
                // an unreadable pack lists nothing
            }
        }
        return new ArrayList<>(ids);
    }

    // custom_model_data thresholds (/tsentity fixcmd) ----------------------------------------------------------------

    /**
     * A range_dispatch on custom_model_data that an item's definition goes through: which float it reads ({@code index}
     * into the item's custom_model_data floats), what it multiplies the value by ({@code scale}) and its thresholds,
     * in file order.
     */
    public record Dispatch(int index, float scale, List<Float> thresholds) {}

    /**
     * Every custom_model_data range_dispatch this item's definition reaches with this custom model data: the ones the
     * client actually evaluates (inside a custom_model_data select, condition or range only the branch taken; under
     * any other property every branch, since that property can't be known here). Null when no pack has the item's
     * definition (assets/ns/items/path.json).
     */
    List<Dispatch> dispatches(String id, Cmd cmd) {
        String[] k = split(id);
        JsonObject def = cachedJson("assets/" + k[0] + "/items/" + k[1] + ".json");
        if (def == null) return null;
        List<Dispatch> out = new ArrayList<>();
        dispatches(def.get("model"), cmd, out);
        return out;
    }

    private static void dispatches(JsonElement e, Cmd cmd, List<Dispatch> out) {
        if (e == null || !e.isJsonObject()) return;
        JsonObject o = e.getAsJsonObject();
        String type = o.has("type") ? o.get("type").getAsString().replace("minecraft:", "") : "";
        boolean onCmd = o.has("property") && o.get("property").getAsString().replace("minecraft:", "").equals("custom_model_data");
        int index = o.has("index") ? o.get("index").getAsInt() : 0;
        switch (type) {
            case "composite" -> { if (o.has("models")) for (JsonElement m : o.getAsJsonArray("models")) dispatches(m, cmd, out); }
            case "range_dispatch" -> {
                List<JsonElement> branches = new ArrayList<>();
                List<Float> thresholds = new ArrayList<>();
                if (o.has("entries")) {
                    for (JsonElement en : o.getAsJsonArray("entries")) {
                        thresholds.add(en.getAsJsonObject().get("threshold").getAsFloat());
                        branches.add(en.getAsJsonObject().get("model"));
                    }
                }
                if (!onCmd) {
                    for (JsonElement b : branches) dispatches(b, cmd, out);
                    dispatches(o.get("fallback"), cmd, out);
                    return;
                }
                float scale = o.has("scale") ? o.get("scale").getAsFloat() : 1;
                out.add(new Dispatch(index, scale, thresholds));
                float value = (index < cmd.floats().size() ? cmd.floats().get(index) : 0) * scale;
                JsonElement chosen = o.get("fallback");
                float best = -Float.MAX_VALUE;
                for (int i = 0; i < thresholds.size(); i++) {
                    if (thresholds.get(i) <= value && thresholds.get(i) >= best) { best = thresholds.get(i); chosen = branches.get(i); }
                }
                dispatches(chosen, cmd, out);
            }
            case "select", "condition" -> {
                // which branch a custom_model_data select or condition takes is pick's business: follow the same one
                if (onCmd) {
                    JsonElement chosen;
                    if (type.equals("condition")) {
                        chosen = o.get(index < cmd.flags().size() && cmd.flags().get(index) ? "on_true" : "on_false");
                    } else {
                        String value = index < cmd.strings().size() ? cmd.strings().get(index) : null;
                        chosen = o.get("fallback");
                        if (value != null && o.has("cases")) {
                            for (JsonElement c : o.getAsJsonArray("cases")) {
                                JsonElement when = c.getAsJsonObject().get("when");
                                boolean hit = when.isJsonArray()
                                        ? when.getAsJsonArray().asList().stream().anyMatch(w -> w.getAsString().equals(value))
                                        : when.getAsString().equals(value);
                                if (hit) { chosen = c.getAsJsonObject().get("model"); break; }
                            }
                        }
                    }
                    dispatches(chosen, cmd, out);
                    return;
                }
                if (o.has("cases")) for (JsonElement c : o.getAsJsonArray("cases")) dispatches(c.getAsJsonObject().get("model"), cmd, out);
                for (String b : new String[] {"fallback", "on_true", "on_false"}) dispatches(o.get(b), cmd, out);
            }
            default -> { }
        }
    }

    /**
     * The threshold a range_dispatch shows for this value, the way the 26.3 client picks
     * (RangeSelectItemModel.lastIndexLessOrEqual over the sorted thresholds): the highest one at or under the value,
     * not the nearest (thresholds 5 and 10: 9 shows 5's model). Null when the value is under every threshold (or NaN):
     * then the client shows the fallback.
     */
    public static Float atOrUnder(float value, List<Float> thresholds) {
        Float best = null;
        for (float t : thresholds) if (t <= value && (best == null || t >= best)) best = t;
        return best;
    }

    /**
     * Legacy item model overrides (models/item/x.json "overrides", before item definitions): the client went through
     * them in file order and used the last one whose custom_model_data predicate is at or under the item's value. Null
     * when none is.
     */
    public static Float lastAtOrUnder(float value, List<Float> inFileOrder) {
        Float hit = null;
        for (float t : inFileOrder) if (t <= value) hit = t;
        return hit;
    }

    /** One legacy override with a custom_model_data predicate: its value and the model it shows. */
    public record LegacyOverride(float value, String model) {}

    /**
     * The legacy custom_model_data overrides of an item's model (assets/ns/models/item/path.json "overrides" whose
     * predicate has custom_model_data), in file order; empty when the packs have no such file or it has none. Other
     * predicates in the same override (damage, pulling...) are ignored. 26.3 clients no longer read these at all, so
     * this only matters for packs that still carry them.
     */
    List<LegacyOverride> legacyOverrides(String id) {
        String[] k = split(id);
        JsonObject m = cachedJson("assets/" + k[0] + "/models/item/" + k[1] + ".json");
        List<LegacyOverride> out = new ArrayList<>();
        if (m == null || !m.has("overrides") || !m.get("overrides").isJsonArray()) return out;
        for (JsonElement e : m.getAsJsonArray("overrides")) {
            if (!e.isJsonObject()) continue;
            JsonObject o = e.getAsJsonObject();
            JsonObject p = o.has("predicate") && o.get("predicate").isJsonObject() ? o.getAsJsonObject("predicate") : null;
            if (p == null || !p.has("custom_model_data") || !o.has("model")) continue;
            out.add(new LegacyOverride(p.get("custom_model_data").getAsFloat(), o.get("model").getAsString()));
        }
        return out;
    }

    // vanilla things a pack redraws (culling of block displays and plain vanilla items) -------------------------------

    /** True if some pack has this file (assets/...), e.g. a vanilla block state or model it redraws. Cached. */
    boolean has(String path) {
        return cachedJson(path) != null;
    }

    /** A model's corners (model pixels, 0..16 a block) through its parents in the packs; a full block when unknown. */
    List<Vector3f> modelCorners(String ref) {
        return resolve(ref, new ArrayList<>()).corners;
    }

    /** The models a pack's block state file shows for one block state, and whether they're only turned in quarter turns. */
    record StateModels(List<String> models, boolean quarterTurnsOnly) {}

    /**
     * What a pack's block state file (assets/ns/blockstates/path.json) shows for a block state given as its
     * properties: the matching "variants" entry (all of a list, the client picks one at random) or every "multipart"
     * part whose "when" matches. A state no variant matches counts every variant (never too small). Null when no pack
     * has the file.
     */
    StateModels blockStateModels(String id, Map<String, String> props) {
        String[] k = split(id);
        JsonObject bs = cachedJson("assets/" + k[0] + "/blockstates/" + k[1] + ".json");
        if (bs == null) return null;
        List<JsonObject> applied = new ArrayList<>();
        if (bs.has("variants") && bs.get("variants").isJsonObject()) {
            List<JsonObject> all = new ArrayList<>(), hit = new ArrayList<>();
            for (var v : bs.getAsJsonObject("variants").entrySet()) {
                List<JsonObject> models = objects(v.getValue());
                all.addAll(models);
                if (variantMatches(v.getKey(), props)) hit.addAll(models);
            }
            applied.addAll(hit.isEmpty() ? all : hit);
        }
        if (bs.has("multipart") && bs.get("multipart").isJsonArray()) {
            for (JsonElement part : bs.getAsJsonArray("multipart")) {
                if (!part.isJsonObject()) continue;
                JsonObject p = part.getAsJsonObject();
                if (!p.has("when") || !p.get("when").isJsonObject() || whenMatches(p.getAsJsonObject("when"), props)) {
                    applied.addAll(objects(p.get("apply")));
                }
            }
        }
        List<String> models = new ArrayList<>();
        boolean quarter = true;
        for (JsonObject m : applied) {
            if (!m.has("model")) continue;
            models.add(m.get("model").getAsString());
            for (var e : m.entrySet()) {
                // x / y (and any newer axis) turn the model around the block's centre; only quarter turns keep a cube a cube
                if (!e.getKey().equals("model") && !e.getKey().equals("uvlock") && !e.getKey().equals("weight")) {
                    if (!e.getValue().isJsonPrimitive() || !e.getValue().getAsJsonPrimitive().isNumber()
                            || e.getValue().getAsFloat() % 90 != 0) quarter = false;
                }
            }
        }
        return new StateModels(models, quarter);
    }

    private static List<JsonObject> objects(JsonElement e) {
        List<JsonObject> out = new ArrayList<>();
        if (e == null) return out;
        if (e.isJsonObject()) out.add(e.getAsJsonObject());
        else if (e.isJsonArray()) for (JsonElement c : e.getAsJsonArray()) if (c.isJsonObject()) out.add(c.getAsJsonObject());
        return out;
    }

    /** A "variants" key ("facing=north,half=top", or "" for every state) against a block state's properties. */
    static boolean variantMatches(String key, Map<String, String> props) {
        if (key.isBlank()) return true;
        for (String kv : key.split(",")) {
            int eq = kv.indexOf('=');
            if (eq < 0 || !kv.substring(eq + 1).trim().equals(props.get(kv.substring(0, eq).trim()))) return false;
        }
        return true;
    }

    /** A multipart "when": property -> "a|b" (a leading "!" negates), or "OR" / "AND" lists of those. */
    static boolean whenMatches(JsonObject when, Map<String, String> props) {
        for (var e : when.entrySet()) {
            if (e.getKey().equals("OR") || e.getKey().equals("AND")) {
                boolean or = e.getKey().equals("OR"), any = false, all = true;
                for (JsonElement c : e.getValue().getAsJsonArray()) {
                    boolean m = c.isJsonObject() && whenMatches(c.getAsJsonObject(), props);
                    any |= m;
                    all &= m;
                }
                if (or ? !any : !all) return false;
                continue;
            }
            String want = e.getValue().getAsString(), have = props.get(e.getKey());
            boolean not = want.startsWith("!");
            boolean in = have != null && java.util.Arrays.asList((not ? want.substring(1) : want).split("\\|")).contains(have);
            if (in == not) return false;
        }
        return true;
    }

    /** Pack files read by the commands above (and the shape checks), parsed once; NONE marks a file no pack has. */
    private final Map<String, JsonObject> files = new HashMap<>();
    private static final JsonObject NONE = new JsonObject();

    private JsonObject cachedJson(String path) {
        JsonObject o = files.get(path);
        if (o == null) {
            o = json(path);
            files.put(path, o == null ? NONE : o);
        }
        return o == NONE ? null : o;
    }

    /** A file from the first pack (folder or zip) that has it. */
    private JsonObject json(String path) {
        for (File pack : packs) {
            try {
                if (pack.isDirectory()) {
                    File f = new File(pack, path);
                    if (f.isFile()) return JsonParser.parseString(Files.readString(f.toPath())).getAsJsonObject();
                } else if (pack.isFile()) {
                    try (ZipFile z = new ZipFile(pack)) {
                        ZipEntry e = z.getEntry(path);
                        if (e == null) continue;
                        try (InputStream in = z.getInputStream(e)) {
                            return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
                        }
                    }
                }
            } catch (Exception ignored) {
                // a broken file reads as missing; the problems list says which model
            }
        }
        return null;
    }
}
