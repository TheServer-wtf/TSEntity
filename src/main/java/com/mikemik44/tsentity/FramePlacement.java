package com.mikemik44.tsentity;

import java.util.List;

import org.bukkit.block.BlockFace;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;

/**
 * The maths of turning an item frame into an item display that draws its item exactly the same way. Pure functions
 * (no entities, no server), so they are unit-tested on their own (FramePlacementTest); Frames does the entity work.
 * TSUpdater's FrameDisplays (update13) carries a copy of {@link #displayPosition} and {@link #fixedTransformation} to
 * correct displays converted before this class existed: keep the two in step.
 *
 * <h2>What the 26.3 client draws</h2>
 * Read from the client's own code (ItemFrameRenderer.submit, DisplayRenderer.submit, ItemDisplayRenderer.submitInner,
 * ItemTransform.apply). Matrices multiply left to right; the rightmost one is applied to the model first.
 * <pre>
 *   item frame:    T(frame position) · T(0.46875 · facing) · Rx(xRot) · Ry(yRot) · T(0, 0, depth) · Rz(45° · turns)
 *                  · S(0.5) · F · C · L · model
 *   item display:  T(entity position) · Ry(-yaw) · Rx(pitch) · transformation · Ry(180°) · D · C · L · model
 * </pre>
 * <ul>
 *   <li>The frame entity stands 0.46875 short of its block's centre (ItemFrame.createBoundingBox), so the first two
 *       steps land on the centre of the frame's block.</li>
 *   <li>xRot, yRot come from the frame's facing only (not the entity's rotation): a horizontal facing gives xRot 0 and
 *       yRot 180° minus the facing's yaw (south 0°, west 90°, north 180°, east 270°); up gives xRot -90°, down +90°,
 *       both with yRot 180°.</li>
 *   <li>depth is 0.4375 for a visible frame and 0.5 for an invisible one (the item sits 1/16 nearer the wall when the
 *       frame board is drawn); turns is the frame's rotation, 0 to 7 steps of 45°; S(0.5) is the frame's half size.</li>
 *   <li>F is the model's own "display.fixed" transform (ItemTransform: T(translation / 16) · R(x, y, z) · S(scale)),
 *       found through the model's parents. This is where a model author sets the prop's size and position in a frame.</li>
 *   <li>D is the model's transform for the display's mode: F in FIXED mode, the identity in NONE mode.</li>
 *   <li>C = T(-0.5, -0.5, -0.5) centres the model; L is the item definition's own transformation, the same in every
 *       context.</li>
 * </ul>
 *
 * <h2>The conversion</h2>
 * The display stands at the centre of the frame's block, unturned (yaw 0, pitch 0), in FIXED mode, with
 * <pre>
 *   transformation = Rx(xRot) · Ry(yRot) · T(0, 0, depth) · Rz(45° · turns) · S(0.5) · Ry(-180°)
 * </pre>
 * The last factor undoes the display renderer's own Ry(180°), and D = F in FIXED mode, so the display's product equals
 * the frame's for every model, whatever its F, without reading a single pack file. Standing in the frame's block also
 * keeps the light the same (both entities are lit by the block they stand in).
 * <p>
 * For NONE mode the client no longer applies F, so it has to go into the transformation:
 * <pre>
 *   transformation(NONE) = transformation(FIXED) · Ry(180°) · F · Ry(-180°)
 * </pre>
 * which is only as exact as the F the server reads from its packs. That is the step earlier versions got wrong for
 * models whose F comes from a vanilla parent the packs don't include (block/block's half size, item/generated's 180°
 * turn), for items that show several models, and wherever the server's packs differ from the players' pack: hence
 * FIXED by default.
 */
public final class FramePlacement {

    private FramePlacement() {
    }

