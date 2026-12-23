package accessgraph.company;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import accessgraph.AuthorizationEngine.Kind;
import accessgraph.AuthorizationEngine.Mode;
import accessgraph.AuthorizationEngine.Outcome;
import accessgraph.Expression;
import accessgraph.Expression.*;
import accessgraph.company.Company.*;
import static accessgraph.Expression.Operator.*;

/** Fictional data and the default policies. */
public final class SampleCompany {
    private SampleCompany() {}

    static final LocalDate TODAY = LocalDate.of(2026, 12, 22);

    public static Company create() {
        var trained = Map.<String, Object>of("training_completed", true);
        return new Company(
            Map.of("engineering", new Department("Engineering", Optional.empty()),
                "software", new Department("Software Engineering", Optional.of("engineering")),
                "backend", new Department("Backend", Optional.of("software")),
                "hardware", new Department("Hardware", Optional.of("engineering")),
                "operations", new Department("Operations", Optional.empty()),
                "sales", new Department("Sales", Optional.empty())),
            Map.of("banana", "Banana", "hermes", "Hermes", "kiwi", "Kiwi"),
            Map.of("software-engineer", "Software Engineer", "manager", "Manager", "lead", "Lead", "contributor", "Contributor"),
            Map.of("training_completed", AttributeDefinition.of("Training completed", AttributeDefinition.Type.BOOLEAN)),
            Map.of("sally", new Employee("Sally", Set.of("engineering"), Set.of("banana", "hermes"), List.of(
                    new RoleAssignment("software-engineer", ScopeType.COMPANY, Optional.empty()),
                    new RoleAssignment("manager", ScopeType.DEPARTMENT, Optional.of("engineering")),
                    new RoleAssignment("lead", ScopeType.PROJECT, Optional.of("banana")),
                    new RoleAssignment("contributor", ScopeType.PROJECT, Optional.of("hermes"))), trained),
                "omar", new Employee("Omar", Set.of("backend"), Set.of("kiwi"), List.of(
                    new RoleAssignment("manager", ScopeType.DEPARTMENT, Optional.of("backend"))), trained),
                "hana", new Employee("Hana", Set.of("hardware"), Set.of(), List.of(), trained),
                "henry", new Employee("Henry", Set.of("sales"), Set.of("hermes"), List.of(), Map.of())),
            Map.of("handbook", new Resource("Employee Handbook", "manual", "public", OwnerType.DEPARTMENT, "operations", Set.of()),
                "manual", new Resource("Engineering Manual", "manual", "internal", OwnerType.DEPARTMENT, "engineering", Set.of()),
                "api", new Resource("API Design", "design", "internal", OwnerType.DEPARTMENT, "backend", Set.of()),
                "prototype", new Resource("Kiwi Prototype", "design", "restricted", OwnerType.DEPARTMENT, "backend", Set.of("kiwi")),
                "banana-plan", new Resource("Banana Plan", "plan", "internal", OwnerType.PROJECT, "banana", Set.of("banana")),
                "hermes-plan", new Resource("Hermes Plan", "plan", "internal", OwnerType.PROJECT, "hermes", Set.of("hermes"))),
            defaultRules());
    }

    public static List<Rule> defaultRules() {
        var sharesProject = new AnyItem(new Attribute("user.projects"),
                new Compare(new Item(), IN, new Attribute("resource.projects")));
        return List.of(
            new Rule("training", "Training completed", Kind.REQUIREMENT, true, new Not(sensitivity("public")),
                new Compare(new Attribute("user.custom.training_completed"), EQUAL, new Literal(true))),
            // Handles the exception to managers seeing everything below them.
            new Rule("restricted", "Restricted documents need project membership", Kind.REQUIREMENT, true,
                sensitivity("restricted"), sharesProject),

            new Rule("public-read", "Everyone reads public documents", Kind.GRANT, true, action("read"), sensitivity("public")),
            // Checks the owner itself. Comparing both full paths would match siblings through a shared parent.
            new Rule("department-read", "Department members read", Kind.GRANT, true, action("read"), new And(List.of(
                new Compare(new Attribute("resource.owner_type"), EQUAL, new Literal("department")),
                new Compare(new Attribute("resource.owner"), IN, new Attribute("user.departments"))))),
            new Rule("manager-access", "Department managers read and approve", Kind.GRANT, true, action("read", "approve"),
                role("manager", "department", IN, new Attribute("resource.owner_departments"))),
            new Rule("project-read", "Project members read", Kind.GRANT, true, action("read"), sharesProject),
            new Rule("lead-approve", "Project leads approve for their project", Kind.GRANT, true, action("approve"),
                role("lead", "project", EQUAL, new Attribute("request.project"))));
    }

    private static Expression sensitivity(String level) {
        return new Compare(new Attribute("resource.sensitivity"), EQUAL, new Literal(level));
    }

    private static Expression action(String... names) {
        return new Compare(new Attribute("request.action"), IN, new Literal(List.of(names)));
    }

    /** Checks the role, its scope type and its scope on one assignment at a time. */
    static Expression role(String id, String scopeType, Operator operator, Operand scope) {
        return new AnyItem(new Attribute("user.roles"), new And(List.of(
                new Compare(new ItemField("role"), EQUAL, new Literal(id)),
                new Compare(new ItemField("scope_type"), EQUAL, new Literal(scopeType)),
                new Compare(new ItemField("scope"), operator, scope))));
    }

    /** Prints decisions before and after Backend moves. The move is a preview and is not saved. */
    public static void print(Company before) {
        var after = before.moveDepartment("backend", Optional.of("operations"));
        var requests = List.of(
            request("sally", "approve", "api"), request("sally", "approve", "manual"),
            request("sally", "read", "prototype"), request("omar", "read", "prototype"),
            request("omar", "read", "manual"), request("hana", "read", "api"),
            request("henry", "read", "handbook"), request("henry", "read", "hermes-plan"),
            request("sally", "approve", "banana-plan", "banana"), request("sally", "approve", "hermes-plan", "hermes"));
        System.out.printf("%-34s %-8s %-8s %s%n", "Request", "Before", "After", "Reason after Backend moves to Operations");
        for (var request : requests) {
            var result = after.decide(request, Mode.EXPLAIN);
            var blocked = result.trace().stream().filter(c -> c.kind() == Kind.REQUIREMENT
                    && c.outcome() != Outcome.PASSED && c.outcome() != Outcome.NOT_APPLICABLE)
                    .map(c -> c.name() + " (" + c.outcome() + ")").toList();
            var granted = result.trace().stream().filter(c -> c.kind() == Kind.GRANT && c.outcome() == Outcome.PASSED)
                    .map(c -> c.name()).toList();
            System.out.printf("%-34s %-8s %-8s %s%n",
                    after.employees().get(request.employee()).name() + " " + request.action() + "s "
                            + after.resources().get(request.resource()).name(),
                    before.decide(request, Mode.EXPLAIN).decision(), result.decision(),
                    !blocked.isEmpty() ? "Blocked by: " + String.join(", ", blocked)
                            : granted.isEmpty() ? "No grant matches" : "Granted by: " + String.join(", ", granted));
        }
    }

    static Request request(String employee, String action, String resource) {
        return new Request(employee, action, resource, Optional.empty(), TODAY);
    }

    static Request request(String employee, String action, String resource, String project) {
        return new Request(employee, action, resource, Optional.of(project), TODAY);
    }
}
