package accessgraph;

import java.util.List;
import org.junit.jupiter.api.Test;
import static accessgraph.AuthorizationEngine.*;
import static accessgraph.AuthorizationEngine.Kind.*;
import static accessgraph.AuthorizationEngine.Truth.*;
import static accessgraph.AuthorizationEngine.Outcome.*;
import static accessgraph.AuthorizationEngine.Decision.*;
import static accessgraph.AuthorizationEngine.Mode.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class EngineTest {
    private static Policy<String> rule(String name, Kind kind, Truth value) {
        return new Policy<>(name, kind, r -> TRUE, r -> value);
    }

    private static Policy<String> unused(Kind kind, Truth target) {
        return new Policy<>("Unused", kind, r -> target, r -> {
            throw new AssertionError("Condition should never be invoked");
        });
    }

    private static List<Outcome> outcomes(Result result) {
        return result.trace().stream().map(Check::outcome).toList();
    }

    @Test
    void requirementsThenGrants() {
        var permit = rule("Engineering", GRANT, TRUE);
        var missing = rule("Training", REQUIREMENT, UNKNOWN);
        var denied = rule("Inactive", REQUIREMENT, FALSE);
        var both = List.of(permit, rule("Apollo", GRANT, TRUE));
        for (var mode : Mode.values()) {
            assertEquals(DENY, evaluate("read", List.of(), mode).decision());
            assertEquals(DENY, evaluate("read", List.of(rule("Training", REQUIREMENT, TRUE)), mode).decision());
            assertEquals(PERMIT, evaluate("read", List.of(unused(REQUIREMENT, FALSE), permit), mode).decision());
            assertEquals(DENY, evaluate("read", List.of(unused(GRANT, UNKNOWN)), mode).decision());
            var uncertain = evaluate("read", List.of(unused(REQUIREMENT, UNKNOWN), permit), mode);
            assertEquals(DENY, uncertain.decision());
            assertEquals(UNKNOWN_TARGET, uncertain.trace().getFirst().outcome());
            assertEquals(PERMIT, evaluate("read", List.of(rule("First", GRANT, UNKNOWN), permit), mode).decision());
            assertEquals(List.of(FAILED, UNKNOWN_CONDITION, FAILED),
                    outcomes(evaluate("read", List.of(denied, missing, rule("Expired", REQUIREMENT, FALSE)), mode)));
            assertEquals(PERMIT, evaluate("read", both, mode).decision());
        }
        assertEquals(List.of(PASSED, SKIPPED), outcomes(evaluate("read", List.of(permit, unused(GRANT, TRUE)), STANDARD)));
        assertEquals(List.of(PASSED, PASSED), outcomes(evaluate("read", both, EXPLAIN)));
        assertEquals(List.of(UNKNOWN_CONDITION, SKIPPED),
                outcomes(evaluate("read", List.of(unused(GRANT, TRUE), missing), STANDARD)));
        assertEquals(List.of(UNKNOWN_CONDITION, PASSED), outcomes(evaluate("read", List.of(permit, missing), EXPLAIN)));
    }

    /** Step 25. Waiving a requirement never gives access by itself, and the trace never calls it met. */
    @Test
    void waivedRequirements() {
        for (var mode : Mode.values()) for (var a : Truth.values()) for (var b : Truth.values()) for (var x : Truth.values()) {
            var waived = new Policy<String>("a", "A", REQUIREMENT, r -> TRUE, r -> a, true);
            var result = evaluate("read", List.of(waived, rule("B", REQUIREMENT, b), rule("X", GRANT, x)), mode);
            assertEquals(b == TRUE && x == TRUE ? PERMIT : DENY, result.decision());
            assertEquals(a == TRUE ? PASSED : WAIVED, result.trace().getFirst().outcome());
        }
        assertEquals(NOT_APPLICABLE, evaluate("read", List.of(new Policy<String>("a", "A", REQUIREMENT, r -> FALSE, r -> FALSE, true)), EXPLAIN).trace().getFirst().outcome());
        assertThrows(IllegalArgumentException.class, () -> new Policy<String>("x", "X", GRANT, r -> TRUE, r -> TRUE, true));
    }

    /** Exhausts all 3^4 combinations of two requirements and two grants, in mixed input order. */
    @Test
    void allCombinations() {
        int combinations = 0;
        for (var a : Truth.values()) for (var b : Truth.values())
        for (var x : Truth.values()) for (var y : Truth.values()) {
            var rules = List.of(rule("X", GRANT, x), rule("A", REQUIREMENT, a),
                    rule("Y", GRANT, y), rule("B", REQUIREMENT, b));
            var expected = a == TRUE && b == TRUE && (x == TRUE || y == TRUE) ? PERMIT : DENY;
            for (var mode : Mode.values()) {
                var result = evaluate("read", rules, mode);
                assertEquals(expected, result.decision());
                assertEquals(List.of("A", "B", "X", "Y"), result.trace().stream().map(Check::name).toList());
                assertEquals(result, evaluate("read", rules, mode));
            }
            combinations++;
        }
        assertEquals(81, combinations);
    }
}
