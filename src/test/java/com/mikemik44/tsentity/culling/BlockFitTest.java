package com.mikemik44.tsentity.culling;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;

import com.google.gson.JsonParser;
import org.bukkit.entity.Display;
import org.bukkit.util.Transformation;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Box fitting without a custom model (1.4.0): block displays (their block drawn from the entity's corner), vanilla
 * stand-ins for plain items, the block state reading for blocks a pack redraws, and a check that moving the fit onto
 * Extent / size left every existing box exactly as it was.
 */
class BlockFitTest {

    static final float EPS = 1e-5f;

    static Transformation transform(Vector3f translation, Vector3f scale) {
        return new Transformation(translation, new Quaternionf(), scale, new Quaternionf());
    }

    /** {width, height, below} for a full block shown by a FIXED block display, with no margin. */
    static float[] blockBox(float yaw, Transformation t) {
        Culling.Extent e = new Culling.Extent();
        e.add(Culling.displayMatrix(Display.Billboard.FIXED, yaw, 0, t).scale(1 / 16f), Vanilla.CUBE);
        return Culling.size(e, Display.Billboard.FIXED, true, false, 0);
    }

    @Test
    void aFullBlockIsMeasuredFromTheEntitysCorner() {
        // translation (-0.5, 0, -0.5), scale (2, 1, 2): the block spans x and z -0.5..1.5, off the entity's middle, so
        // the square box must reach 1.5 out: 2 * 1.5 = 3 across, minus the client's padding of 0.5 a side
        float[] b = blockBox(0, transform(new Vector3f(-0.5f, 0, -0.5f), new Vector3f(2, 1, 2)));
        assertEquals(2f, b[0], EPS);
        assertEquals(0.5f, b[1], EPS);       // 1 high, minus the padding above
        assertEquals(0f, b[2], EPS);
    }

    @Test
    void aCentredScaledBlockGetsItsOwnSpan() {
        // translation (-1, 0, -1), scale (2, 3, 2): centred on the entity, 2 across and 3 high
        float[] b = blockBox(0, transform(new Vector3f(-1, 0, -1), new Vector3f(2, 3, 2)));
        assertEquals(1f, b[0], EPS);
        assertEquals(2.5f, b[1], EPS);
        // a plain block at the entity: 1 across from its corner, so the box must reach x and z = 1
        float[] plain = blockBox(0, transform(new Vector3f(), new Vector3f(1, 1, 1)));
        assertEquals(1f, plain[0], EPS);
        assertEquals(0.5f, plain[1], EPS);
    }

    @Test
    void yawTurnsTheBlockAroundTheEntitysCorner() {
        // yaw 90 turns the block from x 0..1 to x -1..0 (the client's Ry(-yaw)); the box is the same size
        Culling.Extent e = new Culling.Extent();
        e.add(Culling.displayMatrix(Display.Billboard.FIXED, 90, 0, transform(new Vector3f(), new Vector3f(1, 1, 1)))
                .scale(1 / 16f), Vanilla.CUBE);
        assertEquals(-1f, e.minX, EPS);
        assertEquals(0f, e.maxX, EPS);
        assertEquals(0f, e.minZ, EPS);
        assertEquals(1f, e.maxZ, EPS);
        float[] b = Culling.size(e, Display.Billboard.FIXED, true, false, 0);
        assertEquals(1f, b[0], EPS);
        // a billboard ignores yaw and is sized for every angle: reach sqrt(3) from the corner
        Culling.Extent turning = new Culling.Extent();
        turning.add(Culling.displayMatrix(Display.Billboard.CENTER, 90, 0, transform(new Vector3f(), new Vector3f(1, 1, 1)))
                .scale(1 / 16f), Vanilla.CUBE);
        float[] bb = Culling.size(turning, Display.Billboard.CENTER, true, false, 0);
        assertEquals((float) (2 * Math.sqrt(3) - 1), bb[0], EPS);
    }

    /** The fit as it was written before 1.4.0 (Culling.fit, item displays only), for the regression check below. */
    static float[] oldFit(Matrix4f m, List<Vector3f> corners, Display.Billboard billboard, boolean assumePositioned,
                          boolean riding, float margin) {
        final float PAD = Culling.PAD, MIN = Culling.MIN;
        float maxH = 0, maxY = 0, minY = Float.MAX_VALUE, maxR = 0;
        float minX = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, minZ = Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        Vector3f v = new Vector3f();
        for (Vector3f c : corners) {
            m.transformPosition(c, v);
            minX = Math.min(minX, v.x); maxX = Math.max(maxX, v.x);
            minZ = Math.min(minZ, v.z); maxZ = Math.max(maxZ, v.z);
            maxH = Math.max(maxH, Math.max(Math.abs(v.x), Math.abs(v.z)));
            maxY = Math.max(maxY, v.y);
            minY = Math.min(minY, v.y);
            maxR = Math.max(maxR, v.length());
        }
        float width, height;
        if (billboard != Display.Billboard.FIXED) {
            width = 2 * maxR;
            height = maxR;
        } else if (assumePositioned && !riding) {
            width = Math.max(maxX - minX, maxZ - minZ);
            if (Math.hypot((minX + maxX) / 2, (minZ + maxZ) / 2) > 0.05) width = 2 * maxH;
            height = Math.max(maxY, maxY - minY - PAD);
        } else {
            width = 2 * maxH;
            height = maxY;
        }
        float below = Math.max(0, -minY - PAD);
        return new float[] {Math.max(MIN, width + 2 * margin - 2 * PAD), Math.max(MIN, height + margin - PAD), below,
                (minX + maxX) / 2, (minZ + maxZ) / 2};
    }

    /** The old entity matrix (before displayMatrix was split out of it). */
    static Matrix4f oldEntityMatrix(Display.Billboard billboard, float yaw, float pitch, Transformation t) {
        Matrix4f m = new Matrix4f();
        if (billboard == Display.Billboard.FIXED) {
            m.rotate(new Quaternionf().rotationY(Culling.rad(-yaw)).rotateX(Culling.rad(pitch)));
        }
        m.translate(t.getTranslation()).rotate(t.getLeftRotation()).scale(t.getScale()).rotate(t.getRightRotation());
        return m.rotateY((float) Math.PI);
    }

    @Test
    void existingBoxesComeOutBitForBitTheSame() {
        Random r = new Random(1234);
        for (int run = 0; run < 3000; run++) {
            Display.Billboard billboard = Display.Billboard.values()[r.nextInt(Display.Billboard.values().length)];
            float yaw = r.nextFloat() * 360 - 180, pitch = r.nextFloat() * 180 - 90;
            Transformation t = new Transformation(
                    new Vector3f(r.nextFloat() * 4 - 2, r.nextFloat() * 4 - 2, r.nextFloat() * 4 - 2),
                    new Quaternionf().rotateXYZ(r.nextFloat() * 6, r.nextFloat() * 6, r.nextFloat() * 6),
                    new Vector3f(r.nextFloat() * 3, r.nextFloat() * 3, r.nextFloat() * 3),
                    new Quaternionf().rotateXYZ(r.nextFloat() * 6, r.nextFloat() * 6, r.nextFloat() * 6));
            List<Vector3f> corners = new ArrayList<>();
            int boxes = 1 + r.nextInt(4);
            for (int i = 0; i < boxes; i++) {
                float x = r.nextFloat() * 32 - 8, y = r.nextFloat() * 32 - 8, z = r.nextFloat() * 32 - 8;
                corners.addAll(Models.box(x, y, z, x + r.nextFloat() * 16, y + r.nextFloat() * 16, z + r.nextFloat() * 16));
            }
            boolean positioned = r.nextBoolean(), riding = r.nextBoolean();
            float margin = r.nextBoolean() ? 0 : 0.05f;

            Matrix4f mode = new Matrix4f().rotateY(r.nextFloat()).scale(0.5f + r.nextFloat());
            Matrix4f oldM = oldEntityMatrix(billboard, yaw, pitch, t);
            oldM.mul(mode).translate(-0.5f, -0.5f, -0.5f).scale(1 / 16f);
            float[] want = oldFit(oldM, corners, billboard, positioned, riding, margin);

            Matrix4f newM = new Matrix4f(Culling.displayMatrix(billboard, yaw, pitch, t)).rotateY((float) Math.PI);
            newM.mul(mode).translate(-0.5f, -0.5f, -0.5f).scale(1 / 16f);
            Culling.Extent e = new Culling.Extent();
            e.add(newM, corners);
            float[] got = Culling.size(e, billboard, positioned, riding, margin);
            for (int i = 0; i < 3; i++) {
                assertEquals(Float.floatToIntBits(want[i]), Float.floatToIntBits(got[i]), "run " + run + " value " + i);
            }
            assertEquals(Float.floatToIntBits(want[3]), Float.floatToIntBits((e.minX + e.maxX) / 2));
            assertEquals(Float.floatToIntBits(want[4]), Float.floatToIntBits((e.minZ + e.maxZ) / 2));
        }
    }

    @Test
    void blockKinds() {
        assertEquals(Vanilla.BlockKind.SHAPED, Vanilla.blockKind("STONE"));
        assertEquals(Vanilla.BlockKind.SHAPED, Vanilla.blockKind("OAK_STAIRS"));
        assertEquals(Vanilla.BlockKind.NOT_DRAWN, Vanilla.blockKind("CHEST"));
        assertEquals(Vanilla.BlockKind.NOT_DRAWN, Vanilla.blockKind("AIR"));
        assertEquals(Vanilla.BlockKind.NOT_DRAWN, Vanilla.blockKind("PLAYER_HEAD"));
        assertEquals(Vanilla.BlockKind.NOT_DRAWN, Vanilla.blockKind("SKELETON_WALL_SKULL"));
        assertEquals(Vanilla.BlockKind.NOT_DRAWN, Vanilla.blockKind("WHITE_WALL_BANNER"));
        assertEquals(Vanilla.BlockKind.NOT_DRAWN, Vanilla.blockKind("RED_SHULKER_BOX"));
        assertEquals(Vanilla.BlockKind.OVERREACH, Vanilla.blockKind("PISTON_HEAD"));
        assertEquals(Vanilla.BlockKind.OVERREACH, Vanilla.blockKind("OAK_SIGN"));
        assertEquals(Vanilla.BlockKind.SHAPED, Vanilla.blockKind("OAK_WALL_SIGN"));
        assertEquals(Vanilla.BlockKind.SHAPED, Vanilla.blockKind("OAK_HANGING_SIGN"));
        assertEquals(Vanilla.BlockKind.OVERREACH, Vanilla.blockKind("TUBE_CORAL_FAN"));
        assertEquals(Vanilla.BlockKind.SHAPED, Vanilla.blockKind("TUBE_CORAL_WALL_FAN"));
        assertEquals(Vanilla.BlockKind.OVERREACH, Vanilla.blockKind("WHEAT"));
        assertEquals(Vanilla.BlockKind.CARPET, Vanilla.blockKind("RED_CARPET"));
        assertEquals(Vanilla.BlockKind.SHAPED, Vanilla.blockKind("PALE_MOSS_CARPET"));
    }

    static float span(Models.Shape s, int axis) {
        float lo = Float.MAX_VALUE, hi = -Float.MAX_VALUE;
        for (Vector3f c : s.corners()) {
            lo = Math.min(lo, c.get(axis));
            hi = Math.max(hi, c.get(axis));
        }
        return hi - lo;
    }

    @Test
    void vanillaItemStandIns() {
        List<Models.Shape> stone = Vanilla.item("STONE", true, "none");
        assertEquals(2, stone.size());                       // its block and a flat sprite
        assertEquals(16f, span(stone.get(0), 0), EPS);
        assertEquals(1f, span(stone.get(1), 2), EPS);        // the sprite: one pixel thick
        assertEquals(1, Vanilla.item("DIAMOND", false, "fixed").size());
        assertEquals(20f, span(Vanilla.item("OAK_FENCE", true, "none").get(0), 2), EPS);
        assertNull(Vanilla.item("STONE", true, "gui"));      // other contexts differ per model family
        assertNull(Vanilla.item("SHIELD", false, "none"));
        assertNull(Vanilla.item("RED_BED", true, "none"));
        assertNull(Vanilla.item("MUSIC_DISC_CAT", false, "fixed"));
        assertNotNull(Vanilla.item("MUSIC_DISC_CAT", false, "none"));
    }

    @Test
    void aBlockItemInAFrameIsHalfSize() {
        // FIXED: block/block's display.fixed draws the block at half size; the sprite turns but stays 1 x 1
        List<Models.Shape> stone = Vanilla.item("STONE", true, "fixed");
        Culling.Extent e = new Culling.Extent();
        Matrix4f base = Culling.displayMatrix(Display.Billboard.FIXED, 0, 0, transform(new Vector3f(), new Vector3f(1, 1, 1)))
                .rotateY((float) Math.PI);
        Culling.Extent block = new Culling.Extent();
        block.add(new Matrix4f(base).mul(Culling.modeMatrix(stone.get(0), "fixed")).translate(-0.5f, -0.5f, -0.5f)
                .scale(1 / 16f), stone.get(0).corners());
        assertEquals(-0.25f, block.minX, EPS);
        assertEquals(0.25f, block.maxY, EPS);
        e.add(new Matrix4f(base).mul(Culling.modeMatrix(stone.get(1), "fixed")).translate(-0.5f, -0.5f, -0.5f)
                .scale(1 / 16f), stone.get(1).corners());
        assertEquals(0.5f, e.maxY, EPS);
    }

    @Test
    void reachCubeHoldsTheModelHoweverItTurns() {
        List<Vector3f> slab = Models.box(0, 0, 0, 16, 8, 16);
        // quarter turns: the block itself
        List<Vector3f> q = Vanilla.reachCube(slab, true);
        assertEquals(16f, span(new Models.Shape(q, Map.of(), List.of(), List.of(), null), 0), EPS);
        // any turn: its corners' distance from the middle, sqrt(3) * 8 on each side
        List<Vector3f> any = Vanilla.reachCube(slab, false);
        assertEquals((float) (16 * Math.sqrt(3)), span(new Models.Shape(any, Map.of(), List.of(), List.of(), null), 1), 1e-3f);
        // a model reaching 4 pixels out of its block: 12 from the middle, so 24 across every way
        List<Vector3f> big = Vanilla.reachCube(Models.box(-4, 0, 0, 16, 16, 16), true);
        assertEquals(24f, span(new Models.Shape(big, Map.of(), List.of(), List.of(), null), 0), EPS);
    }

    @Test
    void blockStateProperties() {
        Map<String, String> p = Culling.properties("minecraft:oak_stairs[facing=north,half=top,shape=straight]");
        assertEquals("north", p.get("facing"));
        assertEquals("top", p.get("half"));
        assertEquals(3, p.size());
        assertTrue(Culling.properties("minecraft:stone").isEmpty());
    }

    @Test
    void variantsAndMultipartWhens() {
        Map<String, String> props = Map.of("facing", "north", "half", "top", "open", "false");
        assertTrue(Models.variantMatches("", props));
        assertTrue(Models.variantMatches("facing=north,half=top", props));
        assertFalse(Models.variantMatches("facing=south,half=top", props));
        assertTrue(Models.whenMatches(JsonParser.parseString("{\"facing\": \"south|north\"}").getAsJsonObject(), props));
        assertFalse(Models.whenMatches(JsonParser.parseString("{\"facing\": \"!north\"}").getAsJsonObject(), props));
        assertTrue(Models.whenMatches(JsonParser.parseString("{\"facing\": \"!east|west\"}").getAsJsonObject(), props));
        assertTrue(Models.whenMatches(JsonParser.parseString(
                "{\"OR\": [{\"facing\": \"east\"}, {\"half\": \"top\"}]}").getAsJsonObject(), props));
        assertFalse(Models.whenMatches(JsonParser.parseString(
                "{\"AND\": [{\"facing\": \"north\"}, {\"open\": \"true\"}]}").getAsJsonObject(), props));
    }

    @TempDir
    static Path pack;

    static void write(String path, String json) throws IOException {
        Path f = pack.resolve(path);
        Files.createDirectories(f.getParent());
        Files.writeString(f, json);
    }

    @Test
    void aPacksBlockStateShowsItsModels() throws IOException {
        write("assets/ts/models/block/tall.json", "{\"elements\": [{\"from\": [0, 0, 0], \"to\": [16, 32, 16]}]}");
        write("assets/ts/models/block/small.json", "{\"elements\": [{\"from\": [4, 0, 4], \"to\": [12, 8, 12]}]}");
        write("assets/minecraft/blockstates/note_block.json", "{\"variants\": {"
                + "\"instrument=harp,note=1\": {\"model\": \"ts:block/tall\"},"
                + "\"instrument=bass\": [{\"model\": \"ts:block/small\", \"y\": 90}, {\"model\": \"ts:block/small\", \"y\": 45}]}}");
        write("assets/minecraft/blockstates/oak_door.json", "{\"multipart\": ["
                + "{\"apply\": {\"model\": \"ts:block/small\"}},"
                + "{\"when\": {\"open\": \"true\"}, \"apply\": {\"model\": \"ts:block/tall\", \"x\": 90}}]}");
        Models models = new Models(List.of(pack.toFile()));

        Models.StateModels harp = models.blockStateModels("minecraft:note_block", Map.of("instrument", "harp", "note", "1"));
        assertEquals(List.of("ts:block/tall"), harp.models());
        assertTrue(harp.quarterTurnsOnly());
        Models.StateModels bass = models.blockStateModels("minecraft:note_block", Map.of("instrument", "bass", "note", "7"));
        assertEquals(2, bass.models().size());
        assertFalse(bass.quarterTurnsOnly());               // a 45 degree turn
        // a state no variant names: every model it could show (never too small)
        assertEquals(3, models.blockStateModels("minecraft:note_block", Map.of("instrument", "flute")).models().size());
        assertEquals(List.of("ts:block/small"), models.blockStateModels("minecraft:oak_door", Map.of("open", "false")).models());
        assertEquals(2, models.blockStateModels("minecraft:oak_door", Map.of("open", "true")).models().size());
        assertNull(models.blockStateModels("minecraft:stone", Map.of()));
        assertTrue(models.has("assets/minecraft/blockstates/oak_door.json"));
        assertFalse(models.has("assets/minecraft/models/block/oak_door.json"));
        // the tall model, two blocks high: as a cube around the block's middle, 8 + 24 = 32 pixels out each way
        List<Vector3f> cube = Vanilla.reachCube(models.modelCorners("ts:block/tall"), true);
        assertEquals(48f, span(new Models.Shape(cube, Map.of(), List.of(), List.of(), null), 1), EPS);
    }
}
