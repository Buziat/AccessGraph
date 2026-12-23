package accessgraph.company;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import accessgraph.AuthorizationEngine.Decision;
import accessgraph.AuthorizationEngine.Kind;
import accessgraph.AuthorizationEngine.Mode;
import accessgraph.Expression.Attribute;
import accessgraph.Expression.HasItems;
import accessgraph.company.Company.*;
import static accessgraph.AuthorizationEngine.Decision.*;
import static accessgraph.Expression.Operator.EQUAL;
import static accessgraph.company.SampleCompany.request;

/** Run directly with Java 21. No external test framework or assertion flags required. */
public final class CompanyTest {
    private static void expect(Object expected, Object actual) {
        if (!expected.equals(actual)) throw new AssertionError("Expected " + expected + ", got " + actual);
    }

    private static void rejects(Runnable action) {
        try { action.run(); } catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("Expected a rejection");
    }

    private static void check(Decision expected, Company company, Request request) {
        for (var mode : Mode.values()) expect(expected, company.decide(request, mode).decision());
    }

    private static Company with(Company base, String id, Employee employee) {
        var employees = new HashMap<>(base.employees());
        employees.put(id, employee);
        return new Company(base.departments(), base.projects(), employees, base.resources(), base.rules());
    }

    /** Step 11. A department role covers every department below it. */
    private static void authorityReachesDown(Company company) {
        check(PERMIT, company, request("sally", "approve", "api"));
        check(PERMIT, company, request("omar", "approve", "api"));
        // It never reaches up. Omar manages Backend, not Engineering.
        check(DENY, company, request("omar", "approve", "manual"));

        var moved = company.moveDepartment("backend", Optional.of("operations"));
        check(DENY, moved, request("sally", "approve", "api"));
        check(PERMIT, moved, request("sally", "approve", "manual"));
        check(PERMIT, moved, request("omar", "approve", "api"));
        // The earlier snapshot still gives the earlier answer.
        check(PERMIT, company, request("sally", "approve", "api"));

        // A policy that needs less reach can compare the scope with the owner itself.
        var exact = new Company(company.departments(), company.projects(), company.employees(), company.resources(),
                List.of(new Rule("Exact department only", Kind.GRANT, new HasItems(new Attribute("user.roles")),
                        SampleCompany.role("Manager", "department", EQUAL, new Attribute("resource.owner")))));
        check(DENY, exact, request("sally", "approve", "api"));
        check(PERMIT, exact, request("sally", "approve", "manual"));
    }

    private static void membershipReachesUp(Company company) {
        check(PERMIT, company, request("omar", "read", "manual"));
        // Hardware and Backend share a parent. That does not make them one department.
        check(DENY, company, request("hana", "read", "api"));
        var moved = company.moveDepartment("backend", Optional.of("operations"));
        check(DENY, moved, request("omar", "read", "manual"));
        expect(Set.of("backend", "operations"),
                new HashSet<>((List<?>) moved.facts(request("omar", "read", "api")).get("user.departments").orElseThrow()));
    }

    private static void requirementsLimitManagers(Company company) {
        check(DENY, company, request("sally", "read", "prototype"));
        check(PERMIT, company, request("omar", "read", "prototype"));
        // Henry's training record is missing, which blocks internal documents and not public ones.
        check(DENY, company, request("henry", "read", "hermes-plan"));
        check(PERMIT, company, request("henry", "read", "handbook"));
    }

    private static void projectRoles(Company company) {
        check(PERMIT, company, request("sally", "approve", "banana-plan", "banana"));
        check(DENY, company, request("sally", "approve", "hermes-plan", "hermes"));
        check(DENY, company, request("sally", "approve", "banana-plan"));
        // Claiming the wrong project must not borrow authority from it.
        rejects(() -> company.decide(request("sally", "approve", "hermes-plan", "banana"), Mode.STANDARD));
    }

    private static void invalidData(Company company) {
        rejects(() -> company.moveDepartment("engineering", Optional.of("backend")));
        rejects(() -> company.moveDepartment("backend", Optional.of("backend")));
        rejects(() -> company.moveDepartment("backend", Optional.of("missing")));
        rejects(() -> company.moveDepartment("missing", Optional.empty()));
        rejects(() -> company.decide(request("missing", "read", "api"), Mode.STANDARD));
        rejects(() -> company.decide(request("sally", "read", "missing"), Mode.STANDARD));
        rejects(() -> with(company, "new", new Employee("New", Set.of("missing"), Set.of(), List.of(), Map.of())));
        rejects(() -> new RoleAssignment("Manager", ScopeType.DEPARTMENT, Optional.empty()));
        rejects(() -> new RoleAssignment("Engineer", ScopeType.COMPANY, Optional.of("backend")));

        // A custom attribute cannot pose as a real department membership.
        var impostor = with(company, "eve", new Employee("Eve", Set.of("sales"), Set.of(), List.of(),
                Map.of("departments", List.of("backend"), "training_completed", true)));
        check(DENY, impostor, request("eve", "read", "api"));
    }

    private static boolean isBelow(Map<String, Department> departments, String top, String target) {
        return top.equals(target) || departments.entrySet().stream()
                .anyMatch(e -> e.getValue().parent().equals(Optional.of(top)) && isBelow(departments, e.getKey(), target));
    }

    /** Compares decisions in random hierarchies with a separate search that walks down instead of up. */
    private static int randomHierarchies(Company base) {
        var random = new Random(11);
        int decisions = 0, permits = 0;
        for (int i = 0; i < 300; i++) {
            var departments = new HashMap<String, Department>();
            for (int d = 0; d < 8; d++) {
                departments.put("d" + d, new Department("D" + d,
                        d == 0 || random.nextInt(5) == 0 ? Optional.empty() : Optional.of("d" + random.nextInt(d))));
            }
            for (var managed : departments.keySet()) for (var owner : departments.keySet()) {
                var manager = new Employee("Manager", Set.of(), Set.of(),
                        List.of(new RoleAssignment("Manager", ScopeType.DEPARTMENT, Optional.of(managed))),
                        Map.of("training_completed", true));
                var company = new Company(departments, Map.of(), Map.of("m", manager), Map.of("r",
                        new Resource("R", "internal", OwnerType.DEPARTMENT, owner, Set.of())), base.rules());
                var expected = isBelow(departments, managed, owner) ? PERMIT : DENY;
                check(expected, company, request("m", "approve", "r"));
                decisions++;
                if (expected == PERMIT) permits++;
            }
        }
        if (permits < decisions / 10) throw new AssertionError("Too few permits to be meaningful: " + permits);
        return decisions;
    }

    public static void main(String[] args) {
        var company = SampleCompany.create();
        authorityReachesDown(company);
        membershipReachesUp(company);
        requirementsLimitManagers(company);
        projectRoles(company);
        invalidData(company);
        int decisions = randomHierarchies(company);
        System.out.println("PASS  Sample company, invalid data and " + decisions + " decisions in random hierarchies");
    }
}
