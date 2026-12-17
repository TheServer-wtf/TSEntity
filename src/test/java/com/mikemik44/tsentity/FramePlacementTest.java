package com.mikemik44.tsentity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.bukkit.block.BlockFace;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

/**
 * Checks FramePlacement against a separate, step-by-step copy of what the 26.3 client does (written from the client's
 * ItemFrameRenderer.submit, DisplayRenderer.submit / ItemDisplayRenderer.submitInner and ItemTransform.apply, not
 * from FramePlacement), for every facing, every 45° turn, visible and invisible frames, and models with and without
 * their own frame transform (display.fixed), including ones that change the size and the position.
 */
class FramePlacementTest {

    static final float EPS = 1e-4f;
    static final BlockFace[] FACES = {BlockFace.UP, BlockFace.DOWN, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST,
            BlockFace.WEST};

    /** Model frame transforms (display.fixed) to try: none, vanilla parents', and the kind TS props set. */
    static Map<String, Matrix4f> frameTransforms() {
        Map<String, Matrix4f> m = new LinkedHashMap<>();
        m.put("none (no display.fixed)", new Matrix4f());
        m.put("vanilla block/block (scale 0.5)", FramePlacement.itemTransform(null, null, new float[] {0.5f, 0.5f, 0.5f}));
        m.put("vanilla item/generated (turned 180)", FramePlacement.itemTransform(null, new float[] {0, 180, 0}, null));
        m.put("floor prop (turned, moved 18.25 px, scale 2)", FramePlacement.itemTransform(new float[] {0, 0, 18.25f},
                new float[] {-90, -90, 0}, new float[] {2, 2, 2}));
        m.put("counter (uneven scale 2 x 1.88 x 2)", FramePlacement.itemTransform(new float[] {0, -0.9f, 18},
                new float[] {0, -180, 0}, new float[] {2, 1.88f, 2}));
        m.put("tablet (moved 20 px up, scale 3.49 x 4 x 4)", FramePlacement.itemTransform(new float[] {-0.3f, 20.01f, -0.5f},
                null, new float[] {3.49f, 4, 4}));
        m.put("tilted (odd angles)", FramePlacement.itemTransform(new float[] {1.5f, -2, 3},
                new float[] {12.5f, 33, -7}, new float[] {1.2f, 0.8f, 1.6f}));
        return m;
    }

    // --- the 26.3 client, written out step by step -------------------------------------------------------------

    /** Where the vanilla item frame entity stands: the centre of its block minus 0.46875 along its facing. */
    static Vector3d frameEntityPosition(int bx, int by, int bz, BlockFace face) {
        return new Vector3d(bx + 0.5 - 0.46875 * face.getModX(), by + 0.5 - 0.46875 * face.getModY(),
                bz + 0.5 - 0.46875 * face.getModZ());
    }

    /** Direction.toYRot: get2DDataValue (south 0, west 1, north 2, east 3) times 90. */
    static float toYRot(BlockFace face) {
        return switch (face) {
            case SOUTH -> 0;
            case WEST -> 90;
            case NORTH -> 180;
            case EAST -> 270;
            default -> 0;
        };
    }

