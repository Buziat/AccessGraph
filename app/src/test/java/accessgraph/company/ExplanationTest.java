package accessgraph.company;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import accessgraph.Expression;
import accessgraph.Expression.*;
import accessgraph.Facts;
import static accessgraph.Expression.Operator.EQUAL;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ExplanationTest {
    private static final Facts FACTS = new Facts(Map.of("known", true, "empty", List.of()));

    private static Expression yes(String name) { return new Compare(new Attribute(name), EQUAL, new Literal(true)); }

    @Test
    void namesOnlyMissingFactsThatMatter() {
        assertEquals(List.of("a"), Explanation.missing(new And(List.of(yes("known"), yes("a"))), FACTS));
        assertEquals(List.of("a", "b"), Explanation.missing(new Or(List.of(yes("a"), new Not(yes("b")), yes("a"))), FACTS));
        // Whatever a is, the first group stays true. Only b leaves the result open.
        assertEquals(List.of("b"), Explanation.missing(new And(List.of(new Or(List.of(yes("known"), yes("a"))), yes("b"))), FACTS));
        // The same one level further down, followed by a group that is open.
        var decided = new And(List.of(new Not(yes("known")), new Or(List.of(yes("a"), yes("c")))));
        assertEquals(List.of("b"), Explanation.missing(new Or(List.of(decided, new And(List.of(yes("b"))))), FACTS));
        assertEquals(List.of("list"), Explanation.missing(new AnyItem(new Attribute("list"), yes("a")), FACTS));
        // This one is there and empty, so nothing is missing.
        assertEquals(List.of(), Explanation.missing(new EveryItem(new Attribute("empty"), yes("a")), FACTS));
    }
}
