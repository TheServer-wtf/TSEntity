package com.mikemik44.tsentity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import javax.imageio.ImageIO;

import org.bukkit.util.Transformation;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * /tsentity export's pure parts, without a server: the command's arguments and namespace, where a display's model
 * lands (the client's order), each drawn element's size and turn (checked corner by corner against the client's
 * transforms, the display context against FramePlacement's tested reader), block state turns, fitting into -16..32,
 * texture names, tints baked into texture copies, the files written, and what happens without the client jar. Uses
 * small synthetic packs written to a temporary folder (no real pack's files).
 */
class ModelExportTest {

    @TempDir
    Path dir;

    static final double EPS = 1e-3;

    // --- helpers --------------------------------------------------------------------------------------------

    static void write(Path root, String path, String text) throws IOException {
        Path f = root.resolve(path);
        Files.createDirectories(f.getParent());
        Files.writeString(f, text);
    }

    static byte[] png(int argb) throws IOException {
        BufferedImage img = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 2; y++) for (int x = 0; x < 2; x++) img.setRGB(x, y, argb);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    static void png(Path root, String path, int argb) throws IOException {
        Path f = root.resolve(path);
        Files.createDirectories(f.getParent());
        Files.write(f, png(argb));
    }

    static int pixel(File f) throws IOException {
        return ImageIO.read(f).getRGB(0, 0);
    }

    static Transformation t(Vector3f translation, Quaternionf left, Vector3f scale, Quaternionf right) {
        return new Transformation(translation, left, scale, right);
    }

    static Transformation identity() {
        return t(new Vector3f(), new Quaternionf(), new Vector3f(1, 1, 1), new Quaternionf());
    }

    static ModelExport.Shot block(String state, Matrix4d place) {
        return new ModelExport.Shot(true, state, null, place, List.of(), null);
    }

    static ModelExport.Shot item(String id, String context, Matrix4d place, List<Integer> colours, Integer dyed) {
        return new ModelExport.Shot(false, id, context, place, colours, dyed);
    }

    ModelExport.Builder builder(Path pack, Path jar) throws IOException {
        return new ModelExport.Builder(new ModelExport.Assets(List.of(pack.toFile()), jar == null ? null : jar.toFile()),
                "test", "tsentity");
    }

    static String cube(String from, String to, String faces) {
        return "{\"from\": " + from + ", \"to\": " + to + ", \"faces\": " + faces + "}";
    }

    static final String ALL_FACES = "{\"north\": {\"texture\": \"#all\"}, \"south\": {\"texture\": \"#all\"},"
            + " \"east\": {\"texture\": \"#all\"}, \"west\": {\"texture\": \"#all\"}, \"up\": {\"texture\": \"#all\"},"
            + " \"down\": {\"texture\": \"#all\"}}";

    static double[] arr(JsonArray a) {
        return new double[] {a.get(0).getAsDouble(), a.get(1).getAsDouble(), a.get(2).getAsDouble()};
    }

    static List<Vector3d> box(double[] f, double[] t) {
        List<Vector3d> c = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            c.add(new Vector3d((i & 1) == 0 ? f[0] : t[0], (i & 2) == 0 ? f[1] : t[1], (i & 4) == 0 ? f[2] : t[2]));
        }
        return c;
    }

    /** An exported element's corners as the client draws them: its box turned by its own rotation (Z*Y*X). */
    static List<Vector3d> drawn(JsonObject el) {
        Matrix4d r = ModelExport.Builder.elementMatrix(el);
        List<Vector3d> out = new ArrayList<>();
        for (Vector3d c : box(arr(el.getAsJsonArray("from")), arr(el.getAsJsonArray("to")))) out.add(r.transformPosition(c));
        return out;
    }

    /** A source element's corners under a model-to-export matrix (model pixels in, export pixels out). */
    static List<Vector3d> expected(Matrix4d modelToExport, JsonObject src) {
        Matrix4d m = new Matrix4d(modelToExport).mul(ModelExport.Builder.elementMatrix(src));
        List<Vector3d> out = new ArrayList<>();
        for (Vector3d c : box(arr(src.getAsJsonArray("from")), arr(src.getAsJsonArray("to")))) out.add(m.transformPosition(c));
        return out;
    }

    /** The same 8 points, in any order. */
    static void assertSameCorners(List<Vector3d> want, List<Vector3d> got) {
        assertEquals(want.size(), got.size());
        List<Vector3d> left = new ArrayList<>(got);
        for (Vector3d w : want) {
            Vector3d hit = null;
            for (Vector3d g : left) if (g.distance(w) < EPS) { hit = g; break; }
            assertNotNull(hit, "no corner at " + w + " in " + got);
            left.remove(hit);
        }
    }

    static double[] aabb(List<Vector3d> pts) {
        double[] b = {Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
        for (Vector3d p : pts) {
            b[0] = Math.min(b[0], p.x); b[1] = Math.min(b[1], p.y); b[2] = Math.min(b[2], p.z);
            b[3] = Math.max(b[3], p.x); b[4] = Math.max(b[4], p.y); b[5] = Math.max(b[5], p.z);
        }
        return b;
    }

    static void assertBox(double[] want, double[] got) {
        for (int k = 0; k < 6; k++) assertEquals(want[k], got[k], EPS, "box " + java.util.Arrays.toString(got));
    }

    static JsonObject json(File f) throws IOException {
        return JsonParser.parseString(Files.readString(f.toPath())).getAsJsonObject();
    }

    // --- the command ----------------------------------------------------------------------------------------

    static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 16, 9, 30, 5);

    static ModelExport.Request parse(String... a) {
        String[] args = new String[a.length + 1];
        args[0] = "export";
        System.arraycopy(a, 0, args, 1, a.length);
        return ModelExport.parse(args, NOW);
    }

    @Test
    void theNameIsOptionalAndMadeSafe() {
        assertEquals("build_20261216_093005", parse().name());
        assertNull(parse().radius());
        assertEquals("my_chair_", parse("My Chair!").name());
        assertEquals("___etc_passwd", parse("../etc/passwd").name());
        assertEquals(ModelExport.MAX_NAME, parse("x".repeat(200)).name().length());
        assertEquals("build_20261216_093005", parse("").name());
    }

    @Test
    void theRadiusIsTheSecondArgumentOrALoneNumber() {
        assertEquals(12.0, parse("chair", "12").radius());
        assertEquals("chair", parse("chair", "12").name());
        // a lone number is the radius, under a dated name
        assertEquals(8.0, parse("8").radius());
        assertEquals("build_20261216_093005", parse("8").name());
        // a number followed by a radius is a name
        assertEquals("8", parse("8", "16").name());
        assertEquals(16.0, parse("8", "16").radius());
        // at most 64 blocks, never negative
        assertEquals(64.0, parse("chair", "500").radius());
        assertEquals(5.0, parse("chair", "-5").radius());
        assertNotNull(parse("chair", "big").error());
        assertNotNull(parse("chair", "NaN").error());
        assertNull(parse("chair", "2.5").error());
    }

    @Test
    void theNamespaceComesFromTheConfigMadeSafe() {
        assertEquals("tsentity", ModelExport.namespace(null));
        assertEquals("tsentity", ModelExport.namespace("  "));
        assertEquals("tsentity", ModelExport.namespace(".."));
        assertEquals("my_pack", ModelExport.namespace(" My Pack "));
        assertEquals("props.v2-x", ModelExport.namespace("props.v2-x"));
        assertEquals("a_b", ModelExport.namespace("a/b"));
    }

    // --- where a display's model lands --------------------------------------------------------------------------

    @Test
    void placementIsTheClientsOrder() {
        Transformation tr = t(new Vector3f(0.25f, -0.5f, 1), new Quaternionf().rotationXYZ(0.3f, -0.7f, 0.2f),
                new Vector3f(0.5f, 2, 1.5f), new Quaternionf().rotationZ(0.4f));
        Matrix4d got = ModelExport.place(3, 4, 5, 37, -20, tr);
        // DisplayRenderer: the entity's position, Ry(-yaw) * Rx(pitch), then translation, left rotation, scale, right
        Matrix4f want = new Matrix4f().translation(3, 4, 5)
                .rotate(new Quaternionf().rotationY((float) Math.toRadians(-37)).rotateX((float) Math.toRadians(-20)))
                .translate(tr.getTranslation()).rotate(tr.getLeftRotation()).scale(tr.getScale()).rotate(tr.getRightRotation());
        assertTrue(new Matrix4d(want).equals(got, 1e-5), got + " vs " + want);
        // yaw 90 faces west: the display's own +z (its front) points to -x
        Vector3d front = ModelExport.place(0, 0, 0, 90, 0, identity()).transformDirection(new Vector3d(0, 0, 1));
        assertEquals(-1, front.x, 1e-9);
        assertEquals(0, front.z, 1e-9);
        // pitch 90 looks down: the front points to -y
        Vector3d down = ModelExport.place(0, 0, 0, 0, 90, identity()).transformDirection(new Vector3d(0, 0, 1));
        assertEquals(-1, down.y, 1e-9);
    }

    // --- drawing -----------------------------------------------------------------------------------------------

    @Test
    void aBlockStatesTurnIsAppliedAroundTheBlockMiddle() throws IOException {
        Path pack = dir.resolve("pack");
        // the north half of a block (z 0..8); facing=east turns it a quarter clockwise seen from above
        write(pack, "assets/ts/blockstates/half.json", "{\"variants\": {\"facing=north\": {\"model\": \"ts:block/half\"},"
                + " \"facing=east\": {\"model\": \"ts:block/half\", \"y\": 90},"
                + " \"facing=down\": {\"model\": \"ts:block/half\", \"x\": 90}}}");
        write(pack, "assets/ts/models/block/half.json", "{\"textures\": {\"all\": \"ts:block/rock\"}, \"elements\": ["
                + cube("[0, 0, 0]", "[16, 16, 8]", ALL_FACES) + "]}");
        ModelExport.Builder b = builder(pack, null);
        b.block(block("ts:half[facing=north,waterlogged=false]", ModelExport.place(0, 0, 0, 0, 0, identity())));
        b.block(block("ts:half[facing=east,waterlogged=false]", ModelExport.place(2, 0, 0, 0, 0, identity())));
        b.block(block("ts:half[facing=down]", ModelExport.place(4, 0, 0, 0, 0, identity())));
        assertEquals(3, b.elements.size());
        assertBox(new double[] {0, 0, 0, 16, 16, 8}, aabb(drawn(b.elements.get(0))));
        assertNull(b.elements.get(0).get("rotation"), "an unturned block needs no rotation");
        // y 90: north half -> east half, one block further on (display at x = 2 blocks)
        assertBox(new double[] {32 + 8, 0, 0, 32 + 16, 16, 16}, aabb(drawn(b.elements.get(1))));
        // x 90: the north half goes to the bottom (as vanilla's piston, north-facing in its model, faces down with x 90)
        assertBox(new double[] {64, 0, 0, 64 + 16, 8, 16}, aabb(drawn(b.elements.get(2))));
    }

    @Test
    void everyCubeKeepsItsSizeAndTurnUnderAnyPose() throws IOException {
        Path pack = dir.resolve("pack");
        // three cubes: plain, an old-style axis/angle turn with rescale, and a 26.x x/y/z turn
        String plain = cube("[1, 2, 3]", "[9, 6, 15]", ALL_FACES);
        String old = "{\"from\": [4, 0, 4], \"to\": [12, 16, 12], \"rotation\": {\"origin\": [8, 8, 8], \"axis\": \"y\","
                + " \"angle\": 22.5, \"rescale\": true}, \"faces\": " + ALL_FACES + "}";
        String modern = "{\"from\": [2, 2, 6], \"to\": [14, 4, 10], \"rotation\": {\"origin\": [8, 3, 8], \"x\": 30,"
                + " \"y\": -45, \"z\": 10}, \"faces\": " + ALL_FACES + "}";
        write(pack, "assets/ts/blockstates/prop.json", "{\"variants\": {\"\": {\"model\": \"ts:block/prop\"}}}");
        write(pack, "assets/ts/models/block/prop.json", "{\"textures\": {\"all\": \"ts:block/rock\"}, \"elements\": ["
                + plain + ", " + old + ", " + modern + "]}");
        List<JsonObject> sources = List.of(JsonParser.parseString(plain).getAsJsonObject(),
                JsonParser.parseString(old).getAsJsonObject(), JsonParser.parseString(modern).getAsJsonObject());
        List<Matrix4d> poses = List.of(
                ModelExport.place(0.5, 0, -0.25, 0, 0, identity()),
                ModelExport.place(1, 2, 3, 37, -20, t(new Vector3f(0.1f, 0.2f, -0.3f),
                        new Quaternionf().rotationXYZ(0.4f, 1.1f, -0.6f), new Vector3f(0.5f, 0.5f, 0.5f), new Quaternionf())),
                ModelExport.place(0, 0, 0, -90, 90, identity()),
                // stretched along its own axes, then turned: still a box for an unturned cube (a stretch after a cube's
                // own turn is a shear, which no box can show; the export keeps the nearest box there)
                ModelExport.place(0, 0, 0, 180, 45, t(new Vector3f(), new Quaternionf().rotationAxis(0.9f, 1, 2, 3),
                        new Vector3f(2, 0.5f, 1.25f), new Quaternionf())));
        for (int p = 0; p < poses.size(); p++) {
            Matrix4d pose = poses.get(p);
            ModelExport.Builder b = builder(pack, null);
            b.block(block("ts:prop", pose));
            assertEquals(3, b.elements.size());
            // model pixels -> export pixels: S(16) * pose * S(1/16) (no block state turn here)
            Matrix4d m = new Matrix4d().scale(16).mul(pose).scale(1 / 16.0);
            int exact = p == poses.size() - 1 ? 1 : 3;
            for (int i = 0; i < exact; i++) assertSameCorners(expected(m, sources.get(i)), drawn(b.elements.get(i)));
            assertEquals(0, b.mirrored);
        }
    }

    @Test
    void anItemDisplayTurnsHalfATurnAndAppliesItsDisplayContext() throws IOException {
        Path pack = dir.resolve("pack");
        String el = cube("[0, 0, 0]", "[16, 8, 4]", ALL_FACES);
        write(pack, "assets/ts/items/lamp.json", "{\"model\": {\"type\": \"minecraft:model\", \"model\": \"ts:item/lamp\"}}");
        write(pack, "assets/ts/models/item/lamp.json", "{\"textures\": {\"all\": \"ts:item/lamp\"}, \"elements\": [" + el
                + "], \"display\": {\"fixed\": {\"rotation\": [-90, 45, 10], \"translation\": [0, 2, 100],"
                + " \"scale\": [0.5, 0.75, 9]}}}");
        Matrix4d pose = ModelExport.place(0, 1, 0, 30, 0, identity());
        JsonObject src = JsonParser.parseString(el).getAsJsonObject();
        // fixed: the model's display.fixed, read as the 26.3 client reads it (FramePlacement.itemTransform, tested
        // against the client: translation clamped to 5 blocks, scale to 4)
        ModelExport.Builder b = builder(pack, null);
        b.item(item("ts:lamp", "fixed", pose, List.of(), null));
        Matrix4d fixed = new Matrix4d(FramePlacement.itemTransform(new float[] {0, 2, 100}, new float[] {-90, 45, 10},
                new float[] {0.5f, 0.75f, 9}));
        Matrix4d m = new Matrix4d().scale(16).mul(pose).rotateY(Math.PI).mul(fixed).translate(-0.5, -0.5, -0.5).scale(1 / 16.0);
        assertSameCorners(expected(m, src), drawn(b.elements.get(0)));
        // none: no display transform, only the half turn and the centring
        ModelExport.Builder n = builder(pack, null);
        n.item(item("ts:lamp", "none", pose, List.of(), null));
        Matrix4d none = new Matrix4d().scale(16).mul(pose).rotateY(Math.PI).translate(-0.5, -0.5, -0.5).scale(1 / 16.0);
        assertSameCorners(expected(none, src), drawn(n.elements.get(0)));
        // a left-hand context the model doesn't set takes the right hand's (none set here: same as none)
        ModelExport.Builder l = builder(pack, null);
        l.item(item("ts:lamp", "thirdperson_lefthand", pose, List.of(), null));
        assertSameCorners(expected(none, src), drawn(l.elements.get(0)));
    }

    @Test
    void aHalfTurnReadsAsYRatherThanXAndZ() throws IOException {
        Path pack = dir.resolve("pack");
        write(pack, "assets/ts/blockstates/prop.json", "{\"variants\": {\"\": {\"model\": \"ts:block/prop\"}}}");
        write(pack, "assets/ts/models/block/prop.json", "{\"textures\": {\"all\": \"ts:block/rock\"}, \"elements\": ["
                + cube("[0, 0, 0]", "[16, 16, 8]", ALL_FACES) + "]}");
        ModelExport.Builder b = builder(pack, null);
        b.block(block("ts:prop", ModelExport.place(0, 0, 0, 180, 0, identity())));
        JsonObject r = b.elements.get(0).getAsJsonObject("rotation");
        assertEquals(0, r.get("x").getAsDouble(), 1e-9);
        assertEquals(180, Math.abs(r.get("y").getAsDouble()), 1e-9);
        assertEquals(0, r.get("z").getAsDouble(), 1e-9);
    }

    // --- fitting into -16..32 ------------------------------------------------------------------------------------

    static JsonObject element(double[] from, double[] to) {
        JsonObject el = new JsonObject();
        el.add("from", ModelExport.Builder.jarr(from));
        el.add("to", ModelExport.Builder.jarr(to));
        return el;
    }

    @Test
    void aSmallBuildMovesByWholeBlocksIntoTheFirstBlock() throws IOException {
        Path pack = dir.resolve("pack");
        Files.createDirectories(pack);
        ModelExport.Builder b = builder(pack, null);
        b.elements.add(element(new double[] {40, -20, 3}, new double[] {56, -4, 19}));
        b.elements.add(element(new double[] {56, -4, 3}, new double[] {60, 12, 5}));
        assertEquals(1, b.fit());
        // x: lowest part 40 -> 8 (two blocks back); z: 3 stays (already in the first block); y: -20 would go to 12
        // and the top (12) to 44, past 32, so one block lower: -4..28
        assertEquals(List.of(8.0, -4.0, 3.0), list(b.elements.get(0).getAsJsonArray("from")));
        assertEquals(List.of(24.0, 12.0, 19.0), list(b.elements.get(0).getAsJsonArray("to")));
        assertEquals(List.of(28.0, 28.0, 5.0), list(b.elements.get(1).getAsJsonArray("to")));
    }

    @Test
    void aBigBuildIsScaledDownCentredAndItsDisplayScalesItBack() throws IOException {
        Path pack = dir.resolve("pack");
        write(pack, "assets/ts/blockstates/rock.json", "{\"variants\": {\"\": {\"model\": \"ts:block/rock\"}}}");
        write(pack, "assets/ts/models/block/rock.json", "{\"textures\": {\"all\": \"ts:block/rock\"}, \"elements\": ["
                + cube("[0, 0, 0]", "[16, 16, 16]", ALL_FACES) + "]}");
        png(pack, "assets/ts/textures/block/rock.png", 0xFF808080);
        ModelExport.Builder b = builder(pack, null);
        // two blocks 5 apart: a 6 block (96 pixel) span -> half size
        List<ModelExport.Shot> shots = List.of(block("ts:rock", ModelExport.place(0, 0, 0, 0, 0, identity())),
                block("ts:rock", ModelExport.place(5, 0, 0, 0, 0, identity())));
        File out = dir.resolve("out").toFile();
        String msg = b.build(shots, out, "exports/test");
        assertTrue(msg.contains("scaled to 0.5x"), msg);
        JsonObject model = json(new File(out, "test.json"));
        JsonArray els = model.getAsJsonArray("elements");
        // x 0..96 -> -16..32, centred on 8; y and z 0..16 -> 4..12
        assertEquals(List.of(-16.0, 4.0, 4.0), list(els.get(0).getAsJsonObject().getAsJsonArray("from")));
        assertEquals(List.of(32.0, 12.0, 12.0), list(els.get(1).getAsJsonObject().getAsJsonArray("to")));
        for (String ctx : List.of("fixed", "ground", "head", "gui", "thirdperson_righthand", "firstperson_righthand")) {
            assertEquals(List.of(2.0, 2.0, 2.0), list(model.getAsJsonObject("display").getAsJsonObject(ctx).getAsJsonArray("scale")));
        }
    }

    static List<Double> list(JsonArray a) {
        List<Double> out = new ArrayList<>();
        a.forEach(e -> out.add(e.getAsDouble()));
        return out;
    }

    // --- textures --------------------------------------------------------------------------------------------

    @Test
    void textureKeysAreTheFileNameThenTheFolderThenANumber() {
        Map<String, String> k = ModelExport.Builder.textureKeys(List.of("minecraft:block/oak_planks",
                "minecraft:item/oak_planks", "ts:block/oak_planks", "ts2:block/oak_planks", "ts:stone"));
        assertEquals("oak_planks", k.get("minecraft:block/oak_planks"));
        assertEquals("item_oak_planks", k.get("minecraft:item/oak_planks"));
        assertEquals("block_oak_planks", k.get("ts:block/oak_planks"));
        assertEquals("oak_planks_2", k.get("ts2:block/oak_planks"));
        assertEquals("stone", k.get("ts:stone"));
    }

    @Test
    void tintedTexturesGetTheirOwnNameUnderTheExport() {
        assertEquals("tsentity:exported/chair/grass_block_top_91bd59",
                ModelExport.Builder.bakedName("tsentity", "chair", "minecraft:block/grass_block_top", 0xFF91BD59));
        assertEquals("props:exported/x/leaf_00ff00", ModelExport.Builder.bakedName("props", "x", "ts:leaf", 0x00FF00));
    }

    @Test
    void aTintIsMultipliedIntoTheTextureAlphaKept() throws IOException {
        byte[] baked = ModelExport.Builder.multiply(png(0x80C86432), 0x808080);
        int c = ImageIO.read(new java.io.ByteArrayInputStream(baked)).getRGB(0, 0);
        assertEquals(0x80, c >>> 24);
        assertEquals(200 * 128 / 255, c >> 16 & 255);
        assertEquals(100 * 128 / 255, c >> 8 & 255);
        assertEquals(50 * 128 / 255, c & 255);
    }

    @Test
    void tintColoursComeFromTheItemElseTheDefaults() {
        ModelExport.Shot s = item("ts:x", "none", new Matrix4d(), List.of(0xFF0000), 0x00FF00);
        JsonObject cmd0 = JsonParser.parseString("{\"type\": \"minecraft:custom_model_data\", \"default\": 255}").getAsJsonObject();
        JsonObject cmd1 = JsonParser.parseString("{\"type\": \"custom_model_data\", \"index\": 1, \"default\": [0, 0, 1]}").getAsJsonObject();
        JsonObject dye = JsonParser.parseString("{\"type\": \"minecraft:dye\", \"default\": -1}").getAsJsonObject();
        JsonObject constant = JsonParser.parseString("{\"type\": \"minecraft:constant\", \"value\": [1, 0.5, 0]}").getAsJsonObject();
        assertEquals(0xFF0000, ModelExport.Builder.tintOf(cmd0, s));
        assertEquals(0x0000FF, ModelExport.Builder.tintOf(cmd1, s));          // no colour 1: the default
        assertEquals(0x00FF00, ModelExport.Builder.tintOf(dye, s));
        assertEquals(0xFF8000, ModelExport.Builder.tintOf(constant, s));
        assertEquals(0xFFFFFF, ModelExport.Builder.tintOf(dye, item("ts:x", "none", new Matrix4d(), List.of(), null)));
        // vanilla's plains colours for block displays
        assertEquals(0x77AB2F, ModelExport.Builder.blockTint("minecraft:oak_leaves"));
        assertEquals(0x80A755, ModelExport.Builder.blockTint("birch_leaves"));
        assertEquals(0x91BD59, ModelExport.Builder.blockTint("minecraft:grass_block"));
        assertNull(ModelExport.Builder.blockTint("minecraft:cherry_leaves"));
        assertNull(ModelExport.Builder.blockTint("minecraft:stone"));
    }

    // --- the files -------------------------------------------------------------------------------------------

    static void zip(Path zip, Map<String, byte[]> files) throws IOException {
        try (OutputStream o = Files.newOutputStream(zip); ZipOutputStream z = new ZipOutputStream(o)) {
            for (var e : files.entrySet()) {
                z.putNextEntry(new ZipEntry(e.getKey()));
                z.write(e.getValue());
                z.closeEntry();
            }
        }
    }

    static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void theExportWritesTheModelItsItemDefinitionAndEveryTexture() throws IOException {
        // the pack is a zip; the "client jar" a folder holding vanilla's texture
        Path pack = dir.resolve("pack.zip");
        String faces = "{\"north\": {\"texture\": \"#side\"}, \"south\": {\"texture\": \"#side\"}, \"up\": {\"texture\":"
                + " \"#top\", \"tintindex\": 0}, \"down\": {\"texture\": \"#bottom\"}}";
        zip(pack, Map.of(
                "pack.mcmeta", utf8("{}"),
                "assets/ts/items/planter.json", utf8("{\"model\": {\"type\": \"minecraft:model\", \"model\": \"ts:item/planter\","
                        + " \"tints\": [{\"type\": \"minecraft:custom_model_data\", \"default\": 16777215}]}}"),
                "assets/ts/models/item/planter.json", utf8("{\"textures\": {\"side\": \"ts:block/planter\", \"top\":"
                        + " \"ts:block/soil\", \"bottom\": \"minecraft:block/stone\"}, \"elements\": ["
                        + cube("[0, 0, 0]", "[16, 8, 16]", faces) + "]}"),
                "assets/ts/textures/block/planter.png", png(0xFFFFFFFF),
                "assets/ts/textures/block/planter.png.mcmeta", utf8("{\"animation\": {}}"),
                "assets/ts/textures/block/soil.png", png(0xFFFFFFFF)));
        Path jar = dir.resolve("client");
        png(jar, "assets/minecraft/textures/block/stone.png", 0xFF7F7F7F);
        ModelExport.Builder b = new ModelExport.Builder(new ModelExport.Assets(List.of(pack.toFile()), jar.toFile()),
                "planter", "props");
        File out = dir.resolve("out").toFile();
        String msg = b.build(List.of(item("ts:planter", "none", ModelExport.place(0, 0, 0, 0, 0, identity()),
                List.of(0x336699), null)), out, "plugins/TSEntity/exports/planter");
        b.a.close();
        assertTrue(msg.startsWith("Exported planter.json: 1 elements, 3 textures (2 copied, 1 tinted) from 1 displays"), msg);
        assertTrue(msg.contains("plugins/TSEntity/exports/planter"), msg);
        assertTrue(msg.contains("assets/props/models/exported/planter.json"), msg);

        File model = new File(out, "assets/props/models/exported/planter.json");
        assertEquals(Files.readString(model.toPath()), Files.readString(new File(out, "planter.json").toPath()));
        JsonObject m = json(model);
        assertEquals("Exported by TSEntity from 1 displays", m.get("credit").getAsString());
        JsonObject tex = m.getAsJsonObject("textures");
        assertEquals("ts:block/planter", tex.get("planter").getAsString());
        assertEquals("minecraft:block/stone", tex.get("stone").getAsString());
        assertEquals("props:exported/planter/soil_336699", tex.get("soil_336699").getAsString());
        assertEquals("ts:block/planter", tex.get("particle").getAsString());   // used by two faces, the most
        JsonObject up = m.getAsJsonArray("elements").get(0).getAsJsonObject().getAsJsonObject("faces").getAsJsonObject("up");
        assertEquals("#soil_336699", up.get("texture").getAsString());
        assertFalse(up.has("tintindex"), "a baked tint leaves no tintindex");
        assertNull(m.get("display"), "a build that fits needs no display scale");

        JsonObject itemDef = json(new File(out, "assets/props/items/exported/planter.json"));
        assertEquals("props:exported/planter", itemDef.getAsJsonObject("model").get("model").getAsString());
        assertTrue(new File(out, "assets/ts/textures/block/planter.png").isFile());
        assertTrue(new File(out, "assets/ts/textures/block/planter.png.mcmeta").isFile());
        assertEquals(0xFF7F7F7F, pixel(new File(out, "assets/minecraft/textures/block/stone.png")));
        assertEquals(0xFF336699, pixel(new File(out, "assets/props/textures/exported/planter/soil_336699.png")));
        assertTrue(b.missing.isEmpty(), b.missing.toString());
    }

    @Test
    void theFirstPackHoldingAFileWins() throws IOException {
        Path first = dir.resolve("first"), second = dir.resolve("second.zip");
        write(first, "assets/ts/models/a.json", "{\"textures\": {\"x\": \"ts:first\"}}");
        zip(second, Map.of("assets/ts/models/a.json", utf8("{\"textures\": {\"x\": \"ts:second\"}}"),
                "assets/ts/models/b.json", utf8("{\"textures\": {\"x\": \"ts:only_second\"}}")));
        try (ModelExport.Assets a = new ModelExport.Assets(List.of(dir.resolve("not_downloaded_yet.zip").toFile(),
                first.toFile(), second.toFile()), null)) {
            assertEquals("ts:first", a.json("assets/ts/models/a.json").getAsJsonObject("textures").get("x").getAsString());
            assertEquals("ts:only_second", a.json("assets/ts/models/b.json").getAsJsonObject("textures").get("x").getAsString());
            assertNull(a.json("assets/ts/models/c.json"));
            assertFalse(a.vanilla);
        }
    }

    // --- without the client jar --------------------------------------------------------------------------------

    @Test
    void withoutTheClientJarVanillaPartsAreListedAndTheRestExported() throws IOException {
        Path pack = dir.resolve("pack");
        // drawn: a pack model with its own cube, one face showing a vanilla texture the pack doesn't have
        write(pack, "assets/ts/items/crate.json", "{\"model\": {\"type\": \"minecraft:model\", \"model\": \"ts:item/crate\"}}");
        write(pack, "assets/ts/models/item/crate.json", "{\"parent\": \"minecraft:block/block\", \"textures\": {\"all\":"
                + " \"ts:block/crate\", \"lid\": \"minecraft:block/oak_planks\"}, \"elements\": [" + cube("[0, 0, 0]",
                "[16, 16, 16]", "{\"north\": {\"texture\": \"#all\"}, \"up\": {\"texture\": \"#lid\"}}") + "]}");
        png(pack, "assets/ts/textures/block/crate.png", 0xFF00FF00);
        // drawn: a flat sprite on vanilla's item/generated (known without the jar)
        write(pack, "assets/ts/items/sign.json", "{\"model\": {\"type\": \"minecraft:model\", \"model\": \"ts:item/sign\"}}");
        write(pack, "assets/ts/models/item/sign.json", "{\"parent\": \"item/generated\", \"textures\": {\"layer0\": \"ts:item/sign\"}}");
        png(pack, "assets/ts/textures/item/sign.png", 0xFFFF0000);
        // left out: a pack block on vanilla's cube_all (its cube is vanilla's)
        write(pack, "assets/ts/items/brick.json", "{\"model\": {\"type\": \"minecraft:model\", \"model\": \"ts:block/brick\"}}");
        write(pack, "assets/ts/models/block/brick.json", "{\"parent\": \"minecraft:block/cube_all\", \"textures\": {\"all\": \"ts:block/brick\"}}");
        // left out: drawn by code
        write(pack, "assets/ts/items/chest.json", "{\"model\": {\"type\": \"minecraft:special\", \"base\": \"ts:item/chest\","
                + " \"model\": {\"type\": \"minecraft:chest\", \"texture\": \"minecraft:normal\"}}}");
        Matrix4d at = ModelExport.place(0, 0, 0, 0, 0, identity());
        List<ModelExport.Shot> shots = List.of(
                item("ts:crate", "fixed", at, List.of(), null),
                item("ts:sign", "fixed", ModelExport.place(1, 0, 0, 0, 0, identity()), List.of(), null),
                item("ts:brick", "none", at, List.of(), null),
                item("ts:chest", "none", at, List.of(), null),
                block("minecraft:stone", at),
                block("minecraft:oak_stairs[facing=north,half=bottom]", at),
                block("minecraft:oak_stairs[facing=east,half=bottom]", at),
                item("minecraft:air", "none", at, List.of(), null),
                block("minecraft:air", at));
        ModelExport.Builder b = builder(pack, null);
        File out = dir.resolve("out").toFile();
        String msg = b.build(shots, out, "plugins/TSEntity/exports/test");

        // the crate (1 cube) and the sign (1 pane) are drawn
        assertEquals(2, b.elements.size(), msg);
        assertTrue(msg.startsWith("Exported test.json: 2 elements"), msg);
        // block/block's frame transform (half size) still applies to the crate in fixed mode: 16 -> 8 pixels across
        double[] crate = aabb(drawn(b.elements.get(0)));
        assertEquals(8, crate[3] - crate[0], EPS);
        // item/generated's frame transform turns the sprite half a turn (back to front) but keeps it full size
        double[] sign = aabb(drawn(b.elements.get(1)));
        assertEquals(16, sign[3] - sign[0], EPS);

        assertEquals(ModelExport.Builder.NEEDS_JAR, b.why.get("minecraft:stone"));
        assertEquals(ModelExport.Builder.NEEDS_JAR, b.why.get("minecraft:oak_stairs"));
        assertEquals(2, b.skipped.get("minecraft:oak_stairs"));
        assertTrue(b.why.get("ts:brick").contains("minecraft:block/cube_all"), b.why.get("ts:brick"));
        assertTrue(b.why.get("ts:brick").contains("Minecraft's own models"), b.why.get("ts:brick"));
        assertEquals(ModelExport.Builder.BY_CODE, b.why.get("ts:chest"));
        assertEquals("shows nothing", b.why.get("minecraft:air"));
        assertTrue(msg.contains("left out: "), msg);
        assertTrue(msg.contains("minecraft:oak_stairs x2"), msg);
        // the vanilla texture stays named on its face and is listed, not copied
        assertEquals(ModelExport.Builder.TEXTURE_NEEDS_JAR, b.missing.get("minecraft:block/oak_planks"));
        assertTrue(msg.contains("textures not found"), msg);
        assertTrue(msg.contains("minecraft:block/oak_planks"), msg);
        assertFalse(new File(out, "assets/minecraft").exists());
        assertTrue(new File(out, "assets/ts/textures/block/crate.png").isFile());
        assertTrue(json(new File(out, "test.json")).getAsJsonObject("textures").has("oak_planks"));
    }

    @Test
    void nothingDrawableIsSaidSoAndWritesNothing() throws IOException {
        Path pack = dir.resolve("pack");
        Files.createDirectories(pack);
        ModelExport.Builder b = builder(pack, null);
        File out = dir.resolve("out").toFile();
        String msg = b.build(List.of(block("minecraft:stone", ModelExport.place(0, 0, 0, 0, 0, identity()))), out, "x");
        assertTrue(msg.startsWith("Nothing to export"), msg);
        assertTrue(msg.contains("Minecraft's own models"), msg);
        assertTrue(b.needsVanilla(), "the chat offers to fetch them");
        assertFalse(out.exists());
    }

    @Test
    void withNothingToReadTheExportSaysWhere() throws IOException {
        IOException e = assertThrows(IOException.class,
                () -> new ModelExport.Assets(List.of(dir.resolve("nope.zip").toFile()), null));
        assertTrue(e.getMessage().contains("packs"), e.getMessage());
        // a client jar that isn't there: noted, the packs still read
        Path pack = dir.resolve("pack");
        Files.createDirectories(pack);
        try (ModelExport.Assets a = new ModelExport.Assets(List.of(pack.toFile()), dir.resolve("client.jar").toFile())) {
            assertFalse(a.vanilla);
            assertTrue(a.problems.get(0).contains("export.client-jar not found"), a.problems.toString());
        }
    }

    // --- safety ------------------------------------------------------------------------------------------------

    @Test
    void texturesNeverWriteOutsideTheExport() throws IOException {
        assertTrue(ModelExport.safeId("minecraft:block/stone"));
        assertTrue(ModelExport.safeId("block/stone"));
        assertTrue(ModelExport.safeId("ts:exported/x/a_ff0000"));
        assertFalse(ModelExport.safeId("ts:../../plugins/evil"));
        assertFalse(ModelExport.safeId("ts:/root"));
        assertFalse(ModelExport.safeId("..:block/stone"));
        assertFalse(ModelExport.safeId("ts:Block/Stone"));
        assertFalse(ModelExport.safeId("ts:a\\..\\b"));
        File root = dir.resolve("out").toFile();
        assertThrows(IOException.class, () -> ModelExport.Builder.write(root, "../outside.json", new byte[0]));
        ModelExport.Builder.write(root, "assets/ts/inside.json", new byte[0]);
        assertTrue(new File(root, "assets/ts/inside.json").isFile());
    }

    @Test
    void chatNumbersReadPlainly() {
        assertEquals("8", ModelExport.blocks(8.0));
        assertEquals("12.5", ModelExport.blocks(12.5));
        assertEquals(0.0, ModelExport.round(-0.00001));      // no -0.0 in the model
    }
}
