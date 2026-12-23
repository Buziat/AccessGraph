package accessgraph.company;

import org.junit.jupiter.api.Test;
import accessgraph.AuthorizationEngine.Kind;
import accessgraph.AuthorizationEngine.Mode;
import accessgraph.AuthorizationEngine.Outcome;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** The measurements mean something only if both modes give the expected answer and do the work they are said to do. */
class SyntheticPoliciesTest {
    @Test
    void theCasesAreWhatTheyClaim() {
        for (int count : new int[] {10, 100, 1000}) for (var which : SyntheticPolicies.Case.values()) {
            var company = SyntheticPolicies.company(count, which);
            int required = count / 10, grants = count - required;
            assertEquals(count, company.rules().size());
            int checked = switch (which) {
                case FIRST -> 1;
                case MIDDLE -> grants / 2 + 1;
                case LAST, NONE -> grants;
                case REFUSED -> 0;
            };
            assertEquals(required + checked, checks(company, which, Mode.STANDARD));
            assertEquals(count, checks(company, which, Mode.EXPLAIN));
            var passed = company.decide(SyntheticPolicies.request(), Mode.EXPLAIN).trace().stream().filter(c -> c.kind() == Kind.GRANT && c.outcome() == Outcome.PASSED).count();
            assertEquals(which == SyntheticPolicies.Case.NONE ? 0 : 1, passed);
        }
    }

    private static long checks(Company company, SyntheticPolicies.Case which, Mode mode) {
        var result = company.decide(SyntheticPolicies.request(), mode);
        assertEquals(which.expected(), result.decision());
        return result.trace().stream().filter(c -> c.outcome() != Outcome.SKIPPED).count();
    }
}
