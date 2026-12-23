package accessgraph.company;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import accessgraph.AuthorizationEngine.Decision;
import accessgraph.AuthorizationEngine.Kind;
import accessgraph.AuthorizationEngine.Mode;
import accessgraph.AuthorizationEngine.Outcome;
import accessgraph.Expression;
import accessgraph.Expression.*;
import accessgraph.company.AccessMap.Route;
import accessgraph.company.Company.*;
import static accessgraph.Expression.Operator.EQUAL;
import static accessgraph.Expression.Operator.IN;
import static accessgraph.company.SampleCompany.TODAY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AccessMapTest {
    private final Company company = SampleCompany.create();

    private static AccessMap map(Company company, String employee) { return AccessMap.of(company, employee, "bob", TODAY); }

    private static List<Route> routes(Company company, String employee, String document) {
        return map(company, employee).documents().stream().filter(d -> d.id().equals(document)).findFirst().orElseThrow().routes();
    }

    private static Set<String> lines(Company company, String employee, String document) {
        return routes(company, employee, document).stream().filter(r -> !r.action().equals(Company.DISCOVER))
                .map(r -> r.action() + (r.allowed() ? " " : " refused ") + r.via() + (r.with().isEmpty() ? "" : " with " + String.join(", ", r.with()))
                        + " / " + r.relation()).collect(Collectors.toSet());
    }

    private static Company with(Company company, Rule... rules) {
        for (var rule : rules) company = company.savePolicy(rule);
        return company;
    }

    private static Rule grant(Expression condition) {
        return new Rule("extra", "Extra", Kind.GRANT, true, new Compare(new Attribute("resource.id"), EQUAL, new Literal("handbook")), condition);
    }

    private static Compare member(String list, String id) { return new Compare(new Literal(id), IN, new Attribute(list)); }

    @Test
    void sallyInTheSampleCompany() {
        assertEquals(Set.of("read null / null"), lines(company, "sally", "handbook"));
        assertEquals(Set.of("read department:engineering / Engineering owns it.", "read role:manager:department:engineering / Engineering owns it.",
                "approve role:manager:department:engineering / Engineering owns it."), lines(company, "sally", "manual"));
        assertEquals(Set.of("read role:manager:department:engineering / Backend, which owns it, is part of Engineering.",
                "approve role:manager:department:engineering / Backend, which owns it, is part of Engineering.",
                "read role:manager:department:software / Backend, which owns it, is part of Software Engineering.",
                "approve role:manager:department:software / Backend, which owns it, is part of Software Engineering."), lines(company, "sally", "api"));
        assertEquals(Set.of("read project:banana / Banana owns it.", "approve role:lead:project:banana / Banana owns it."), lines(company, "sally", "banana-plan"));
        assertEquals(Set.of("read refused project:hermes / Hermes owns it."), lines(company, "sally", "hermes-budget"));
        var rules = routes(company, "sally", "hermes-budget").stream().filter(r -> r.action().equals("read")).findFirst().orElseThrow().rules();
        assertEquals(List.of("Only project leads use budgets"), rules.stream().map(c -> c.name()).toList());
        assertEquals("Backend is part of Engineering, which owns it.", routes(company, "omar", "manual").getFirst().relation());

        var map = map(company, "sally");
        // Everything she holds is there, including the roles that open nothing.
        assertEquals(8, map.connections().size());
        assertEquals(1, map.hidden());
        assertEquals(null, AccessMap.of(company, "sally", "sally", TODAY).hidden());
        assertEquals(map.documents(), AccessMap.of(company, "sally", "sally", TODAY).documents());
    }

    @Test
    void exceptionsHaveALineOfTheirOwn() {
        var reading = new Reading("sally", "hermes-budget");
        var changed = company.requestReading("sally", "hermes-budget", TODAY).approve("sally", reading, TODAY);
        assertEquals(Set.of("read exception / null", "read project:hermes / Hermes owns it."), lines(changed, "sally", "hermes-budget"));
        for (var route : routes(changed, "sally", "hermes-budget")) if (route.action().equals("read"))
            assertEquals(List.of(Outcome.WAIVED), route.rules().stream().map(c -> c.outcome()).toList());
        assertEquals("exception", map(changed, "sally").connections().getLast().id());
    }

    /** The same policy can be refused on behalf of one project and allowed for another. The line shows that it gives access. */
    @Test
    void oneProjectIsEnough() {
        var shared = company.saveDocument("shared", new Resource("Shared", "plan", "internal", OwnerType.DEPARTMENT, "engineering", Set.of("banana", "hermes", "kiwi")));
        var changed = with(shared, new Rule("hermes-only", "Approve for Hermes", Kind.REQUIREMENT, true,
                new Compare(new Attribute("request.action"), EQUAL, new Literal("approve")), new Compare(new Attribute("request.project"), EQUAL, new Literal("hermes"))));
        var approve = routes(changed, "sally", "shared").stream().filter(r -> r.action().equals("approve")).toList();
        assertEquals(Map.of("role:manager:department:engineering", true, "role:lead:project:banana", false),
                approve.stream().collect(Collectors.toMap(Route::via, Route::allowed)));
        assertEquals(List.of(), approve.stream().filter(Route::allowed).findFirst().orElseThrow().rules());
    }

    /** A policy can need two connections together, or be happy with either of two. */
    @Test
    void combinations() {
        var hermes = member("user.projects", "hermes");
        var banana = member("user.projects", "banana");
        var engineering = member("user.departments", "engineering");
        assertEquals(Map.of("project:hermes", List.of("Banana"), "project:banana", List.of("Hermes")), extra(new And(List.of(hermes, banana))));
        assertEquals(Map.of("project:hermes", List.of(), "project:banana", List.of()), extra(new Or(List.of(hermes, banana))));
        // Hermes is needed either way. Engineering and Banana can replace each other.
        var mixed = extra(new And(List.of(hermes, new Or(List.of(banana, engineering)))));
        assertEquals(Set.of("project:hermes", "project:banana", "department:engineering"), mixed.keySet());
        assertEquals(List.of("Hermes"), mixed.get("project:banana"));
        // What is recorded about someone, or what they are not in, is no connection.
        assertEquals(Map.of("null", List.of()), extra(new Compare(new Attribute("user.custom.training_completed"), EQUAL, new Literal(true))));
        assertEquals(Map.of("null", List.of()), extra(new Not(member("user.departments", "sales"))));
    }

    private Map<String, List<String>> extra(Expression condition) {
        return routes(with(company, grant(condition)), "sally", "handbook").stream().filter(r -> r.policy().equals("Extra") && r.action().equals("read"))
                .collect(Collectors.toMap(r -> String.valueOf(r.via()), Route::with));
    }

    /** Compares every line in random companies with the engine's own explanation. Losing the connections has to lose the access. */
    @Test
    void theMapAgreesWithTheEngine() {
        var random = new Random(27);
        int lines = 0, refused = 0, stopped = 0, kept = 0;
        for (int round = 0; round < 60; round++) {
            var company = shuffled(random);
            for (var employee : company.employees().keySet()) {
                var map = map(company, employee);
                assertEquals(company.resources().keySet().stream().filter(id -> company.canSee(employee, id, TODAY)).collect(Collectors.toSet()),
                        map.documents().stream().map(AccessMap.Document::id).collect(Collectors.toSet()));
                for (var document : map.documents()) for (var action : List.of(Company.DISCOVER, "read", "approve")) {
                    var routes = document.routes().stream().filter(r -> r.action().equals(action)).toList();
                    var passing = new HashSet<String>();
                    boolean permitted = false;
                    for (var project : projects(company.resources().get(document.id()))) {
                        var result = company.decide(new Request(employee, action, Optional.of(document.id()), project, TODAY), Mode.EXPLAIN);
                        permitted |= result.decision() == Decision.PERMIT;
                        result.trace().stream().filter(c -> c.kind() == Kind.GRANT && c.outcome() == Outcome.PASSED).forEach(c -> passing.add(c.name()));
                    }
                    assertEquals(passing, routes.stream().map(Route::policy).collect(Collectors.toSet()));
                    assertEquals(permitted, routes.stream().anyMatch(Route::allowed));
                    for (var route : routes) assertEquals(route.allowed(), route.rules().stream().allMatch(c -> c.outcome() == Outcome.WAIVED));
                    lines += routes.size();
                    if (!routes.isEmpty() && !permitted) refused++;

                    if (routes.stream().anyMatch(r -> r.via() == null) || !permitted) continue;
                    var person = company.employees().get(employee);
                    var lost = routes.stream().map(Route::via).collect(Collectors.toSet());
                    var without = company.savePerson(employee, new Employee(person.name(), keep(person.departments(), "department:", lost),
                            keep(person.projects(), "project:", lost), person.roles().stream().filter(r -> !lost.contains("role:" + r.role() + ":"
                            + r.type().name().toLowerCase() + r.scope().map(id -> ":" + id).orElse(""))).toList(), person.custom()));
                    if (company.isAdministrator(employee)) {
                        // Only that one role leads anywhere. Without it, the policies decide again, and may still allow this.
                        assertEquals(Set.of("role:administrator:company"), lost);
                        assertTrue(!without.isAdministrator(employee));
                        if (without.allowed(employee, action, document.id(), TODAY).isEmpty()) stopped++; else kept++;
                        continue;
                    }
                    assertTrue(without.allowed(employee, action, document.id(), TODAY).isEmpty(), () -> employee + " " + action + " " + document.id());
                }
            }
        }
        assertTrue(lines > 5000 && refused > 200, lines + " " + refused);
        assertTrue(stopped > 100 && kept > 100, stopped + " " + kept);
    }

    private static List<Optional<String>> projects(Resource document) {
        var all = new ArrayList<>(List.of(Optional.<String>empty()));
        document.projects().forEach(id -> all.add(Optional.of(id)));
        return all;
    }

    private static Set<String> keep(Set<String> ids, String prefix, Set<String> lost) {
        return ids.stream().filter(id -> !lost.contains(prefix + id)).collect(Collectors.toSet());
    }

    private Company shuffled(Random random) {
        var departments = List.copyOf(new TreeSet<>(company.departments().keySet()));
        var projects = List.copyOf(new TreeSet<>(company.projects().keySet()));
        var employees = new HashMap<String, Employee>();
        for (var id : new TreeSet<>(company.employees().keySet())) {
            var roles = new HashSet<RoleAssignment>();
            for (int i = random.nextInt(4); i > 0; i--) roles.add(random.nextBoolean()
                    ? new RoleAssignment("manager", ScopeType.DEPARTMENT, Optional.of(pick(departments, random)))
                    : new RoleAssignment("lead", ScopeType.PROJECT, Optional.of(pick(projects, random))));
            if (id.equals("bob")) roles.add(new RoleAssignment("administrator", ScopeType.COMPANY, Optional.empty()));
            employees.put(id, new Employee(company.employees().get(id).name(), some(departments, random), some(projects, random), List.copyOf(roles),
                    random.nextInt(4) == 0 ? Map.of() : Map.of("training_completed", true)));
        }
        var resources = new HashMap<String, Resource>();
        for (var id : new TreeSet<>(company.resources().keySet())) {
            var used = some(projects, random);
            boolean byProject = !used.isEmpty() && random.nextBoolean();
            resources.put(id, new Resource(company.resources().get(id).name(), pick(Company.DOCUMENT_TYPES, random), pick(Company.SENSITIVITIES, random),
                    byProject ? OwnerType.PROJECT : OwnerType.DEPARTMENT, byProject ? used.iterator().next() : pick(departments, random), used));
        }
        return new Company(company.name(), company.departments(), company.projects(), company.roles(), company.attributes(), employees, resources, company.rules());
    }

    private static <T> T pick(List<T> from, Random random) { return from.get(random.nextInt(from.size())); }

    private static Set<String> some(List<String> from, Random random) {
        return from.stream().filter(id -> random.nextInt(3) == 0).collect(Collectors.toSet());
    }
}
