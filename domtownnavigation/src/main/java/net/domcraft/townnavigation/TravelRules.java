package net.domcraft.townnavigation;

import java.util.*;

/** Pure validation shared by menus and the charge-before-spawn guard. */
final class TravelRules {
    record Entry(UUID id, String name, boolean capital) {}
    static List<Entry> sorted(Collection<Entry> entries) {
        return entries.stream().sorted(Comparator.comparing(Entry::capital).reversed()
                .thenComparing(Entry::name).thenComparing(Entry::id)).toList();
    }
    static int page(int requested, int count) {
        return Math.max(0, Math.min(requested, Math.max(0, (count - 1) / 45)));
    }
    static boolean membership(UUID expectedNation, UUID actorNation, UUID targetNation) {
        return expectedNation != null && expectedNation.equals(actorNation) && expectedNation.equals(targetNation);
    }
    static boolean costAccepted(Double expected, double actual) {
        return expected != null && Double.isFinite(actual) && actual >= 0 && expected.doubleValue() == actual;
    }
    static boolean safeTownName(String name) {
        return name != null && !name.isEmpty() && name.codePoints().noneMatch(c -> Character.isWhitespace(c)
                || Character.isISOControl(c) || c == '/' || c == '\\');
    }
}
