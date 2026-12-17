package com.mikemik44.tsentity.culling;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.mikemik44.tsentity.FramePlacement;

/**
 * The per-model step of frame conversion: which items' frame transform (display.fixed through the model's parents)
 * the packs give exactly. Only those may be baked into a NONE-mode display; the rest stay FIXED, where the client
 * applies the real one. Uses a small pack written to a temporary folder.
 */
class ModelsFixedTest {

    @TempDir
    static Path pack;
    static Models models;

    static void write(String path, String json) throws IOException {
        Path f = pack.resolve(path);
        Files.createDirectories(f.getParent());
        Files.writeString(f, json);
    }

    static void item(String name, String model) throws IOException {
        write("assets/ts/items/" + name + ".json", "{\"model\": " + model + "}");
    }

    static String model(String ref) {
        return "{\"type\": \"minecraft:model\", \"model\": \"" + ref + "\"}";
    }

    @BeforeAll
    static void pack() throws IOException {
        String cube = "\"elements\": [{\"from\": [0, 0, 0], \"to\": [16, 16, 16]}]";
        // a prop whose author set its frame size, turn and position
        write("assets/ts/models/prop.json", "{" + cube + ", \"display\": {\"fixed\": {\"rotation\": [-90, -90, 0],"
                + " \"translation\": [0, 0, 18.25], \"scale\": [2, 2, 2]}}}");
        item("prop", model("ts:prop"));
        // a variant inheriting it from its parent
        write("assets/ts/models/prop_red.json", "{\"parent\": \"ts:prop\"}");
        item("prop_red", model("ts:prop_red"));
        // a block on vanilla's cube_all: its frame transform is block/block's (half size), which no pack here has
        write("assets/ts/models/brick.json", "{\"parent\": \"block/cube_all\", \"textures\": {\"all\": \"ts:brick\"}}");
        item("brick", model("ts:brick"));
        // the same, but with its own frame transform: known
        write("assets/ts/models/brick_own.json", "{\"parent\": \"minecraft:block/cube_all\", \"display\": {\"fixed\":"
                + " {\"scale\": [1, 1, 1]}}}");
        item("brick_own", model("ts:brick_own"));
        // a flat sprite: item/generated turns it 180° in frames, not in the pack
        write("assets/ts/models/sprite.json", "{\"parent\": \"minecraft:item/generated\", \"textures\": {\"layer0\": \"ts:s\"}}");
        item("sprite", model("ts:sprite"));
        // no parent, no display: no frame transform at all, which is known
        write("assets/ts/models/plain.json", "{" + cube + "}");
        item("plain", model("ts:plain"));
        // a menu button showing another model in the GUI than elsewhere
        item("menu", "{\"type\": \"minecraft:select\", \"property\": \"minecraft:display_context\", \"cases\": [{\"when\":"
                + " \"gui\", \"model\": " + model("ts:plain") + "}], \"fallback\": " + model("ts:prop") + "}");
        // two models with different frame transforms drawn together
        item("two", "{\"type\": \"minecraft:composite\", \"models\": [" + model("ts:prop") + ", " + model("ts:plain") + "]}");
        // the old style: one item, the model picked by custom_model_data
        item("cmd", "{\"type\": \"minecraft:range_dispatch\", \"property\": \"minecraft:custom_model_data\", \"entries\": ["
                + "{\"threshold\": 1, \"model\": " + model("ts:prop") + "}, {\"threshold\": 2, \"model\": " + model("ts:brick")
                + "}], \"fallback\": " + model("ts:plain") + "}");
        models = new Models(List.of(pack.toFile()));
    }

    static Models.Shape shape(String name) {
        return models.item("ts:" + name, Models.Cmd.NONE);
    }

    @Test
    void aModelsOwnFrameTransformIsKnownAndReadLikeTheClient() {
        Models.Shape s = shape("prop");
        assertNull(s.fixedProblem());
        Matrix4f fixed = Culling.modeMatrix(s, "fixed");
        Matrix4f expected = FramePlacement.itemTransform(new float[] {0, 0, 18.25f}, new float[] {-90, -90, 0},
                new float[] {2, 2, 2});
        assertTrue(fixed.equals(expected, 1e-6f), fixed + " vs " + expected);
        // the scale and position the author set really are in it: a unit step is 2 long, the origin moved 18.25 px
        assertEquals(2f, fixed.transformDirection(new Vector3f(1, 0, 0)).length(), 1e-5f);
        assertEquals(18.25f / 16f, fixed.getTranslation(new Vector3f()).z, 1e-6f);
    }

    @Test
    void anInheritedFrameTransformIsKnown() {
        Models.Shape s = shape("prop_red");
        assertNull(s.fixedProblem());
        assertTrue(Culling.modeMatrix(s, "fixed").equals(Culling.modeMatrix(shape("prop"), "fixed"), 1e-6f));
    }

    @Test
    void noFrameTransformAnywhereIsKnownToBeNone() {
        Models.Shape s = shape("plain");
        assertNull(s.fixedProblem());
        assertTrue(Culling.modeMatrix(s, "fixed").equals(new Matrix4f(), 0f));
    }

    @Test
    void aFrameTransformFromAVanillaParentThePacksDontHaveIsUnknown() {
        assertNotNull(shape("brick").fixedProblem());
        assertTrue(shape("brick").fixedProblem().contains("block/cube_all"), shape("brick").fixedProblem());
        assertNotNull(shape("sprite").fixedProblem());
        assertTrue(shape("sprite").fixedProblem().contains("item/generated"), shape("sprite").fixedProblem());
        // ...unless the model sets its own before the chain reaches vanilla
        assertNull(shape("brick_own").fixedProblem());
    }

    @Test
    void itemsShowingOtherModelsByContextOrSeveralModelsAreUnknown() {
        assertNotNull(shape("menu").fixedProblem());
        assertNotNull(shape("two").fixedProblem());
    }

    @Test
    void customModelDataPicksTheModelFirst() {
        assertNull(models.item("ts:cmd", new Models.Cmd(List.of(1f), List.of(), List.of())).fixedProblem());
        assertNotNull(models.item("ts:cmd", new Models.Cmd(List.of(2f), List.of(), List.of())).fixedProblem());
    }

    @Test
    void theSpriteStillGetsItsFlatShape() {
        // reading item/generated's display no longer skips the sprite's own corners
        Models.Shape s = shape("sprite");
        assertEquals(8, s.corners().size());
        float minZ = Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        for (Vector3f c : s.corners()) {
            minZ = Math.min(minZ, c.z);
            maxZ = Math.max(maxZ, c.z);
        }
        assertEquals(7.5f, minZ, 0f);
        assertEquals(8.5f, maxZ, 0f);
    }
}
