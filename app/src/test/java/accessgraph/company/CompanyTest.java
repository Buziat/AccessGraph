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

    /** Step 15, with the example it was decided on. Sally works in Backend and contributes to Banana. */
    @Test
    void visibility() {
        var sally = new Employee("Sally", Set.of("backend"), Set.of("banana"),
                List.of(new RoleAssignment("contributor", ScopeType.PROJECT, Optional.of("banana"))), Map.of("training_completed", true));
        var resources = new HashMap<>(company.resources());
        resources.put("banana-budget", new Resource("Banana Budget", "budget", "internal", OwnerType.PROJECT, "banana", Set.of("banana")));
        resources.put("kiwi-plan", new Resource("Kiwi Plan", "plan", "internal", OwnerType.PROJECT, "kiwi", Set.of("kiwi")));
        resources.put("hardware-notes", new Resource("Hardware Notes", "manual", "internal", OwnerType.DEPARTMENT, "hardware", Set.of()));
        var example = with(new Company(company.departments(), company.projects(), company.roles(), company.attributes(),
                company.employees(), resources, company.rules()), "sally", sally);

        // Outside Backend, including the sibling department Hardware.
        for (var hidden : List.of("forecast", "hermes-plan", "hermes-budget", "hardware-notes"))
            assertEquals("hidden", visibility(example, "sally", hidden), hidden);
        // Other Backend projects, and the part of Banana that is for leads.
        for (var locked : List.of("kiwi-plan", "prototype", "banana-budget"))
            assertEquals("locked", visibility(example, "sally", locked), locked);
        // Backend is part of Engineering, so the Engineering Manual is hers to read.
        for (var open : List.of("api", "banana-plan", "handbook", "manual"))
            assertEquals("open", visibility(example, "sally", open), open);

        // Backend's projects move with it. Hana in Hardware sees them only once Backend is hers.
        assertEquals("hidden", visibility(example, "hana", "kiwi-plan"));
        assertEquals("locked", visibility(example.moveDepartment("hardware", Optional.of("backend")), "hana", "kiwi-plan"));
        // Whoever can use a document can see it, even when no policy mentions discovering.
        var withoutDiscover = new Company(example.departments(), example.projects(), example.roles(), example.attributes(),
                example.employees(), resources, example.rules().stream().filter(r -> !r.id().endsWith("discover")).toList());
        assertEquals("open", visibility(withoutDiscover, "sally", "api"));
        assertEquals("hidden", visibility(withoutDiscover, "sally", "kiwi-plan"));
    }

    private static String visibility(Company company, String employee, String resource) {
        if (!company.canSee(employee, resource, SampleCompany.TODAY)) return "hidden";
        return company.allowed(employee, "read", resource, SampleCompany.TODAY).isPresent() ? "open" : "locked";
    }

    @Test
    void invalidData() {
        rejects(() -> new Company(company.departments(), Map.of("x", new Project("X", Optional.of("missing"))), company.roles(),
                company.attributes(), Map.of(), Map.of(), company.rules()));
        rejects(() -> company.moveDepartment("engineering", Optional.of("backend")));
        rejects(() -> company.moveDepartment("backend", Optional.of("backend")));
        rejects(() -> company.moveDepartment("backend", Optional.of("missing")));
        rejects(() -> company.moveDepartment("missing", Optional.empty()));
        rejects(() -> company.decide(request("missing", "read", "api"), Mode.STANDARD));
        rejects(() -> company.decide(request("sally", "read", "missing"), Mode.STANDARD));
        rejects(() -> with(company, "new", new Employee("New", Set.of("missing"), Set.of(), List.of(), Map.of())));
        rejects(() -> new RoleAssignment("manager", ScopeType.DEPARTMENT, Optional.empty()));
        rejects(() -> new RoleAssignment("manager", ScopeType.COMPANY, Optional.of("backend")));

        rejects(() -> company.delegateRoles("hr", Set.of("administrator")));
        rejects(() -> company.delegateRoles("hr", Set.of("missing")));
        rejects(() -> company.delegateRoles("missing", Set.of("lead")));
        rejects(() -> company.decide(new Request("maya", "assign_roles", Optional.empty(), Optional.empty(), SampleCompany.TODAY), Mode.STANDARD));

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
