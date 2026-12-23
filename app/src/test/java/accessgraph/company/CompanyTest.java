package accessgraph.company;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import accessgraph.AuthorizationEngine.Decision;
import accessgraph.AuthorizationEngine.Kind;
import accessgraph.AuthorizationEngine.Mode;
import accessgraph.Expression.Attribute;
import accessgraph.Expression.HasItems;
import accessgraph.company.AttributeDefinition.Type;
import accessgraph.company.Company.*;
import static accessgraph.AuthorizationEngine.Decision.*;
import static accessgraph.Expression.Operator.EQUAL;
import static accessgraph.company.SampleCompany.request;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CompanyTest {
    private final Company company = SampleCompany.create();

    private static void rejects(Executable action) { assertThrows(IllegalArgumentException.class, action); }

    private static void check(Decision expected, Company company, Request request) {
        for (var mode : Mode.values()) assertEquals(expected, company.decide(request, mode).decision());
    }

    private static Company with(Company base, String id, Employee employee) {
        var employees = new HashMap<>(base.employees());
        employees.put(id, employee);
        return new Company(base.departments(), base.projects(), base.roles(), base.attributes(), employees,
                base.resources(), base.rules());
    }

    /** Step 11. A department role covers every department below it. */
    @Test
    void authorityReachesDown() {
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
        var exact = new Company(company.departments(), company.projects(), company.roles(), company.attributes(),
                company.employees(), company.resources(), List.of(new Rule("exact", "Exact department only", Kind.GRANT, true, new HasItems(new Attribute("user.roles")),
                        SampleCompany.role("manager", "department", EQUAL, new Attribute("resource.owner")))));
        check(DENY, exact, request("sally", "approve", "api"));
        check(PERMIT, exact, request("sally", "approve", "manual"));
    }

    @Test
    void membershipReachesUp() {
        check(PERMIT, company, request("omar", "read", "manual"));
        // Hardware and Backend share a parent. That does not make them one department.
        check(DENY, company, request("hana", "read", "api"));
        var moved = company.moveDepartment("backend", Optional.of("operations"));
        check(DENY, moved, request("omar", "read", "manual"));
        assertEquals(Set.of("backend", "operations"),
                new HashSet<>((List<?>) moved.facts(request("omar", "read", "api")).get("user.departments").orElseThrow()));
    }

    @Test
    void requirementsLimitManagers() {
        check(DENY, company, request("sally", "read", "prototype"));
        check(PERMIT, company, request("omar", "read", "prototype"));
        // Henry's training record is missing, which blocks internal documents and not public ones.
        check(DENY, company, request("henry", "read", "hermes-plan"));
        check(PERMIT, company, request("henry", "read", "handbook"));
    }

    @Test
    void projectRoles() {
        check(PERMIT, company, request("sally", "approve", "banana-plan", "banana"));
        check(DENY, company, request("sally", "approve", "hermes-plan", "hermes"));
        check(DENY, company, request("sally", "approve", "banana-plan"));
        // Claiming the wrong project must not borrow authority from it.
        rejects(() -> company.decide(request("sally", "approve", "hermes-plan", "banana"), Mode.STANDARD));
    }

    @Test
    void invalidData() {
        rejects(() -> company.moveDepartment("engineering", Optional.of("backend")));
        rejects(() -> company.moveDepartment("backend", Optional.of("backend")));
        rejects(() -> company.moveDepartment("backend", Optional.of("missing")));
        rejects(() -> company.moveDepartment("missing", Optional.empty()));
        rejects(() -> company.decide(request("missing", "read", "api"), Mode.STANDARD));
        rejects(() -> company.decide(request("sally", "read", "missing"), Mode.STANDARD));
        rejects(() -> with(company, "new", new Employee("New", Set.of("missing"), Set.of(), List.of(), Map.of())));
        rejects(() -> new RoleAssignment("manager", ScopeType.DEPARTMENT, Optional.empty()));
        rejects(() -> new RoleAssignment("manager", ScopeType.COMPANY, Optional.of("backend")));

        // Custom values must match a definition.
        rejects(() -> with(company, "new", new Employee("New", Set.of(), Set.of(), List.of(), Map.of("undefined", 1))));
        rejects(() -> with(company, "new", new Employee("New", Set.of(), Set.of(), List.of(), Map.of("training_completed", "yes"))));
        rejects(() -> AttributeDefinition.of("Certifications", Type.LIST));
        rejects(() -> AttributeDefinition.of("Level", Type.ENUMERATION));

        // A custom attribute cannot pose as a real department membership.
        var attributes = new HashMap<>(company.attributes());
        attributes.put("departments", new AttributeDefinition("Departments", Type.LIST, Optional.of(Type.STRING), List.of()));
        var impostor = with(new Company(company.departments(), company.projects(), company.roles(), attributes,
                company.employees(), company.resources(), company.rules()), "eve",
                new Employee("Eve", Set.of("sales"), Set.of(), List.of(),
                        Map.of("departments", List.of("backend"), "training_completed", true)));
        check(DENY, impostor, request("eve", "read", "api"));
    }

    private static boolean isBelow(Map<String, Department> departments, String top, String target) {
        return top.equals(target) || departments.entrySet().stream()
                .anyMatch(e -> e.getValue().parent().equals(Optional.of(top)) && isBelow(departments, e.getKey(), target));
    }

    /** Compares decisions in random hierarchies with a separate search that walks down instead of up. */
    @Test
    void randomHierarchies() {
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
                        List.of(new RoleAssignment("manager", ScopeType.DEPARTMENT, Optional.of(managed))),
                        Map.of("training_completed", true));
                var generated = new Company(departments, Map.of(), company.roles(), company.attributes(),
                        Map.of("m", manager), Map.of("r",
                        new Resource("R", "plan", "internal", OwnerType.DEPARTMENT, owner, Set.of())), company.rules());
                var expected = isBelow(departments, managed, owner) ? PERMIT : DENY;
                check(expected, generated, request("m", "approve", "r"));
                decisions++;
                if (expected == PERMIT) permits++;
            }
        }
        if (permits < decisions / 10) throw new AssertionError("Too few permits to be meaningful: " + permits);
    }
}