    /** From the frame entity's position to the centre of its block, along the facing (ItemFrame.createBoundingBox). */
    public static final double TO_BLOCK_CENTRE = 0.46875;
    /** From the block centre towards the wall to where the item is drawn: visible frame (its board is drawn). */
    public static final float DEPTH_VISIBLE = 0.4375f;
    /** The same for an invisible frame (no board, so the item sits 1/16 nearer the wall). */
    public static final float DEPTH_INVISIBLE = 0.5f;
    /** The frame draws its item at half size. */
    public static final float ITEM_SCALE = 0.5f;
    /** Vanilla's limits on a display transform (ItemTransform.Deserializer): translation +-5 blocks, scale +-4. */
    public static final float MAX_TRANSLATION = 5f, MAX_SCALE = 4f;

    private static final float HALF_TURN = (float) Math.PI;

    /** The yaw of a horizontal facing (Direction.toYRot): south 0, west 90, north 180, east 270 degrees. */
    static float facingYaw(BlockFace face) {
        return switch (face) {
            case SOUTH -> 0f;
            case WEST -> 90f;
            case NORTH -> 180f;
            case EAST -> 270f;
            default -> throw new IllegalArgumentException("not a horizontal facing: " + face);
        };
    }

    /** True for the six facings an item frame can have. */
    public static boolean isFrameFacing(BlockFace face) {
        return face == BlockFace.UP || face == BlockFace.DOWN || face == BlockFace.NORTH || face == BlockFace.SOUTH
                || face == BlockFace.EAST || face == BlockFace.WEST;
    }

    /**
     * Where the converted display stands: the frame entity's position moved 0.46875 along its facing, which is the
     * centre of the frame's block.
     */
    public static Vector3d displayPosition(double frameX, double frameY, double frameZ, BlockFace face) {
        return new Vector3d(frameX + face.getModX() * TO_BLOCK_CENTRE, frameY + face.getModY() * TO_BLOCK_CENTRE,
                frameZ + face.getModZ() * TO_BLOCK_CENTRE);
    }

    /**
     * The client's item-frame pose from the centre of the frame's block to where the item's FIXED transform starts:
     * Rx(xRot) · Ry(yRot) · T(0, 0, depth) · Rz(45° · turns) · S(0.5).
     *
     * @param turns     the frame's rotation, 0-7 (org.bukkit.Rotation's ordinal), each 45° clockwise
     * @param invisible the frame's Invisible flag (its item sits 1/16 nearer the wall)
     */
    public static Matrix4f framePose(BlockFace face, int turns, boolean invisible) {
        if (!isFrameFacing(face)) throw new IllegalArgumentException("not a frame facing: " + face);
        float xRot, yRot;
        if (face.getModY() == 0) {
            xRot = 0f;
            yRot = 180f - facingYaw(face);
        } else {
            xRot = -90f * face.getModY();          // up: -90 (the item faces up), down: +90
            yRot = 180f;
        }
        return new Matrix4f()
                .rotateX(rad(xRot))
                .rotateY(rad(yRot))
                .translate(0f, 0f, invisible ? DEPTH_INVISIBLE : DEPTH_VISIBLE)
                .rotateZ(rad(Math.floorMod(turns, 8) * 45f))
                .scale(ITEM_SCALE);
    }

    /**
     * The converted display's transformation in FIXED mode: the frame pose, then Ry(-180°) to cancel the item display
     * renderer's own half turn. With the display at {@link #displayPosition} and unturned, this draws exactly what
     * the frame drew, for any model.
     */
    public static Matrix4f fixedTransformation(BlockFace face, int turns, boolean invisible) {
        return framePose(face, turns, invisible).rotateY(-HALF_TURN);
    }

    /**
     * The NONE-mode transformation that draws what a FIXED-mode display with {@code fixedTransformation} draws:
     * fixedTransformation · Ry(180°) · F · Ry(-180°). In NONE mode the client skips F, so it goes in here.
     *
     * @param modelFixed the model's own display.fixed transform F (see {@link #itemTransform}); exact only if the
     *                   server read it from the same pack the players have
     */
    public static Matrix4f noneTransformation(Matrix4f fixedTransformation, Matrix4f modelFixed) {
        return new Matrix4f(fixedTransformation).rotateY(HALF_TURN).mul(modelFixed).rotateY(-HALF_TURN);
    }

