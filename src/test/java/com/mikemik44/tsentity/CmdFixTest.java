package com.mikemik44.tsentity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.mikemik44.tsentity.culling.Models;

/** /tsentity fixcmd's rule: each float moves onto the threshold the client already shows for it, or is left alone. */
class CmdFixTest {

    static Models.Dispatch range(int index, float scale, Float... thresholds) {
        return new Models.Dispatch(index, scale, List.of(thresholds));
    }

    @Test
    void nineWithThresholdsFiveAndTenBecomesFive() {
        CmdFix.Snapped s = CmdFix.snap(List.of(9f), List.of(range(0, 1, 5f, 10f)));
        assertEquals(List.of(5f), s.floats());
        assertTrue(s.notes().isEmpty(), s.notes().toString());
    }

    @Test
    void exactValuesStay() {
        assertEquals(List.of(10f), CmdFix.snap(List.of(10f), List.of(range(0, 1, 5f, 10f))).floats());
        assertEquals(List.of(5f), CmdFix.snap(List.of(5f), List.of(range(0, 1, 5f, 10f))).floats());
    }

    @Test
    void underEveryThresholdIsLeftAloneAndReported() {
        CmdFix.Snapped s = CmdFix.snap(List.of(4f), List.of(range(0, 1, 5f, 10f)));
        assertEquals(List.of(4f), s.floats());
        assertEquals(1, s.notes().size());
        assertTrue(s.notes().get(0).contains("fallback"), s.notes().get(0));
    }

    @Test
    void eachIndexMovesOnItsOwnAndOthersAreKept() {
        CmdFix.Snapped s = CmdFix.snap(List.of(7f, 3.5f, 99f), List.of(range(0, 1, 1f, 5f), range(1, 1, 2f, 4f)));
        assertEquals(List.of(5f, 2f, 99f), s.floats());
    }

    @Test
    void scaledDispatchesStoreTheValueThatLandsExactly() {
        // scale 2: the client compares 2 * value; 2 * 4.5 = 9 is between 8 and 10, so 8 shows: 4 is stored
        CmdFix.Snapped s = CmdFix.snap(List.of(4.5f), List.of(range(0, 2, 8f, 10f)));
        assertEquals(List.of(4f), s.floats());
    }

    @Test
    void aFloatAnotherDispatchReadsExactlyIsLeftAlone() {
        // a composite of two parts reading the same float: 9 is exact for the second, so moving it would change that part
        CmdFix.Snapped s = CmdFix.snap(List.of(9f), List.of(range(0, 1, 5f, 10f), range(0, 1, 1f, 9f)));
        assertEquals(List.of(9f), s.floats());
        assertEquals(1, s.notes().size());
    }

    @Test
    void legacyOverridesUseTheLastInFileOrder() {
        List<Models.LegacyOverride> o = List.of(new Models.LegacyOverride(1, "a"), new Models.LegacyOverride(5, "b"),
                new Models.LegacyOverride(3, "c"));
        assertEquals(List.of(3f), CmdFix.snapLegacy(List.of(6f), o).floats());
        assertEquals(List.of(3f), CmdFix.snapLegacy(List.of(3f), o).floats());
        // 5 lands on an override, but a later one (3) is also at or under 5 and wins: the client showed c
        assertEquals(List.of(3f), CmdFix.snapLegacy(List.of(5f), o).floats());
        CmdFix.Snapped under = CmdFix.snapLegacy(List.of(0.5f), o);
        assertEquals(List.of(0.5f), under.floats());
        assertEquals(1, under.notes().size());
    }
}