    /**
     * ItemFrameRenderer.submit (26.3), up to the model's own vertices: the dispatcher's T(position + render offset)
     * and the renderer's T(-render offset) leave T(position); then T(0.46875 * facing), Rx, Ry, T(0, 0, 0.5 or 0.4375),
     * Rz(rotation * 360 / 8), S(0.5); then the item layer: ItemTransform.apply(FIXED) = T · R · S · T(-0.5).
     */
    static Matrix4f clientFrame(Vector3d pos, BlockFace face, int rotation, boolean invisible, Matrix4f fixed) {
        Matrix4f m = new Matrix4f().translation((float) pos.x, (float) pos.y, (float) pos.z);
        m.translate(0.46875f * face.getModX(), 0.46875f * face.getModY(), 0.46875f * face.getModZ());
        float xRot, yRot;
        if (face.getModY() == 0) {
            xRot = 0;
            yRot = 180f - toYRot(face);
        } else {
            xRot = -90 * face.getModY();             // -90 * axisDirection.getStep()
            yRot = 180f;
        }
        m.rotate(new Quaternionf().rotationX((float) Math.toRadians(xRot)));
        m.rotate(new Quaternionf().rotationY((float) Math.toRadians(yRot)));
        m.translate(0, 0, invisible ? 0.5f : 0.4375f);
        m.rotate(new Quaternionf().rotationZ((float) Math.toRadians(rotation * 360f / 8f)));
        m.scale(0.5f, 0.5f, 0.5f);
        return m.mul(fixed).translate(-0.5f, -0.5f, -0.5f);
    }

    /**
     * DisplayRenderer.submit + ItemDisplayRenderer.submitInner (26.3): T(position), rotationYXZ(-yaw, pitch, 0) for a
     * FIXED billboard, the transformation, Ry(PI), then the item layer: ItemTransform.apply for the mode (the model's
     * display.fixed in FIXED mode; NO_TRANSFORM, only T(-0.5), in NONE mode).
     */
    static Matrix4f clientDisplay(Vector3d pos, float yaw, float pitch, Matrix4f transformation, boolean fixedMode,
                                  Matrix4f fixed) {
        Matrix4f m = new Matrix4f().translation((float) pos.x, (float) pos.y, (float) pos.z);
        m.rotate(new Quaternionf().rotationYXZ((float) Math.toRadians(-yaw), (float) Math.toRadians(pitch), 0));
        m.mul(transformation);
        m.rotate(new Quaternionf().rotationY((float) Math.PI));
        if (fixedMode) m.mul(fixed);
        return m.translate(-0.5f, -0.5f, -0.5f);
    }

    /** A model's corners in 0..1 block units (what C and the pixel scale leave): a whole block and an odd box. */
    static List<Vector3f> samplePoints() {
        List<Vector3f> pts = new ArrayList<>();
        for (int i = 0; i < 8; i++) pts.add(new Vector3f(i & 1, i >> 1 & 1, i >> 2 & 1));
        pts.add(new Vector3f(0.3125f, 0.8f, -0.25f));
        pts.add(new Vector3f(1.75f, 0.1f, 0.5f));
        return pts;
    }

    static void assertSameDrawing(Matrix4f expected, Matrix4f actual, String what) {
        for (Vector3f p : samplePoints()) {
            Vector3f e = expected.transformPosition(p, new Vector3f()), a = actual.transformPosition(p, new Vector3f());
            assertTrue(e.distance(a) < EPS, what + ": point " + p + " drawn at " + a + ", the frame drew it at " + e);
        }
    }

    // --- the conversion ------------------------------------------------------------------------------------------

    @Test
    void displayStandsInTheCentreOfTheFramesBlock() {
        for (BlockFace face : FACES) {
            Vector3d frame = frameEntityPosition(3, 70, -2, face);
            Vector3d at = FramePlacement.displayPosition(frame.x, frame.y, frame.z, face);
            assertEquals(3.5, at.x, 1e-9, face.name());
            assertEquals(70.5, at.y, 1e-9, face.name());
            assertEquals(-1.5, at.z, 1e-9, face.name());
        }
    }

