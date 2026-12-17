package com.mikemik44.tsentity.culling;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.joml.Vector3f;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Which model custom_model_data picks, the way the 26.3 client does (RangeSelectItemModel: the highest threshold at or
 * under the value, not the nearest), the thresholds /tsentity fixcmd reads, legacy overrides, and the missing model a
 * dispatch without a fallback shows. Uses a small pack written to a temporary folder.
 */
class ModelsCmdTest {

    @TempDir
    static Path pack;
    static Models models;

    static void write(String path, String json) throws IOException {
        Path f = pack.resolve(path);
        Files.createDirectories(f.getParent());
        Files.writeString(f, json);
    }

    static String model(String ref) {
        return "{\"type\": \"minecraft:model\", \"model\": \"" + ref + "\"}";
    }

    static Models.Cmd cmd(float f) {
        return new Models.Cmd(List.of(f), List.of(), List.of());
    }

    @BeforeAll
    static void pack() throws IOException {
        // three models of different sizes, so which one was picked shows in the corners too
        write("assets/ts/models/five.json", "{\"elements\": [{\"from\": [0, 0, 0], \"to\": [5, 5, 5]}]}");
        write("assets/ts/models/ten.json", "{\"elements\": [{\"from\": [0, 0, 0], \"to\": [10, 10, 10]}]}");
        write("assets/ts/models/base.json", "{\"elements\": [{\"from\": [0, 0, 0], \"to\": [1, 1, 1]}]}");
        String range = "{\"type\": \"minecraft:range_dispatch\", \"property\": \"minecraft:custom_model_data\", \"entries\": ["
                + "{\"threshold\": 10, \"model\": " + model("ts:ten") + "}, {\"threshold\": 5, \"model\": " + model("ts:five")
                + "}], \"fallback\": " + model("ts:base") + "}";
        write("assets/ts/items/lamp.json", "{\"model\": " + range + "}");
        // the same dispatch inside a select on another property: still found by fixcmd
        write("assets/ts/items/menu_lamp.json", "{\"model\": {\"type\": \"minecraft:select\", \"property\":"
                + " \"minecraft:display_context\", \"cases\": [{\"when\": \"gui\", \"model\": " + model("ts:base")
                + "}], \"fallback\": " + range + "}}");
        // no fallback: under every threshold the client shows its missing model (a full cube)
        write("assets/ts/items/bare.json", "{\"model\": {\"type\": \"minecraft:range_dispatch\", \"property\":"
                + " \"minecraft:custom_model_data\", \"entries\": [{\"threshold\": 5, \"model\": " + model("ts:five") + "}]}}");
        // a legacy pack: overrides in models/item, picked by file order
        write("assets/minecraft/models/item/paper.json", "{\"parent\": \"item/generated\", \"overrides\": ["
                + "{\"predicate\": {\"custom_model_data\": 1}, \"model\": \"ts:base\"},"
                + "{\"predicate\": {\"custom_model_data\": 5}, \"model\": \"ts:five\"},"
                + "{\"predicate\": {\"custom_model_data\": 3}, \"model\": \"ts:ten\"},"
                + "{\"predicate\": {\"damage\": 0.5}, \"model\": \"ts:ten\"}]}");
        models = new Models(List.of(pack.toFile()));
    }

    static float maxCorner(Models.Shape s) {
        float m = 0;
        for (Vector3f c : s.corners()) m = Math.max(m, c.x);
        return m;
    }

    @Test
    void theHighestThresholdAtOrUnderWinsNotTheNearest() {
        // thresholds 5 and 10: 9 is nearer 10, but the client shows 5's model
        assertEquals(5f, Models.atOrUnder(9, List.of(5f, 10f)));
        assertEquals(10f, Models.atOrUnder(10, List.of(5f, 10f)));
        assertEquals(10f, Models.atOrUnder(1000, List.of(10f, 5f)));      // file order doesn't matter
        assertEquals(5f, Models.atOrUnder(5, List.of(5f, 10f)));
        assertNull(Models.atOrUnder(4, List.of(5f, 10f)));                 // under all: the fallback
        assertNull(Models.atOrUnder(Float.NaN, List.of(5f, 10f)));
        assertNull(Models.atOrUnder(1, List.of()));
    }

    @Test
    void fittingUsesTheModelTheClientShowsForAnInBetweenValue() {
        Models.Shape nine = models.item("ts:lamp", cmd(9));
        assertEquals(List.of("ts:five"), nine.models());
        assertEquals(5f, maxCorner(nine));
        assertEquals(List.of("ts:ten"), models.item("ts:lamp", cmd(10)).models());
        assertEquals(List.of("ts:ten"), models.item("ts:lamp", cmd(57.5f)).models());
        assertEquals(List.of("ts:base"), models.item("ts:lamp", cmd(4.99f)).models());
        assertEquals(List.of("ts:base"), models.item("ts:lamp", Models.Cmd.NONE).models());
    }

    @Test
    void noFallbackMeansTheMissingModelCube() {
        Models.Shape s = models.item("ts:bare", cmd(2));
        assertEquals(List.of(Models.MISSING), s.models());
        assertEquals(16f, maxCorner(s));
        assertTrue(s.problems().isEmpty(), s.problems().toString());
        assertEquals(List.of("ts:five"), models.item("ts:bare", cmd(7)).models());
    }

    @Test
    void fixcmdReadsTheThresholdsTheItemGoesThrough() {
        List<Models.Dispatch> d = models.dispatches("ts:lamp", cmd(9));
        assertEquals(1, d.size());
        assertEquals(0, d.get(0).index());
        assertEquals(1f, d.get(0).scale());
        assertEquals(List.of(10f, 5f), d.get(0).thresholds());
        // under a select on another property it still counts
        assertEquals(1, models.dispatches("ts:menu_lamp", cmd(9)).size());
        // an item no pack defines
        assertNull(models.dispatches("ts:nothing", cmd(9)));
    }

    @Test
    void legacyOverridesGoByFileOrder() {
        List<Models.LegacyOverride> o = models.legacyOverrides("minecraft:paper");
        assertEquals(3, o.size(), "only overrides with a custom_model_data predicate");
        List<Float> values = o.stream().map(Models.LegacyOverride::value).toList();
        assertEquals(List.of(1f, 5f, 3f), values);
        // 6: 1, 5 and 3 are all at or under it; the last of them in the file (3) is the one the client used
        assertEquals(3f, Models.lastAtOrUnder(6, values));
        assertEquals(3f, Models.lastAtOrUnder(4, values));
        assertEquals(1f, Models.lastAtOrUnder(2, values));
        assertNull(Models.lastAtOrUnder(0.5f, values));
        assertNotNull(models.legacyOverrides("minecraft:stick"));
        assertTrue(models.legacyOverrides("minecraft:stick").isEmpty());
    }
}
