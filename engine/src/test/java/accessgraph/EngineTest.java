package accessgraph;

import java.util.List;
import static accessgraph.AuthorizationEngine.*;
import static accessgraph.AuthorizationEngine.Kind.*;
import static accessgraph.AuthorizationEngine.Truth.*;
import static accessgraph.AuthorizationEngine.Outcome.*;
import static accessgraph.AuthorizationEngine.Decision.*;
import static accessgraph.AuthorizationEngine.Mode.*;

/** Run directly with Java 21. No external test framework or assertion flags required. */
public final class EngineTest {
    private static void expect(Object expected, Object actual) {
        if (!expected.equals(actual)) throw new AssertionError("Expected " + expected + ", got " + actual);
    }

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

    public static void main(String[] args) {
        var permit = rule("Engineering", GRANT, TRUE);
        var missing = rule("Training", REQUIREMENT, UNKNOWN);
        var denied = rule("Inactive", REQUIREMENT, FALSE);
        var both = List.of(permit, rule("Apollo", GRANT, TRUE));
        for (var mode : Mode.values()) {
            expect(DENY, evaluate("read", List.of(), mode).decision());
            expect(DENY, evaluate("read", List.of(rule("Training", REQUIREMENT, TRUE)), mode).decision());
            expect(PERMIT, evaluate("read", List.of(unused(REQUIREMENT, FALSE), permit), mode).decision());
            expect(DENY, evaluate("read", List.of(unused(GRANT, UNKNOWN)), mode).decision());
            var uncertain = evaluate("read", List.of(unused(REQUIREMENT, UNKNOWN), permit), mode);
            expect(DENY, uncertain.decision());
            expect(UNKNOWN_TARGET, uncertain.trace().getFirst().outcome());
            expect(PERMIT, evaluate("read", List.of(rule("First", GRANT, UNKNOWN), permit), mode).decision());
            expect(List.of(FAILED, UNKNOWN_CONDITION, FAILED),
                    outcomes(evaluate("read", List.of(denied, missing, rule("Expired", REQUIREMENT, FALSE)), mode)));
            expect(PERMIT, evaluate("read", both, mode).decision());
        }
        expect(List.of(PASSED, SKIPPED), outcomes(evaluate("read", List.of(permit, unused(GRANT, TRUE)), STANDARD)));
        expect(List.of(PASSED, PASSED), outcomes(evaluate("read", both, EXPLAIN)));
        expect(List.of(UNKNOWN_CONDITION, SKIPPED),
                outcomes(evaluate("read", List.of(unused(GRANT, TRUE), missing), STANDARD)));
        expect(List.of(UNKNOWN_CONDITION, PASSED), outcomes(evaluate("read", List.of(permit, missing), EXPLAIN)));

        // Exhaust all 3^4 combinations of two requirements and two grants, in mixed input order.
        int combinations = 0;
        for (var a : Truth.values()) for (var b : Truth.values())
        for (var x : Truth.values()) for (var y : Truth.values()) {
            var rules = List.of(rule("X", GRANT, x), rule("A", REQUIREMENT, a),
                    rule("Y", GRANT, y), rule("B", REQUIREMENT, b));
            var expected = a == TRUE && b == TRUE && (x == TRUE || y == TRUE) ? PERMIT : DENY;
            for (var mode : Mode.values()) {
                var result = evaluate("read", rules, mode);
                expect(expected, result.decision());
                expect(List.of("A", "B", "X", "Y"), result.trace().stream().map(Check::name).toList());
                expect(result, evaluate("read", rules, mode));
            }
            combinations++;
        }
        System.out.println("PASS  " + combinations + " combinations in both modes, plus targeting and short-circuit checks");
    }
}