    @Test
    void fixedModeDrawsExactlyWhatTheFrameDrewForEveryModel() {
        int cases = 0;
        for (var model : frameTransforms().entrySet()) {
            for (BlockFace face : FACES) {
                for (int turns = 0; turns < 8; turns++) {
                    for (boolean invisible : new boolean[] {false, true}) {
                        Vector3d frame = frameEntityPosition(12, 64, -7, face);
                        Matrix4f expected = clientFrame(frame, face, turns, invisible, model.getValue());
                        Vector3d at = FramePlacement.displayPosition(frame.x, frame.y, frame.z, face);
                        Matrix4f t = FramePlacement.fixedTransformation(face, turns, invisible);
                        Matrix4f actual = clientDisplay(at, 0, 0, t, true, model.getValue());
                        assertSameDrawing(expected, actual, model.getKey() + ", " + face + ", turn " + turns
                                + (invisible ? ", invisible" : ""));
                        cases++;
                    }
                }
            }
        }
        assertEquals(7 * 6 * 8 * 2, cases);
    }

    @Test
    void noneModeDrawsTheSameOnceTheModelsFrameTransformIsBakedIn() {
        for (var model : frameTransforms().entrySet()) {
            for (BlockFace face : FACES) {
                for (int turns = 0; turns < 8; turns++) {
                    Vector3d frame = frameEntityPosition(-30, 5, 41, face);
                    Matrix4f expected = clientFrame(frame, face, turns, false, model.getValue());
                    Vector3d at = FramePlacement.displayPosition(frame.x, frame.y, frame.z, face);
                    Matrix4f t = FramePlacement.noneTransformation(
                            FramePlacement.fixedTransformation(face, turns, false), model.getValue());
                    Matrix4f actual = clientDisplay(at, 0, 0, t, false, model.getValue());
                    assertSameDrawing(expected, actual, model.getKey() + ", " + face + ", turn " + turns + " (none)");
                }
            }
        }
    }

    /**
     * Why FIXED is the default: in NONE mode the model's frame transform has to come from the server's packs. With
     * the wrong one (here: a vanilla parent's the packs don't include, read as "none") the prop changes size or turns.
     */
    @Test
    void noneModeWithAMissingFrameTransformChangesTheProp() {
        Vector3d frame = frameEntityPosition(0, 64, 0, BlockFace.SOUTH);
        Vector3d at = FramePlacement.displayPosition(frame.x, frame.y, frame.z, BlockFace.SOUTH);
        Matrix4f fixedT = FramePlacement.fixedTransformation(BlockFace.SOUTH, 0, false);

        // a cube_all block prop: the frame draws it at half its size (block/block's display.fixed scale 0.5) ...
        Matrix4f half = FramePlacement.itemTransform(null, null, new float[] {0.5f, 0.5f, 0.5f});
        Matrix4f frameDrew = clientFrame(frame, BlockFace.SOUTH, 0, false, half);
        // ... a NONE display baked with "no frame transform" draws it twice as big
        Matrix4f wrong = clientDisplay(at, 0, 0, FramePlacement.noneTransformation(fixedT, new Matrix4f()), false, half);
        float frameSize = frameDrew.transformPosition(new Vector3f(1, 0, 0), new Vector3f())
                .distance(frameDrew.transformPosition(new Vector3f(0, 0, 0), new Vector3f()));
        float wrongSize = wrong.transformPosition(new Vector3f(1, 0, 0), new Vector3f())
                .distance(wrong.transformPosition(new Vector3f(0, 0, 0), new Vector3f()));
        assertEquals(0.25f, frameSize, EPS);
        assertEquals(0.5f, wrongSize, EPS);

        // a flat item/generated sprite: the frame turns it 180° (display.fixed rotation [0, 180, 0]); without that the
        // NONE display shows its back
        Matrix4f turned = FramePlacement.itemTransform(null, new float[] {0, 180, 0}, null);
        Matrix4f spriteFrame = clientFrame(frame, BlockFace.SOUTH, 0, false, turned);
        Matrix4f spriteWrong = clientDisplay(at, 0, 0, FramePlacement.noneTransformation(fixedT, new Matrix4f()), false,
                turned);
        Vector3f p = new Vector3f(1, 1, 0.5f);
        assertTrue(spriteFrame.transformPosition(p, new Vector3f()).distance(spriteWrong.transformPosition(p, new Vector3f())) > 0.4f);

        // FIXED mode needs no pack at all: right for both
        assertSameDrawing(frameDrew, clientDisplay(at, 0, 0, fixedT, true, half), "block in FIXED mode");
        assertSameDrawing(spriteFrame, clientDisplay(at, 0, 0, fixedT, true, turned), "sprite in FIXED mode");
    }

