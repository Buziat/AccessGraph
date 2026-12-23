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
import accessgraph.Expression.And;
import accessgraph.Expression.AnyItem;
import accessgraph.Expression.Attribute;
import accessgraph.Expression.Compare;
import accessgraph.Expression.HasItems;
import accessgraph.Expression.ItemField;
import accessgraph.Expression.Literal;
import accessgraph.company.AttributeDefinition.Type;
import accessgraph.company.Company.*;
import static accessgraph.AuthorizationEngine.Decision.*;
import static accessgraph.Expression.Operator.EQUAL;
import static accessgraph.company.SampleCompany.request;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CompanyTest {
    private final Company company = SampleCompany.create();

    private static void rejects(Executable action) { assertThrows(IllegalArgumentException.class, action); }

    private static void check(Decision expected, Company company, Request request) {
        for (var mode : Mode.values()) assertEquals(expected, company.decide(request, mode).decision());
    }

    private static Company with(Company base, String id, Employee employee) {
        var employees = new HashMap<>(base.employees());
        employees.put(id, employee);
        return new Company(base.name(), base.departments(), base.projects(), base.roles(), base.attributes(), employees,
                base.resources(), base.rules());
    }

    /** Everyone has a title where they work, and a title alone gives nobody anything. */
    private static Company move(Company company, String id, Optional<String> parent) {
        var department = company.departments().get(id);
        return company.savePlace(new Place(ScopeType.DEPARTMENT, id), department == null ? "New" : department.name(), parent);
    }

    @Test
    void titlesChangeNobodysAccess() {
        var titles = Set.of("software-engineer", "hardware-engineer", "sales-representative", "contributor");
        var untitled = company;
        for (var entry : company.employees().entrySet()) {
            var person = entry.getValue();
            assertTrue(!person.roles().isEmpty(), person.name());
            for (var project : person.projects())
                assertTrue(person.roles().stream().anyMatch(r -> r.scope().equals(Optional.of(project))), person.name() + " " + project);
            untitled = with(untitled, entry.getKey(), new Employee(person.name(), person.departments(), person.projects(),
                    person.roles().stream().filter(r -> !titles.contains(r.role())).toList(), person.custom()));
        }
        assertEquals(List.of(), untitled.employees().get("henry").roles());
        for (var person : company.employees().keySet()) {
            for (var action : Company.ADMINISTRATIVE_ACTIONS)
                assertEquals(untitled.mayAdminister(person, action, SampleCompany.TODAY), company.mayAdminister(person, action, SampleCompany.TODAY));
            for (var document : company.resources().entrySet()) for (var action : Company.DOCUMENT_ACTIONS) {
                var projects = new HashSet<Optional<String>>(Set.of(Optional.empty()));
                document.getValue().projects().forEach(p -> projects.add(Optional.of(p)));
                for (var project : projects) {
                    var request = new Request(person, action, Optional.of(document.getKey()), project, SampleCompany.TODAY);
                    check(untitled.decide(request, Mode.STANDARD).decision(), company, request);
                }
            }
        }
    }

    /** Step 11. A department role covers every department below it. */
    @Test
    void authorityReachesDown() {
        check(PERMIT, company, request("sally", "approve", "api"));
        check(PERMIT, company, request("omar", "approve", "api"));
        // It never reaches up. Omar manages Backend, not Engineering.
        check(DENY, company, request("omar", "approve", "manual"));

        var moved = move(company, "backend", Optional.of("operations"));
        check(DENY, moved, request("sally", "approve", "api"));
        check(PERMIT, moved, request("sally", "approve", "manual"));
        check(PERMIT, moved, request("omar", "approve", "api"));
        // The earlier snapshot still gives the earlier answer.
        check(PERMIT, company, request("sally", "approve", "api"));

        // A policy that needs less reach can compare the scope with the owner itself.
        var exact = new Company(company.name(), company.departments(), company.projects(), company.roles(), company.attributes(),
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
        var moved = move(company, "backend", Optional.of("operations"));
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
        var example = with(new Company(company.name(), company.departments(), company.projects(), company.roles(), company.attributes(),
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
        assertEquals("locked", visibility(move(example, "hardware", Optional.of("backend")), "hana", "kiwi-plan"));
        // Whoever can use a document can see it, even when no policy mentions discovering.
        var withoutDiscover = new Company(example.name(), example.departments(), example.projects(), example.roles(), example.attributes(),
                example.employees(), resources, example.rules().stream().filter(r -> !r.id().endsWith("discover")).toList());
        assertEquals("open", visibility(withoutDiscover, "sally", "api"));
        assertEquals("hidden", visibility(withoutDiscover, "sally", "kiwi-plan"));
    }

    private static String visibility(Company company, String employee, String resource) {
        if (!company.canSee(employee, resource, SampleCompany.TODAY)) return "hidden";
        return company.allowed(employee, "read", resource, SampleCompany.TODAY).isPresent() ? "open" : "locked";
    }

    static Company except(Company company, String employee, String document) {
        var reading = new Reading(employee, document);
        return company.requestReading(employee, document, SampleCompany.TODAY).approve(employee, reading, SampleCompany.TODAY);
    }

    /** Step 25. Each exception opens exactly one document for one person, and changes no other decision. */
    @Test
    void anExceptionCoversOnePersonAndOneDocument() {
        int exceptions = 0;
        for (var employee : company.employees().keySet()) for (var document : company.resources().keySet()) {
            if (company.allowed(employee, "read", document, SampleCompany.TODAY).isPresent()) {
                rejects(() -> company.requestReading(employee, document, SampleCompany.TODAY));
                continue;
            }
            var changed = except(company, employee, document);
            exceptions++;
            for (var other : company.employees().keySet()) for (var id : company.resources().keySet()) for (var action : Company.DOCUMENT_ACTIONS) {
                var request = request(other, action, id);
                boolean opened = other.equals(employee) && id.equals(document) && action.equals("read");
                check(opened ? PERMIT : company.decide(request, Mode.STANDARD).decision(), changed, request);
            }
            assertEquals(company, changed.endException(employee, document));
        }
        assertEquals(true, exceptions > 20);
    }

    @Test
    void anExceptionBypassesOnlyWhatWasApproved() {
        var read = request("sally", "read", "hermes-budget");
        var changed = except(company, "sally", "hermes-budget");
        assertEquals(Map.of("hermes-budget", Set.of("budget")), changed.employees().get("sally").exceptions());
        check(PERMIT, changed, read);
        // It stays when she leaves the project, and stops helping when she loses her training, which nobody waived.
        var sally = changed.employees().get("sally");
        check(PERMIT, with(changed, "sally", new Employee("Sally", Set.of(), Set.of(), List.of(), sally.custom(), Set.of(), Set.of(), sally.exceptions())), read);
        check(DENY, with(changed, "sally", new Employee("Sally", Set.of(), Set.of(), List.of(), Map.of(), Set.of(), Set.of(), sally.exceptions())), read);

        // A later rule still counts, until someone approves that too.
        var budget = company.rules().stream().filter(r -> r.id().equals("budget")).findFirst().orElseThrow();
        var stricter = changed.savePolicy(new Rule("later", "Later", Kind.REQUIREMENT, true, budget.applies(), budget.condition()));
        check(DENY, stricter, read);
        var again = except(stricter, "sally", "hermes-budget");
        assertEquals(Set.of("budget", "later"), again.employees().get("sally").exceptions().get("hermes-budget"));
        check(PERMIT, again, read);

        // Renaming a rule or switching it off and on changes nothing. New logic was never approved.
        check(PERMIT, changed.savePolicy(new Rule("budget", "Renamed", budget.kind(), false, budget.applies(), budget.condition()))
                .savePolicy(new Rule("budget", "Renamed", budget.kind(), true, budget.applies(), budget.condition())), read);
        check(DENY, changed.savePolicy(new Rule("budget", budget.name(), budget.kind(), true, budget.condition(), budget.condition()))
                .savePolicy(budget), read);

        var asked = company.requestReading("sally", "hermes-budget", SampleCompany.TODAY);
        assertEquals(Set.of(), asked.removeDocument("hermes-budget").pending());
        assertEquals(Map.of(), changed.removeDocument("hermes-budget").employees().get("sally").exceptions());
    }

    /** The people in charge of whatever owns the document answer, unless that takes a right they lack. */
    @Test
    void whoAnswersForADocument() {
        assertEquals(List.of("omar"), company.approvers(new Reading("hana", "api"), SampleCompany.TODAY));
        assertEquals(List.of("sally"), company.approvers(new Reading("hana", "banana-plan"), SampleCompany.TODAY));
        assertEquals(List.of("sally"), company.approvers(new Reading("omar", "api"), SampleCompany.TODAY));
        assertEquals(List.of(), company.approvers(new Reading("sally", "hermes-budget"), SampleCompany.TODAY));
        // Kiwi Prototype needs project membership, so only an administrator can let Sally read it.
        assertEquals(List.of(), company.approvers(new Reading("sally", "prototype"), SampleCompany.TODAY));
        // No policy gives anyone else this right at first, and one can.
        var trusting = company.savePolicy(new Rule("bypass", "Department managers approve requests that break a required rule", Kind.GRANT, true,
                new Compare(new Attribute("request.action"), EQUAL, new Literal(Company.BYPASS_RULES)),
                new AnyItem(new Attribute("user.roles"), new And(List.of(new Compare(new ItemField("role"), EQUAL, new Literal("manager")),
                        new Compare(new ItemField("scope_type"), EQUAL, new Literal("department")))))));
        assertEquals(List.of("omar"), trusting.approvers(new Reading("sally", "prototype"), SampleCompany.TODAY));
        assertEquals(false, trusting.mayApprove("sally", new Reading("sally", "prototype"), SampleCompany.TODAY));
        // The right counts only where they are in charge.
        assertEquals(false, trusting.mayApprove("omar", new Reading("hana", "forecast"), SampleCompany.TODAY));

        // A person's own document is theirs to share, then their managers'.
        var owned = company.saveDocument("notes", new Resource("Notes", "plan", "internal", OwnerType.EMPLOYEE, "hana", Set.of()));
        for (var id : List.of("maya", "omar")) assertEquals(false, owned.canSee(id, "notes", SampleCompany.TODAY));
        assertEquals(List.of(List.of("hana"), List.of("priya"), List.of("sally")), owned.inCharge(new Reading("maya", "notes")));
        assertEquals(List.of(List.of("priya"), List.of("sally")), owned.inCharge(new Reading("hana", "notes")));
    }

    @Test
    void invalidData() {
        rejects(() -> new Company(company.name(), company.departments(), Map.of("x", new Project("X", Optional.of("missing"))), company.roles(),
                company.attributes(), Map.of(), Map.of(), company.rules()));
        rejects(() -> move(company, "engineering", Optional.of("backend")));
        rejects(() -> move(company, "backend", Optional.of("backend")));
        rejects(() -> move(company, "backend", Optional.of("missing")));
        rejects(() -> company.decide(request("missing", "read", "api"), Mode.STANDARD));
        rejects(() -> company.decide(request("sally", "read", "missing"), Mode.STANDARD));
        rejects(() -> with(company, "new", new Employee("New", Set.of("missing"), Set.of(), List.of(), Map.of())));
        rejects(() -> new RoleAssignment("manager", ScopeType.DEPARTMENT, Optional.empty()));
        rejects(() -> new RoleAssignment("manager", ScopeType.COMPANY, Optional.of("backend")));

        rejects(() -> company.setGiving("maya", Set.of("administrator")));
        rejects(() -> company.setGiving("maya", Set.of("missing")));
        rejects(() -> company.setGiving("missing", Set.of("lead")));
        rejects(() -> company.decide(new Request("maya", "assign_roles", Optional.empty(), Optional.empty(), SampleCompany.TODAY), Mode.STANDARD));

        // Custom values must match a definition.
        rejects(() -> with(company, "new", new Employee("New", Set.of(), Set.of(), List.of(), Map.of("undefined", 1))));
        rejects(() -> with(company, "new", new Employee("New", Set.of(), Set.of(), List.of(), Map.of("training_completed", "yes"))));
        rejects(() -> AttributeDefinition.of("Certifications", Type.LIST));
        rejects(() -> AttributeDefinition.of("Level", Type.ENUMERATION));

        // A custom attribute cannot pose as a real department membership.
        var attributes = new HashMap<>(company.attributes());
        attributes.put("departments", new AttributeDefinition("Departments", Type.LIST, Optional.of(Type.STRING), List.of()));
        var impostor = with(new Company(company.name(), company.departments(), company.projects(), company.roles(), attributes,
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
                var generated = new Company("Generated", departments, Map.of(), company.roles(), company.attributes(),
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
