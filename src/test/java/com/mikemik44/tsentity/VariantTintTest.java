package com.mikemik44.tsentity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.mikemik44.tsentity.VariantTint.Pair;
import com.mikemik44.tsentity.VariantTint.Pick;

/** /tsentity variant convert: an untinted copy and a tinted one of the same model aren't the same thing. */
class VariantTintTest {

    static final List<Integer> BASE = List.of(), RED = List.of(0xFF0000), BLUE = List.of(0x0000FF), GREY = List.of(0x808080);

    @Test
    void aPairInOneColourSwapsTheModelAndEveryDisplayKeepsItsOwn() {
        List<Pair> base = List.of(new Pair(BASE, BASE));
        assertEquals(new Pick(0, false), VariantTint.pick(BASE, base));
        assertEquals(new Pick(0, true), VariantTint.pick(RED, base));
        List<Pair> red = List.of(new Pair(RED, RED));
        assertEquals(new Pick(0, true), VariantTint.pick(BLUE, red));
        assertEquals(new Pick(0, true), VariantTint.pick(BASE, red));   // untinted stays untinted
    }

    @Test
    void aPairThatChangesTheColourIsForThatColourOnly() {
        List<Pair> pairs = List.of(new Pair(BASE, GREY));
        assertEquals(new Pick(0, false), VariantTint.pick(BASE, pairs));
        assertNull(VariantTint.pick(RED, pairs));
        assertNull(VariantTint.pick(BASE, List.of(new Pair(RED, BASE))));
    }

    @Test
    void theExactColourWinsOverTheGeneralPair() {
        List<Pair> pairs = List.of(new Pair(BASE, BASE), new Pair(RED, BLUE), new Pair(null, BASE));
        assertEquals(new Pick(1, false), VariantTint.pick(RED, pairs));
        assertEquals(new Pick(0, true), VariantTint.pick(BLUE, pairs));
    }

    @Test
    void pairsFromOlderVersionsStillWorkAndNoLongerWipeAColour() {
        List<Pair> old = List.of(new Pair(null, BASE));
        assertEquals(new Pick(0, false), VariantTint.pick(BASE, old));
        assertEquals(new Pick(0, true), VariantTint.pick(RED, old));
    }

    @Test
    void coloursSurviveTheFile() {
        List<Integer> two = Arrays.asList(null, 0x00FF7F);
        assertEquals("-,00FF7F", VariantTint.write(two));
        assertEquals(two, VariantTint.read("-,00FF7F"));
        assertEquals(BASE, VariantTint.read(""));
        assertEquals(RED, VariantTint.trim(Arrays.asList(0xFF0000, null, null)));
        assertEquals(BASE, VariantTint.trim(Arrays.asList(null, null)));
    }
}
