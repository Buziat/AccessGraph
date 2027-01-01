package accessgraph.company;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class FingerprintTest {
    private record Pair(Object first, Object second) {}

    @Test
    void differentValuesNeverLookTheSame() {
        var all = List.<Object>of("", "1", 1, true, "true", List.of(), List.of(""), List.of("a", "b"), List.of("a, b"), List.of(List.of("a"), "b"), List.of(List.of("a", "b")),
                new Pair("a", "b"), new Pair("a, second=b", ""), new Pair(Optional.empty(), ""), new Pair("", Optional.empty()), Map.of("a", "b"), Map.of("b", "a"));
        for (var one : all) for (var other : all) if (one != other) assertNotEquals(Fingerprint.of(one), Fingerprint.of(other), one + " and " + other);
        assertNotEquals(Fingerprint.of("a", "b"), Fingerprint.of("ab"));
        assertNotEquals(Fingerprint.of("a", "b"), Fingerprint.of("b", "a"));
    }

    /** The order of a set is not part of it, and can be another one after a restart. */
    @Test
    void equalValuesAlwaysLookTheSame() {
        assertEquals(Fingerprint.of(new LinkedHashSet<>(List.of("a", "b"))), Fingerprint.of(new LinkedHashSet<>(List.of("b", "a"))));
        var map = new LinkedHashMap<String, Integer>();
        map.put("b", 2);
        map.put("a", 1);
        assertEquals(Fingerprint.of(Map.of("a", 1, "b", 2)), Fingerprint.of(map));
        assertEquals(Fingerprint.of(SampleCompany.create().rules()), Fingerprint.of(SampleCompany.create().rules()));
    }
}
