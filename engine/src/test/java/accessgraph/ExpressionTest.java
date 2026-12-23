package accessgraph;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import accessgraph.AuthorizationEngine.*;
import accessgraph.Expression.*;
import static accessgraph.AuthorizationEngine.Truth.*;
import static accessgraph.Expression.Operator.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ExpressionTest {
    private static void rejects(Executable action) { assertThrows(IllegalArgumentException.class, action); }

    private static Expression compare(String attribute, Operator operator, Object value) {
        return new Compare(new Attribute(attribute), operator, new Literal(value));
    }

    private static Expression any(String attribute, Operator operator, Object value) {
        return new AnyItem(new Attribute(attribute), new Compare(new Item(), operator, new Literal(value)));
    }

    private static Expression every(String attribute, Operator operator, Object value) {
        return new EveryItem(new Attribute(attribute), new Compare(new Item(), operator, new Literal(value)));
    }

    private static Expression and(Expression... children) { return new And(List.of(children)); }
    private static Expression or(Expression... children) { return new Or(List.of(children)); }
    private static Expression not(Expression child) { return new Not(child); }

    private static Decision decide(Facts facts, Kind kind, Expression condition) {
        var always = new Policy<Facts>("Always", kind == Kind.GRANT ? Kind.REQUIREMENT : Kind.GRANT, f -> TRUE, f -> TRUE);
        var policy = new Policy<Facts>("Tested", kind, f -> TRUE, condition::evaluate);
        var standard = AuthorizationEngine.evaluate(facts, List.of(always, policy), Mode.STANDARD).decision();
        assertEquals(standard, AuthorizationEngine.evaluate(facts, List.of(always, policy), Mode.EXPLAIN).decision());
        return standard;
    }

    /** The decisions made in Step 9, checked through the authorization engine. */
    @Test
    void designDecisions() {
        var sally = new Facts(Map.of("user.departments", List.of("Engineering"), "user.contractor", false,
                "user.expiry_dates", List.of()));

        // 1. Unknown matters only when it could change the answer.
        var engineeringOrClearance = or(any("user.departments", EQUAL, "Engineering"),
                compare("user.clearance", GREATER_OR_EQUAL, 3));
        assertEquals(Decision.PERMIT, decide(sally, Kind.GRANT, engineeringOrClearance));
        var notExpiredContractor = not(and(compare("user.contractor", EQUAL, true),
                compare("user.badge_expired", EQUAL, true)));
        assertEquals(Decision.PERMIT, decide(sally, Kind.REQUIREMENT, notExpiredContractor));

        // 2. "All" over an empty list is unknown, so neither the rule nor its opposite can grant access.
        var allCurrent = every("user.expiry_dates", GREATER_OR_EQUAL, LocalDate.of(2026, 12, 22));
        assertEquals(UNKNOWN, allCurrent.evaluate(sally));
        assertEquals(Reason.EMPTY_LIST, allCurrent.explain(sally).getFirst().reason());
        for (var kind : Kind.values()) {
            assertEquals(Decision.DENY, decide(sally, kind, allCurrent));
            assertEquals(Decision.DENY, decide(sally, kind, not(allCurrent)));
        }

        // "Any" over an empty list is false, so a policy can ask whether someone has any at all.
        var hasAny = new HasItems(new Attribute("user.expiry_dates"));
        var anyExpired = any("user.expiry_dates", LESS, LocalDate.of(2026, 12, 22));
        assertEquals(FALSE, hasAny.evaluate(sally));
        assertEquals(FALSE, anyExpired.evaluate(sally));
        assertEquals(Reason.EMPTY_LIST, anyExpired.explain(sally).getFirst().reason());
        assertEquals(Decision.PERMIT, decide(sally, Kind.REQUIREMENT, not(anyExpired)));
        // The accepted cost: "none expired" alone grants to someone with none. Adding hasAny closes that.
        assertEquals(Decision.PERMIT, decide(sally, Kind.GRANT, not(anyExpired)));
        assertEquals(Decision.DENY, decide(sally, Kind.GRANT, and(hasAny, not(anyExpired))));
        var certified = new Facts(Map.of("user.expiry_dates", List.of(LocalDate.of(2027, 6, 1))));
        assertEquals(Decision.PERMIT, decide(certified, Kind.GRANT, and(hasAny, not(anyExpired))));
        // A missing list is still unknown. We do not know whether she has any.
        assertEquals(UNKNOWN, hasAny.evaluate(new Facts(Map.of())));
        assertEquals(UNKNOWN, anyExpired.evaluate(new Facts(Map.of())));

        // 3. NOT cannot turn a missing record into permission. A known false can.
        var notInvestigated = not(compare("user.under_investigation", EQUAL, true));
        assertEquals(UNKNOWN, notInvestigated.evaluate(sally));
        assertEquals(Decision.DENY, decide(sally, Kind.GRANT, notInvestigated));
        assertEquals(Decision.PERMIT, decide(new Facts(Map.of("user.under_investigation", false)), Kind.GRANT, notInvestigated));
    }

    @Test
    void comparisons() {
        var facts = new Facts(Map.of("level", 3, "name", "Advanced", "date", LocalDate.of(2027, 1, 5),
                "active", true, "scores", List.of(70, 90), "none", List.of()));
        assertEquals(TRUE, compare("level", EQUAL, new java.math.BigDecimal("3.0")).evaluate(facts));
        assertEquals(FALSE, compare("level", NOT_EQUAL, 3).evaluate(facts));
        assertEquals(FALSE, compare("level", LESS, 3).evaluate(facts));
        assertEquals(TRUE, compare("level", LESS_OR_EQUAL, 3).evaluate(facts));
        assertEquals(FALSE, compare("level", GREATER, 3).evaluate(facts));
        assertEquals(TRUE, compare("level", GREATER_OR_EQUAL, 3).evaluate(facts));
        assertEquals(TRUE, compare("date", GREATER, LocalDate.of(2026, 12, 31)).evaluate(facts));
        assertEquals(TRUE, compare("active", NOT_EQUAL, false).evaluate(facts));
        assertEquals(TRUE, new Compare(new Attribute("name"), EQUAL, new Attribute("name")).evaluate(facts));

        assertEquals(TRUE, every("scores", GREATER_OR_EQUAL, 70).evaluate(facts));
        assertEquals(FALSE, every("scores", GREATER, 70).evaluate(facts));
        assertEquals(TRUE, any("scores", EQUAL, 90).evaluate(facts));
        assertEquals(FALSE, any("scores", EQUAL, 80).evaluate(facts));
        assertEquals(TRUE, any("scores", GREATER, 70).evaluate(facts));
        assertEquals(FALSE, any("none", EQUAL, 80).evaluate(facts));
        assertEquals(TRUE, new HasItems(new Attribute("scores")).evaluate(facts));

        // Bad comparisons stay unknown under NOT and carry a different reason from missing data.
        for (var bad : List.of(compare("level", EQUAL, "3"), compare("name", LESS, "Beginner"),
                compare("scores", EQUAL, 70), compare("level", IN, 3), any("level", EQUAL, 3),
                every("level", EQUAL, 3), new HasItems(new Attribute("level")))) {
            assertEquals(UNKNOWN, not(bad).evaluate(facts));
            assertEquals(Reason.TYPE_MISMATCH, bad.explain(facts).getFirst().reason());
        }
        assertEquals(Reason.MISSING, compare("absent", EQUAL, 1).explain(facts).getFirst().reason());

        assertEquals(UNKNOWN, not(any("scores", EQUAL, "70")).evaluate(facts));
        assertEquals(TRUE, compare("level", IN, List.of(1, 3)).evaluate(facts));
        assertEquals(FALSE, compare("level", IN, List.of(1, 2)).evaluate(facts));
        assertEquals(FALSE, compare("level", IN, List.of()).evaluate(facts));
        assertEquals(UNKNOWN, new Compare(new Item(), EQUAL, new Literal(3)).evaluate(facts));

        rejects(() -> new And(List.of()));
        rejects(() -> new Or(List.of()));
        rejects(() -> new Literal(null));
        rejects(() -> new Literal(1.5));
        rejects(() -> new Literal(List.of(List.of(1))));
        rejects(() -> new Facts(Map.of("roles", List.of(Map.of("role", List.of("Lead"))))));
        rejects(() -> new Facts(Map.of("role", Map.of("role", "Lead"))));
    }

    private static Expression field(String name, Operator operator, Operand value) {
        return new Compare(new ItemField(name), operator, value);
    }

    private static Map<String, Object> role(String role, String type, String scope) {
        return Map.of("role", role, "scope_type", type, "scope", scope);
    }

    private static Facts with(List<?> roles, String project) {
        return new Facts(Map.of("user.roles", roles, "request.project", project));
    }

    /** Step 10. A role and its scope are checked together, on one assignment at a time. */
    @Test
    void scopedRoles() {
        var engineer = Map.of("role", "Software Engineer", "scope_type", "company");
        var sally = List.of(engineer, role("Lead", "project", "Banana"), role("Contributor", "project", "Hermes"));
        var isLead = field("role", EQUAL, new Literal("Lead"));
        var forProject = field("scope_type", EQUAL, new Literal("project"));
        var thisProject = field("scope", EQUAL, new Attribute("request.project"));
        var leadsProject = new AnyItem(new Attribute("user.roles"), and(isLead, forProject, thisProject));

        assertEquals(Decision.PERMIT, decide(with(sally, "Banana"), Kind.GRANT, leadsProject));
        assertEquals(Decision.DENY, decide(with(sally, "Hermes"), Kind.GRANT, leadsProject));
        // The bug this design avoids. Two separate checks can be satisfied by two different assignments.
        var roles = new Attribute("user.roles");
        var separated = and(new AnyItem(roles, isLead), new AnyItem(roles, thisProject));
        assertEquals(TRUE, separated.evaluate(with(sally, "Hermes")));
        // A department called Hermes is not the project called Hermes.
        assertEquals(Decision.DENY, decide(with(List.of(role("Lead", "department", "Hermes")), "Hermes"), Kind.GRANT, leadsProject));
        // The same policy covers a new project, and role or membership can still be checked alone.
        assertEquals(Decision.PERMIT, decide(with(List.of(role("Lead", "project", "Project 50")), "Project 50"), Kind.GRANT, leadsProject));
        assertEquals(TRUE, new AnyItem(roles, isLead).evaluate(with(sally, "Hermes")));
        assertEquals(TRUE, new AnyItem(roles, and(forProject, thisProject)).evaluate(with(sally, "Hermes")));
        // No assignments is a known false. An unspecified project is unknown.
        assertEquals(FALSE, leadsProject.evaluate(with(List.of(), "Hermes")));
        assertEquals(UNKNOWN, leadsProject.evaluate(new Facts(Map.of("user.roles", sally))));

        // Explain shows each assignment, so an administrator can see which one matched.
        var perAssignment = leadsProject.explain(with(sally, "Banana")).stream().filter(f -> f.depth() == 1).toList();
        assertEquals(List.of(FALSE, TRUE, FALSE), perAssignment.stream().map(Finding::value).toList());
        assertEquals(sally, perAssignment.stream().map(Finding::item).toList());

        // After an inner list check, the outer condition still refers to its own item.
        var inner = new AnyItem(new Literal(List.of("x")), new Compare(new Item(), EQUAL, new Literal("x")));
        assertEquals(TRUE, new AnyItem(roles, and(inner, isLead)).evaluate(with(sally, "Banana")));
        assertEquals(UNKNOWN, and(new AnyItem(roles, isLead), isLead).evaluate(with(sally, "Banana")));

        // A resource in several projects. One shared project is enough.
        var sharesProject = new AnyItem(roles, and(forProject, field("scope", IN, new Attribute("resource.projects"))));
        assertEquals(TRUE, sharesProject.evaluate(new Facts(Map.of("user.roles", sally, "resource.projects", List.of("Hermes", "Kiwi")))));
        assertEquals(FALSE, sharesProject.evaluate(new Facts(Map.of("user.roles", sally, "resource.projects", List.of("Kiwi")))));
    }

    @Test
    void explanations() {
        var tree = or(compare("a", EQUAL, true), not(compare("b", EQUAL, true)));
        var findings = tree.explain(new Facts(Map.of("a", true)));
        // Explain visits b even though a already decides the OR.
        assertEquals(List.of(TRUE, TRUE, UNKNOWN, UNKNOWN), findings.stream().map(Finding::value).toList());
        assertEquals(List.of(0, 1, 1, 2), findings.stream().map(Finding::depth).toList());
        assertEquals(List.of(Reason.GROUP, Reason.COMPARED, Reason.GROUP, Reason.MISSING),
                findings.stream().map(Finding::reason).toList());

        // Known limit: each condition is judged alone, so "a or not a" is unknown when a is missing.
        assertEquals(UNKNOWN, or(compare("a", EQUAL, true), not(compare("a", EQUAL, true))).evaluate(new Facts(Map.of())));
    }

    private static Expression randomTree(Random random, int depth, List<String> names) {
        if (depth == 0 || names.size() >= 6 || random.nextInt(4) == 0) {
            names.add("x" + names.size());
            return compare(names.getLast(), EQUAL, true);
        }
        if (random.nextInt(4) == 0) return not(randomTree(random, depth - 1, names));
        var children = new ArrayList<Expression>();
        for (int i = random.nextInt(1, 4); i > 0; i--) children.add(randomTree(random, depth - 1, names));
        return random.nextBoolean() ? new And(children) : new Or(children);
    }

    /** Ordinary two-valued logic, written separately so it can check the real evaluator. */
    private static boolean classical(Expression node, Map<String, Object> values) {
        return switch (node) {
            case And a -> a.children().stream().allMatch(c -> classical(c, values));
            case Or o -> o.children().stream().anyMatch(c -> classical(c, values));
            case Not n -> !classical(n.child(), values);
            case Compare c -> (boolean) values.get(((Attribute) c.left()).name());
            default -> throw new AssertionError("Not generated");
        };
    }

    /**
     * Checks decision 1 by its definition. Fill the missing fields in every possible way.
     * If every version agrees, that is the answer. If they disagree, the answer is unknown.
     */
    @Test
    void unknownOnlyWhenItMatters() {
        var random = new Random(9);
        int cases = 20_000, unknown = 0;
        for (int i = 0; i < cases; i++) {
            var names = new ArrayList<String>();
            var tree = randomTree(random, 4, names);
            var known = new HashMap<String, Object>();
            var missing = new ArrayList<String>();
            for (var name : names) {
                if (random.nextInt(3) == 0) missing.add(name); else known.put(name, random.nextBoolean());
            }
            boolean canBeTrue = false, canBeFalse = false;
            for (int bits = 0; bits < 1 << missing.size(); bits++) {
                var filled = new HashMap<>(known);
                for (int m = 0; m < missing.size(); m++) filled.put(missing.get(m), (bits >> m & 1) == 1);
                if (classical(tree, filled)) canBeTrue = true; else canBeFalse = true;
            }
            var expected = canBeTrue && canBeFalse ? UNKNOWN : canBeTrue ? TRUE : FALSE;
            var facts = new Facts(known);
            assertEquals(expected, tree.evaluate(facts));
            assertEquals(expected, tree.explain(facts).getFirst().value());
            if (expected == UNKNOWN) unknown++;
        }
        if (unknown < cases / 10 || unknown > cases * 9 / 10) throw new AssertionError("Unbalanced cases: " + unknown);
    }

    @Test
    void deepNesting() {
        Expression tree = compare("a", EQUAL, true);
        for (int i = 0; i < 100_000; i++) tree = not(tree);
        assertEquals(TRUE, tree.evaluate(new Facts(Map.of("a", true))));
        assertEquals(100_001, tree.explain(new Facts(Map.of("a", true))).size());
    }
}
