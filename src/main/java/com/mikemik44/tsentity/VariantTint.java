package com.mikemik44.tsentity;

import java.util.ArrayList;
import java.util.List;

/**
 * Which taught pair (/tsentity variant) a display takes, going by its colours as well as its model. Colours are one
 * 0xRRGGBB per tint slot, null where a slot shows its default; an empty list is the untinted base. No server types in
 * here, so the rule is tested on its own (VariantTintTest).
 */
final class VariantTint {

    /**
     * A pair's colours: those of the old copy and of the new copy it was taught with. {@code oldTint} is null for a
     * pair taught before colours were looked at (1.6.2 and earlier).
     */
    record Pair(List<Integer> oldTint, List<Integer> newTint) {
        /** Both copies had the same colours: the pair is about the model, whatever its colour. */
        boolean anyColour() {
            return oldTint == null || oldTint.equals(newTint);
        }
    }

    /** What to do with a display: the pair's index, and whether it keeps its own colours or takes the taught item's. */
    record Pick(int pair, boolean keepColours) {}

    private VariantTint() {}

    /**
     * The pair for a display in these colours, or null to leave it alone:
     * 1. the pair taught with exactly these colours, as taught (so base -> grey, red -> another model and so on);
     * 2. else a pair whose two copies had the same colours: the model is swapped, the display keeps its own colours;
     * 3. else a pair from before colours were looked at: the same, but an untinted display takes the taught item as is.
     * A pair that changes the colour never applies to a display in another colour.
     */
    static Pick pick(List<Integer> colours, List<Pair> pairs) {
        for (int i = 0; i < pairs.size(); i++) {
            if (colours.equals(pairs.get(i).oldTint())) return new Pick(i, false);
        }
        for (int i = 0; i < pairs.size(); i++) {
            if (pairs.get(i).oldTint() != null && pairs.get(i).anyColour()) return new Pick(i, true);
        }
        for (int i = 0; i < pairs.size(); i++) {
            if (pairs.get(i).oldTint() == null) return new Pick(i, !colours.isEmpty());
        }
        return null;
    }

    /** Without the unset slots at the end, so "slot 1 red" is the same however many slots the model has. */
    static List<Integer> trim(List<Integer> colours) {
        List<Integer> out = new ArrayList<>(colours);
        while (!out.isEmpty() && out.get(out.size() - 1) == null) out.remove(out.size() - 1);
        return out;
    }

    /** "FF0000,-,00FF00" for the file and the chat; "" for the untinted base. */
    static String write(List<Integer> colours) {
        List<String> out = new ArrayList<>();
        for (Integer c : colours) out.add(c == null ? "-" : String.format("%06X", c & 0xFFFFFF));
        return String.join(",", out);
    }

    /** The reverse of {@link #write}. */
    static List<Integer> read(String s) {
        List<Integer> out = new ArrayList<>();
        if (s == null || s.isEmpty()) return out;
        for (String c : s.split(",")) out.add(c.equals("-") ? null : (Integer) Integer.parseInt(c, 16));
        return out;
    }
}
