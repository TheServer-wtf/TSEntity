package com.mikemik44.tsentity.culling;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.joml.Vector3f;

/**
 * What the client draws for displays no resource pack describes, so their culling box can be fitted too: block
 * displays (the block's own shape) and item displays showing a plain vanilla item (no item definition in the packs).
 * Pure name and shape rules; Culling does the Bukkit side (block state shapes, the packs' overrides).
 *
 * <h2>Where the numbers come from</h2>
 * Checked against the 26.3 client's own assets (assets/minecraft/blockstates, models, items) on 2026-12-08:
 * <ul>
 *   <li>{@link #BLOCK_BLOCK} and {@link #ITEM_GENERATED} are the display transforms of vanilla's block/block and
 *       item/generated, the two parents nearly every vanilla item model ends at (630 + 712 of them; stairs, walls and
 *       fences only change their gui/head transforms).</li>
 *   <li>Every vanilla block model fits in its block (0..16 pixels) except the ones in {@link #OVERREACH}, which reach
 *       out up to 6.8 pixels (signs turned in 22.5° steps, crops 1 pixel down, coral fans, fire, the piston head's
 *       arm...); those get a two-block cube around their block.</li>
 *   <li>{@link #NOT_DRAWN} blocks have no model of their own (air, fluids, block entities such as chests, banners and
 *       heads drawn by the client's code): their displays are left unfitted, as before.</li>
 *   <li>Item models: in contexts NONE and FIXED every vanilla item's model lies inside "a full block through
 *       block/block's transform, together with a flat sprite through item/generated's", except the items in
 *       {@link #ITEM_SKIP} (and, in FIXED, {@link #ITEM_SKIP_FIXED}): beds two blocks long, banners, shields, tridents,
 *       models with their own larger frame transform. Fences reach 2 pixels out of their block on one axis (their
 *       inventory model's rails) and get that much room.</li>
 * </ul>
 * Other item contexts (gui, ground, head, hands) differ per model family and are not fitted for vanilla items.
 */
public final class Vanilla {

    private Vanilla() {
    }

    /** How a block display draws its block, as far as its name tells. */
    public enum BlockKind {
        /** Nothing, or only what the client's code draws (block entities): left unfitted. */
        NOT_DRAWN,
        /** A model reaching outside its block: sized as the cube from -0.5 to 1.5 around it. */
        OVERREACH,
        /** A carpet: one pixel high. */
        CARPET,
        /** Anything else: inside its block; its own shape (slabs, doors...) where Bukkit gives it, else the block. */
        SHAPED
    }

    /** Block models that reach out of their block (26.3 client models; the furthest, coral fans, 6.8 pixels). */
    static final Set<String> OVERREACH = Set.of("WHEAT", "CARROTS", "POTATOES", "BEETROOTS", "NETHER_WART",
            "MELON_STEM", "PUMPKIN_STEM", "ATTACHED_MELON_STEM", "ATTACHED_PUMPKIN_STEM", "BIG_DRIPLEAF",
            "CALIBRATED_SCULK_SENSOR", "CAMPFIRE", "SOUL_CAMPFIRE", "COMPARATOR", "REPEATER", "FIRE", "SOUL_FIRE",
            "LECTERN", "LEVER", "PISTON_HEAD", "PITCHER_CROP", "PITCHER_PLANT", "POTTED_BAMBOO", "SPORE_BLOSSOM",
            "STRAW_BED", "TRIPWIRE_HOOK", "WALL_TORCH", "SOUL_WALL_TORCH", "REDSTONE_WALL_TORCH", "COPPER_WALL_TORCH");

    /** Blocks whose displays draw nothing from a model: air, fluids, markers, and blocks the client draws in code. */
    static final Set<String> NOT_DRAWN = Set.of("AIR", "CAVE_AIR", "VOID_AIR", "LIGHT", "STRUCTURE_VOID", "BARRIER",
            "WATER", "LAVA", "BUBBLE_COLUMN", "MOVING_PISTON", "END_PORTAL", "END_GATEWAY", "DECORATED_POT", "CONDUIT",
            "CHEST", "TRAPPED_CHEST", "ENDER_CHEST");

    /** The kind of block a block display shows, by its material name (Material.name()). */
    public static BlockKind blockKind(String name) {
        if (NOT_DRAWN.contains(name) || name.endsWith("_BANNER") || name.endsWith("SHULKER_BOX")
                || name.endsWith("COPPER_CHEST") || name.endsWith("COPPER_GOLEM_STATUE")
                || ((name.endsWith("_HEAD") || name.endsWith("_SKULL")) && !name.equals("PISTON_HEAD"))) {
            return BlockKind.NOT_DRAWN;
        }
        // standing signs are turned in 22.5° steps inside the model (wall and hanging signs stay in their block)
        if (OVERREACH.contains(name) || (name.endsWith("_SIGN") && !name.endsWith("_WALL_SIGN")
                && !name.endsWith("_HANGING_SIGN")) || (name.endsWith("_CORAL_FAN") && !name.contains("WALL"))) {
            return BlockKind.OVERREACH;
        }
        if (name.endsWith("_CARPET") && !name.equals("PALE_MOSS_CARPET")) return BlockKind.CARPET;   // pale moss climbs walls
        return BlockKind.SHAPED;
    }

    /** Items whose vanilla model doesn't fit the stand-in shapes (any context): left unfitted. */
    static final Set<String> ITEM_SKIP = Set.of("AIR", "CAVE_AIR", "VOID_AIR", "SHIELD", "TRIDENT", "SPYGLASS",
            "DECORATED_POT", "CONDUIT", "DRAGON_HEAD", "PIGLIN_HEAD", "CALIBRATED_SCULK_SENSOR", "LECTERN",
            "SPORE_BLOSSOM");

