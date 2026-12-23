package accessgraph.company;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import accessgraph.AuthorizationEngine.Kind;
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
        return new Company("Buziat Industries",
            Map.of("engineering", new Department("Engineering", Optional.empty()),
                "software", new Department("Software Engineering", Optional.of("engineering")),
                "backend", new Department("Backend", Optional.of("software")),
                "hardware", new Department("Hardware", Optional.of("engineering")),
                "operations", new Department("Operations", Optional.empty()),
                "sales", new Department("Sales", Optional.empty())),
            Map.of("banana", new Project("Banana", Optional.of("backend")),
                "kiwi", new Project("Kiwi", Optional.of("backend")),
                "hermes", new Project("Hermes", Optional.of("sales"))),
            Map.of("administrator", "Administrator", "hr", "Human Resources", "software-engineer", "Software Engineer",
                "hardware-engineer", "Hardware Engineer", "sales-representative", "Sales Representative",
                "manager", "Manager", "lead", "Lead", "contributor", "Contributor"),
            Map.of("training_completed", AttributeDefinition.of("Training completed", AttributeDefinition.Type.BOOLEAN)),
            // Bob's training record is missing. He can administer the company and still cannot read internal documents.
            Map.of("bob", new Employee("Bob", Set.of("operations"), Set.of(), List.of(
                    new RoleAssignment("administrator", ScopeType.COMPANY, Optional.empty())), Map.of()),
                "sally", new Employee("Sally", Set.of("engineering"), Set.of("banana", "hermes"), List.of(
                    new RoleAssignment("software-engineer", ScopeType.COMPANY, Optional.empty()),
                    new RoleAssignment("manager", ScopeType.DEPARTMENT, Optional.of("engineering")),
                    new RoleAssignment("manager", ScopeType.DEPARTMENT, Optional.of("software")),
                    new RoleAssignment("lead", ScopeType.PROJECT, Optional.of("banana")),
                    new RoleAssignment("contributor", ScopeType.PROJECT, Optional.of("hermes"))), trained),
                // No starting policy looks at Contributor or at the engineer and sales roles. They are only titles until one does.
                "omar", new Employee("Omar", Set.of("backend"), Set.of("kiwi"), List.of(
                    new RoleAssignment("manager", ScopeType.DEPARTMENT, Optional.of("backend")),
                    new RoleAssignment("lead", ScopeType.PROJECT, Optional.of("kiwi"))), trained),
                "hana", new Employee("Hana", Set.of("hardware"), Set.of(), List.of(
                    new RoleAssignment("hardware-engineer", ScopeType.COMPANY, Optional.empty())), trained),
                "henry", new Employee("Henry", Set.of("sales"), Set.of("hermes"), List.of(
                    new RoleAssignment("sales-representative", ScopeType.COMPANY, Optional.empty()),
                    new RoleAssignment("contributor", ScopeType.PROJECT, Optional.of("hermes"))), Map.of()),
                // Every department and project starts with someone in charge.
                "nora", new Employee("Nora", Set.of("operations"), Set.of(), List.of(
                    new RoleAssignment("manager", ScopeType.DEPARTMENT, Optional.of("operations"))), trained),
                "priya", new Employee("Priya", Set.of("hardware"), Set.of(), List.of(
                    new RoleAssignment("manager", ScopeType.DEPARTMENT, Optional.of("hardware"))), trained),
                "victor", new Employee("Victor", Set.of("sales"), Set.of("hermes"), List.of(
                    new RoleAssignment("manager", ScopeType.DEPARTMENT, Optional.of("sales")),
                    new RoleAssignment("lead", ScopeType.PROJECT, Optional.of("hermes"))), trained),
                // Maya can change roles and people without being allowed to inspect everyone's access.
                "maya", new Employee("Maya", Set.of("operations"), Set.of(), List.of(
                    new RoleAssignment("hr", ScopeType.COMPANY, Optional.empty())), trained)),
            Map.of("handbook", new Resource("Employee Handbook", "manual", "public", OwnerType.DEPARTMENT, "operations", Set.of()),
                "manual", new Resource("Engineering Manual", "manual", "internal", OwnerType.DEPARTMENT, "engineering", Set.of()),
                "api", new Resource("API Design", "design", "internal", OwnerType.DEPARTMENT, "backend", Set.of()),
                "prototype", new Resource("Kiwi Prototype", "design", "restricted", OwnerType.DEPARTMENT, "backend", Set.of("kiwi")),
                "banana-plan", new Resource("Banana Plan", "plan", "internal", OwnerType.PROJECT, "banana", Set.of("banana")),
                "hermes-plan", new Resource("Hermes Plan", "plan", "internal", OwnerType.PROJECT, "hermes", Set.of("hermes")),
                "hermes-budget", new Resource("Hermes Budget", "budget", "internal", OwnerType.PROJECT, "hermes", Set.of("hermes")),
                "forecast", new Resource("Sales Forecast", "report", "internal", OwnerType.DEPARTMENT, "sales", Set.of())),
            defaultRules());
    }

    public static List<Rule> defaultRules() {
        var sharesProject = new AnyItem(new Attribute("user.projects"),
                new Compare(new Item(), IN, new Attribute("resource.projects")));
        // Requirements limit using a document, not seeing it. Someone who lacks training sees what it would unlock.
        var isUse = new Not(action(Company.DISCOVER));
        var humanResources = new AnyItem(new Attribute("user.roles"), new And(List.of(
                new Compare(new ItemField("role"), EQUAL, new Literal("hr")),
                new Compare(new ItemField("scope_type"), EQUAL, new Literal("company")))));
        return List.of(
            new Rule("training", "Training completed", Kind.REQUIREMENT, true, new And(List.of(isUse, new Not(sensitivity("public")))),
                new Compare(new Attribute("user.custom.training_completed"), EQUAL, new Literal(true))),
            // Handles the exception to managers seeing everything below them.
            new Rule("restricted", "Restricted documents need project membership", Kind.REQUIREMENT, true,
                new And(List.of(isUse, sensitivity("restricted"))), sharesProject),
            new Rule("budget", "Only project leads use budgets", Kind.REQUIREMENT, true,
                new And(List.of(isUse, new Compare(new Attribute("resource.type"), EQUAL, new Literal("budget")))),
                role("lead", "project", IN, new Attribute("resource.projects"))),

            // Step 15. Everything else stays hidden. Hide or reveal one document with a policy that names resource.id.
            new Rule("project-discover", "Project members see its documents", Kind.GRANT, true, action(Company.DISCOVER), sharesProject),
            new Rule("department-discover", "Department members see its documents", Kind.GRANT, true, action(Company.DISCOVER),
                new AnyItem(new Attribute("user.departments"), new Compare(new Item(), IN, new Attribute("resource.departments")))),
            new Rule("manager-discover", "Managers see documents in departments below them", Kind.GRANT, true, action(Company.DISCOVER),
                role("manager", "department", IN, new Attribute("resource.department_paths"))),

            new Rule("public-read", "Everyone reads public documents", Kind.GRANT, true, action("read"), sensitivity("public")),
            // Checks the owner itself. Comparing both full paths would match siblings through a shared parent.
            new Rule("department-read", "Department members read", Kind.GRANT, true, action("read"), new And(List.of(
                new Compare(new Attribute("resource.owner_type"), EQUAL, new Literal("department")),
                new Compare(new Attribute("resource.owner"), IN, new Attribute("user.departments"))))),
            new Rule("manager-access", "Department managers read and approve", Kind.GRANT, true, action("read", "approve"),
                role("manager", "department", IN, new Attribute("resource.owner_departments"))),
            new Rule("project-read", "Project members read", Kind.GRANT, true, action("read"), sharesProject),
            new Rule("lead-approve", "Project leads approve for their project", Kind.GRANT, true, action("approve"),
                role("lead", "project", EQUAL, new Attribute("request.project"))),
            new Rule("hr-people", "Human Resources manages people", Kind.GRANT, true, action("edit_people"), humanResources),
            // Step 21. Whoever has this right can use it for everyone, including themselves.
            new Rule("hr-attributes", "Human Resources records training", Kind.GRANT, true, new And(List.of(action(Company.EDIT_ATTRIBUTES),
                new Compare(new Attribute("request.fact"), EQUAL, new Literal("training_completed")))), humanResources),
            // Step 26. Every other fact starts with administrators, who choose who else records it.
            new Rule("fact-recorders", "People record the facts they were chosen for", Kind.GRANT, true, action(Company.EDIT_ATTRIBUTES),
                new Compare(new Attribute("user.id"), IN, new Attribute("request.recorders"))),
            // Steps 18 and 20. Nobody but administrators starts with this right. Whoever has it can pass it on.
            new Rule("role-givers", "People give out the roles they were trusted with", Kind.GRANT, true, action(Company.ASSIGN_ROLES),
                new Compare(new Attribute("user.id"), IN, new Attribute("request.role_givers"))),
            new Rule("in-charge", "The nearest manager or lead approves", Kind.GRANT, true,
                action(Company.APPROVE_MEMBERS, Company.APPROVE_ROLES, Company.APPROVE_ACCESS),
                new Compare(new Attribute("user.id"), IN, new Attribute("request.in_charge"))),
            new Rule("step-in", "Someone higher up can step in", Kind.GRANT, true,
                action(Company.APPROVE_MEMBERS, Company.APPROVE_ROLES, Company.APPROVE_ACCESS),
                new Compare(new Attribute("user.id"), IN, new Attribute("request.higher_up"))),
            // Step 25. Off at first, so only administrators let anyone past a required rule. It helps only where they are in charge.
            new Rule("managers-bypass", "Department managers can let exceptions past required rules", Kind.GRANT, false, action(Company.BYPASS_RULES),
                new AnyItem(new Attribute("user.roles"), new And(List.of(
                    new Compare(new ItemField("role"), EQUAL, new Literal("manager")),
                    new Compare(new ItemField("scope_type"), EQUAL, new Literal("department")))))));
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

    static Request request(String employee, String action, String resource) {
        return new Request(employee, action, Optional.of(resource), Optional.empty(), TODAY);
    }

    static Request request(String employee, String action, String resource, String project) {
        return new Request(employee, action, Optional.of(resource), Optional.of(project), TODAY);
    }
}