    /** Worked by hand: a frame on the south side of the block at (0, 64, -1), so it stands in block (0, 64, 0). */
    @Test
    void knownPointsOnASouthFacingWallFrame() {
        Vector3d frame = frameEntityPosition(0, 64, 0, BlockFace.SOUTH);   // (0.5, 64.5, 0.03125)
        assertEquals(0.03125, frame.z, 1e-9);
        Vector3d at = FramePlacement.displayPosition(frame.x, frame.y, frame.z, BlockFace.SOUTH);
        Matrix4f fixedT = FramePlacement.fixedTransformation(BlockFace.SOUTH, 0, false);
        Vector3f corner = new Vector3f(1, 1, 1);                           // pixel (16, 16, 16) after C and 1/16

        // no frame transform: C -> (0.5, 0.5, 0.5), S(0.5) -> 0.25s, T(z 0.4375) -> z 0.6875, Ry(180) -> (-0.25, 0.25,
        // -0.6875), plus the block centre (0.5, 64.5, 0.5): (0.25, 64.75, -0.1875), half of it in the wall as in vanilla
        Vector3f plain = clientDisplay(at, 0, 0, fixedT, true, new Matrix4f()).transformPosition(corner, new Vector3f());
        assertEquals(new Vector3f(0.25f, 64.75f, -0.1875f).distance(plain), 0, EPS);

        // the model's frame transform doubles it and moves it 8 px out: C -> 0.5s, S(2) -> 1s, T(z 0.5) -> z 1.5,
        // S(0.5) -> (0.5, 0.5, 0.75), T(z 0.4375) -> z 1.1875, Ry(180) -> (-0.5, 0.5, -1.1875), plus the centre:
        Matrix4f bigger = FramePlacement.itemTransform(new float[] {0, 0, 8}, null, new float[] {2, 2, 2});
        Vector3f expected = new Vector3f(0.0f, 65.0f, -0.6875f);
        assertEquals(0, expected.distance(clientFrame(frame, BlockFace.SOUTH, 0, false, bigger).transformPosition(corner, new Vector3f())), EPS);
        assertEquals(0, expected.distance(clientDisplay(at, 0, 0, fixedT, true, bigger).transformPosition(corner, new Vector3f())), EPS);
        Matrix4f noneT = FramePlacement.noneTransformation(fixedT, bigger);
        assertEquals(0, expected.distance(clientDisplay(at, 0, 0, noneT, false, bigger).transformPosition(corner, new Vector3f())), EPS);
    }

    /** Worked by hand: a floor frame (facing up) in block (3, 70, -2), turned twice (90°). */
    @Test
    void knownPointOnAFloorFrameTurnedTwice() {
        Vector3d frame = frameEntityPosition(3, 70, -2, BlockFace.UP);
        Vector3d at = FramePlacement.displayPosition(frame.x, frame.y, frame.z, BlockFace.UP);
        Matrix4f t = FramePlacement.fixedTransformation(BlockFace.UP, 2, false);
        // pixel (16, 0, 8): C -> (0.5, -0.5, 0), S(0.5) -> (0.25, -0.25, 0), Rz(90) -> (0.25, 0.25, 0),
        // T(z 0.4375), Ry(180) -> (-0.25, 0.25, -0.4375), Rx(-90) -> (-0.25, -0.4375, -0.25), plus (3.5, 70.5, -1.5):
        // 1/16 above the floor, as a visible floor frame draws it
        Vector3f p = clientDisplay(at, 0, 0, t, true, new Matrix4f()).transformPosition(new Vector3f(1, 0, 0.5f), new Vector3f());
        assertEquals(0, new Vector3f(3.25f, 70.0625f, -1.75f).distance(p), EPS);
    }