    /** Items whose own frame transform (display.fixed) moves or grows them past the stand-in: not fitted in FIXED. */
    static final Set<String> ITEM_SKIP_FIXED = Set.of("SMALL_AMETHYST_BUD", "MEDIUM_AMETHYST_BUD", "LARGE_AMETHYST_BUD",
            "BIG_DRIPLEAF", "SHELF_MUSHROOM");

    /** vanilla block/block's display transforms (26.3). Also /tsentity export's stand-in when no client jar is set. */
    public static final Map<String, JsonObject> BLOCK_BLOCK = display("""
            {"gui": {"rotation": [30, 225, 0], "translation": [0, 0, 0], "scale": [0.625, 0.625, 0.625]},
             "ground": {"rotation": [0, 0, 0], "translation": [0, 3, 0], "scale": [0.25, 0.25, 0.25]},
             "fixed": {"rotation": [0, 0, 0], "translation": [0, 0, 0], "scale": [0.5, 0.5, 0.5]},
             "thirdperson_righthand": {"rotation": [75, 45, 0], "translation": [0, 2.5, 0], "scale": [0.375, 0.375, 0.375]},
             "firstperson_righthand": {"rotation": [0, 45, 0], "translation": [0, 0, 0], "scale": [0.40, 0.40, 0.40]},
             "firstperson_lefthand": {"rotation": [0, 225, 0], "translation": [0, 0, 0], "scale": [0.40, 0.40, 0.40]}}""");

    /** vanilla item/generated's display transforms (26.3). Also /tsentity export's stand-in when no client jar is set. */
    public static final Map<String, JsonObject> ITEM_GENERATED = display("""
            {"ground": {"rotation": [0, 0, 0], "translation": [0, 2, 0], "scale": [0.5, 0.5, 0.5]},
             "head": {"rotation": [0, 180, 0], "translation": [0, 13, 7], "scale": [1, 1, 1]},
             "thirdperson_righthand": {"rotation": [0, 0, 0], "translation": [0, 3, 1], "scale": [0.55, 0.55, 0.55]},
             "firstperson_righthand": {"rotation": [0, -90, 25], "translation": [1.13, 3.2, 1.13], "scale": [0.68, 0.68, 0.68]},
             "fixed": {"rotation": [0, 180, 0], "scale": [1, 1, 1]}}""");

    private static Map<String, JsonObject> display(String json) {
        Map<String, JsonObject> out = new HashMap<>();
        for (var e : JsonParser.parseString(json).getAsJsonObject().entrySet()) out.put(e.getKey(), e.getValue().getAsJsonObject());
        return Map.copyOf(out);
    }

    /** A full block in model pixels. */
    static final List<Vector3f> CUBE = Models.box(0, 0, 0, 16, 16, 16);
    /** A fence's inventory model: its rails stick 2 pixels out of the block on z. */
    static final List<Vector3f> FENCE = Models.box(0, 0, -2, 16, 16, 18);
    /** item/generated's flat sprite: the full 16x16 face, one pixel thick (as Models reads builtin/generated). */
    static final List<Vector3f> SPRITE = Models.box(0, 0, 7.5f, 16, 16, 8.5f);

    /**
     * The stand-in shapes for a vanilla item with no item definition in the packs, for an item display context
     * ("none", "fixed"...), or null when it isn't fitted (see the class comment). A block item may show its block
     * model, an inventory model or a flat sprite (doors, torches, flowers), so it gets both a block and a sprite; any
     * other item gets the sprite. Each shape carries its parent's display transforms, so Culling.modeMatrix applies
     * the right one per shape.
     *
     * @param name    the item's Material name
     * @param isBlock whether the material is a block (Material.isBlock())
     * @param context the display's item_display context in lower case
     */
    public static List<Models.Shape> item(String name, boolean isBlock, String context) {
        if (!context.equals("none") && !context.equals("fixed")) return null;
        if (ITEM_SKIP.contains(name) || name.endsWith("_BANNER") || name.endsWith("_BED") || name.endsWith("SHULKER_BOX")
                || name.endsWith("COPPER_GOLEM_STATUE")) {
            return null;
        }
        if (context.equals("fixed") && (ITEM_SKIP_FIXED.contains(name) || name.startsWith("MUSIC_DISC_"))) return null;
        List<Models.Shape> out = new ArrayList<>();
        if (isBlock) {
            boolean fence = name.endsWith("_FENCE");
            out.add(new Models.Shape(fence ? FENCE : CUBE, BLOCK_BLOCK, List.of("vanilla block/block"), List.of(), null));
        }
        out.add(new Models.Shape(SPRITE, ITEM_GENERATED, List.of("vanilla item/generated"), List.of(), null));
        return out;
    }

    /**
     * The smallest cube around a block's centre that holds these corners (model pixels) however the block state turns
     * the model: with only quarter turns its largest distance from the centre along any axis, otherwise its largest
     * straight-line distance. Used for blocks a pack redraws, whose block state may turn the model.
     */
    static List<Vector3f> reachCube(List<Vector3f> corners, boolean quarterTurnsOnly) {
        float r = 0;
        for (Vector3f c : corners) {
            float dx = c.x - 8, dy = c.y - 8, dz = c.z - 8;
            r = Math.max(r, quarterTurnsOnly ? Math.max(Math.abs(dx), Math.max(Math.abs(dy), Math.abs(dz)))
                    : (float) Math.sqrt(dx * dx + dy * dy + dz * dz));
        }
        return Models.box(8 - r, 8 - r, 8 - r, 8 + r, 8 + r, 8 + r);
    }
}
