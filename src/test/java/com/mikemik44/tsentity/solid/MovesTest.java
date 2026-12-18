package com.mikemik44.tsentity.solid;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;

import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;

/** The undo record of /tsentity shift and settle. */
class MovesTest {

    private static float[] t(float x, Quaternionf l) {
        return new float[] {x, 0.5f, -0.25f, l.x, l.y, l.z, l.w, 1, 1, 1, 0, 0, 0, 1};
    }

    /** A line read back from the undo file is the entry that was written, whatever the fitted-for record holds. */
    @Test
    void entrySurvivesTheFile() {
        float[] before = t(0.1f, new Quaternionf().rotateY(0.3f)), after = t(0.1f, new Quaternionf().rotateY(0.4f));
        for (String fitted : new String[] {null, "theserver:chair|fixed\tand a tab\n"}) {
            Moves.Entry e = new Moves.Entry(UUID.randomUUID(), true, 1.5, 64.0625, -3.1, before, 2, 1.5f, 0.4f, fitted, 1.5, 63.9, -3.1, after);
            Moves.Entry r = Moves.Entry.parse(e.line());
            assertEquals(e.id(), r.id());
            assertTrue(r.base());
            assertEquals(64.0625, r.y());
            assertEquals(63.9, r.ay());
            assertArrayEquals(before, r.before());
            assertArrayEquals(after, r.after());
            assertEquals(0.4f, r.range());
            if (fitted == null) assertNull(r.fitted());
            else assertEquals(fitted, r.fitted());
        }
    }

    /** A rotation that came back from a saved chunk rescaled (or negated: the same turn) wasn't edited. */
    @Test
    void roundingIsNotAnEdit() {
        Quaternionf q = new Quaternionf().rotateXYZ(0.3f, -0.7f, 0.2f);
        Quaternionf saved = new Quaternionf(q.x * 1.00001f, q.y * 1.00001f, q.z * 1.00001f, q.w * 1.00001f);
        assertTrue(Moves.same(t(0.1f, q), t(0.1f, saved)));
        assertTrue(Moves.same(t(0.1f, q), t(0.1f, new Quaternionf(-q.x, -q.y, -q.z, -q.w))));
        assertTrue(Moves.same(t(0f, q), t(-0f, q)));
    }

    @Test
    void realEditsAreSeen() {
        Quaternionf q = new Quaternionf().rotateY(0.3f);
        assertFalse(Moves.same(t(0.1f, q), t(0.101f, q)));
        assertFalse(Moves.same(t(0.1f, q), t(0.1f, new Quaternionf().rotateY(0.31f))));
    }
}