    /**
     * A model's display transform as the 26.3 client builds it from the model file (ItemTransform.Deserializer and
     * ItemTransform.apply, without the centring C): T(translation / 16, each clamped to +-5 blocks) ·
     * rotationXYZ(rotation in degrees) · S(scale, each clamped to +-4). Missing parts are null (0 / 0 / 1).
     */
    public static Matrix4f itemTransform(float[] translation, float[] rotation, float[] scale) {
        float[] t = translation == null ? new float[3] : translation;
        float[] r = rotation == null ? new float[3] : rotation;
        float[] s = scale == null ? new float[] {1, 1, 1} : scale;
        return new Matrix4f()
                .translate(clamp(t[0] / 16f, MAX_TRANSLATION), clamp(t[1] / 16f, MAX_TRANSLATION),
                        clamp(t[2] / 16f, MAX_TRANSLATION))
                .rotate(new Quaternionf().rotationXYZ(rad(r[0]), rad(r[1]), rad(r[2])))
                .scale(clamp(s[0], MAX_SCALE), clamp(s[1], MAX_SCALE), clamp(s[2], MAX_SCALE));
    }

    /**
     * The optional tidy step (config frames-tidy, or the word "tidy"): how far to move the model so that its side
     * towards the wall or floor the frame hung on lies on the nearest block line, when that side is within
     * {@code limit} blocks of it (a model sunk 0.07 into the floor ends up resting on it). The move is a pure
     * translation, so size and turn never change. Models resting on tilted feet ({@code feet}) count from each cube's
     * fourth corner towards the wall (a leaning leg's highest bottom corner), so their feet end up flat on it.
     *
     * @param corners model corners in model pixels (0-16 a block), as the packs give them
     * @param drawn   where the model's centred geometry is drawn, in world blocks: placement · Ry(180°) · F (the
     *                corners still go through C and the 1/16 pixel scale)
     * @param face    the frame's facing (the wall is on the other side)
     * @return the world-space move, or null when there's nothing to do
     */
    public static Vector3f flush(List<Vector3f> corners, Matrix4f drawn, BlockFace face, boolean feet, float limit) {
        if (corners == null || corners.isEmpty()) return null;
        Matrix4f toWorld = new Matrix4f(drawn).translate(-0.5f, -0.5f, -0.5f).scale(1 / 16f);
        Vector3f min = new Vector3f(Float.MAX_VALUE), max = new Vector3f(-Float.MAX_VALUE), v = new Vector3f();
        for (Vector3f c : corners) {
            toWorld.transformPosition(c, v);
            min.min(v);
            max.max(v);
        }
        int axis = face.getModX() != 0 ? 0 : face.getModY() != 0 ? 1 : 2;
        int sign = face.getModX() + face.getModY() + face.getModZ();
        // the frame faces away from the wall, so the model's side towards the wall is its low side for a positive facing
        float side = sign > 0 ? min.get(axis) : max.get(axis);
        float line = Math.round(side);
        float rest = side;
        if (feet && corners.size() >= 8) {
            rest = sign > 0 ? Float.MAX_VALUE : -Float.MAX_VALUE;
            float[] along = new float[8];
            for (int i = 0; i + 8 <= corners.size(); i += 8) {
                for (int j = 0; j < 8; j++) along[j] = toWorld.transformPosition(corners.get(i + j), v).get(axis);
                java.util.Arrays.sort(along);
                rest = sign > 0 ? Math.min(rest, along[3]) : Math.max(rest, along[4]);
            }
        }
        float gap = line - rest;
        if (Math.abs(line - side) > limit || Math.abs(gap) <= 1e-4f) return null;
        return new Vector3f().setComponent(axis, gap);
    }

    static float rad(float degrees) {
        return (float) Math.toRadians(degrees);
    }

    static float clamp(float v, float limit) {
        return Math.max(-limit, Math.min(limit, v));
    }
}