    @Test
    void itemTransformReadsTheFileLikeTheClient() {
        // translation is in pixels (1/16 block) and clamped to +-5 blocks; scale is clamped to +-4
        Matrix4f m = FramePlacement.itemTransform(new float[] {0, 0, 18.25f}, null, null);
        assertEquals(18.25f / 16f, m.m32(), 1e-6f);
        Matrix4f far = FramePlacement.itemTransform(new float[] {100, -100, 0}, null, new float[] {10, 1, -6});
        assertEquals(5f, far.m30(), 1e-6f);
        assertEquals(-5f, far.m31(), 1e-6f);
        assertEquals(4f, far.m00(), 1e-6f);
        assertEquals(-4f, far.m22(), 1e-6f);
        // rotation X then Y then Z (rotationXYZ), in degrees
        Matrix4f r = FramePlacement.itemTransform(null, new float[] {0, 90, 0}, null);
        Vector3f x = r.transformDirection(new Vector3f(1, 0, 0));
        assertEquals(0, new Vector3f(0, 0, -1).distance(x), 1e-6f);
    }

    @Test
    void framePoseRejectsAFacingNoFrameHas() {
        try {
            FramePlacement.framePose(BlockFace.NORTH_EAST, 0, false);
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("NORTH_EAST accepted");
    }

    // --- the optional tidy (flush) step --------------------------------------------------------------------------

    /** One whole-block cube, in pixels. */
    static List<Vector3f> cube() {
        List<Vector3f> c = new ArrayList<>();
        for (int i = 0; i < 8; i++) c.add(new Vector3f((i & 1) * 16, (i >> 1 & 1) * 16, (i >> 2 & 1) * 16));
        return c;
    }

    /** Where a FIXED display made from a floor frame in block (0, 64, 0) draws a model with this frame transform. */
    static Matrix4f floorDrawn(Matrix4f fixed) {
        return new Matrix4f().translation(0.5f, 64.5f, 0.5f).mul(FramePlacement.fixedTransformation(BlockFace.UP, 0, false))
                .rotateY((float) Math.PI).mul(fixed);
    }

    /**
     * A floor frame draws a cube flat: its middle 1/16 above the floor (depth 0.4375 from the block centre), at half
     * size, so its bottom is at 64 + 0.0625 - 0.25 = 63.8125. In the frame's own axes +z points into the floor, so a
     * model transform moving it by -z px (before the frame's half size) lifts it by z / 32 blocks.
     */
    static Matrix4f liftedBy(float blocks) {
        return FramePlacement.itemTransform(new float[] {0, 0, -blocks * 32}, null, null);
    }

    @Test
    void flushPullsAModelSunkALittleIntoTheFloorOntoIt() {
        // lifted until its bottom is 0.07 under the floor: the tidy step moves it up by those 0.07 and nothing else
        Vector3f move = FramePlacement.flush(cube(), floorDrawn(liftedBy(0.1875f - 0.07f)), BlockFace.UP, false, 0.1f);
        assertNotNull(move);
        assertEquals(0.07f, move.y, 1e-4f);
        assertEquals(0f, move.x, 0f);
        assertEquals(0f, move.z, 0f);
    }

    @Test
    void flushLeavesAModelThatIsFurtherAwayOrAlreadyOnTheLine() {
        // 0.3 under the floor: further than 0.1, so taken as meant and left alone
        assertNull(FramePlacement.flush(cube(), floorDrawn(liftedBy(0.1875f - 0.3f)), BlockFace.UP, false, 0.1f));
        // bottom exactly on the floor already
        assertNull(FramePlacement.flush(cube(), floorDrawn(liftedBy(0.1875f)), BlockFace.UP, false, 0.1f));
    }
}
