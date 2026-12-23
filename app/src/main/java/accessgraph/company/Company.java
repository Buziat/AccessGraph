package accessgraph.company;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import accessgraph.AuthorizationEngine;
import accessgraph.AuthorizationEngine.Kind;
import accessgraph.AuthorizationEngine.Mode;
import accessgraph.AuthorizationEngine.Policy;
import accessgraph.AuthorizationEngine.Result;
import accessgraph.Expression;
import accessgraph.Facts;

/**
 * One consistent snapshot of a fictional company. Turns a request into the facts that policies use.
 * Changes produce a new snapshot, so an earlier decision can always be replayed.
 */
public record Company(Map<String, Department> departments, Map<String, String> projects, Map<String, String> roles,
                      Map<String, AttributeDefinition> attributes, Map<String, Employee> employees,
                      Map<String, Resource> resources, List<Rule> rules) {

    public enum ScopeType { COMPANY, DEPARTMENT, PROJECT }
    public enum OwnerType { EMPLOYEE, DEPARTMENT, PROJECT }

    /** The parent is empty for a top-level department. */
    public record Department(String name, Optional<String> parent) {}

    /** Holds the role's id, so renaming a role cannot break a policy. Only a company-wide role has no scope. */
    public record RoleAssignment(String role, ScopeType type, Optional<String> scope) {
        public RoleAssignment {
            if (scope.isPresent() == (type == ScopeType.COMPANY))
                throw new IllegalArgumentException("Only department and project roles have a scope");
        }

        Map<String, Object> fields() {
            var fields = new HashMap<String, Object>(Map.of("role", role, "scope_type", type.name().toLowerCase()));
            scope.ifPresent(id -> fields.put("scope", id));
            return fields;
        }
    }

    /** Lists direct memberships only. Custom attributes are the ones administrators define. */
    public record Employee(String name, Set<String> departments, Set<String> projects,
                           List<RoleAssignment> roles, Map<String, Object> custom) {
        public Employee {
            departments = Set.copyOf(departments);
            projects = Set.copyOf(projects);
            roles = List.copyOf(roles);
            custom = new Facts(custom).values();
        }
    }

    public record Resource(String name, String type, String sensitivity, OwnerType ownerType, String owner,
                           Set<String> projects) {}

    /** A disabled rule has no effect on decisions. It is still checked, so it is safe to enable later. */
    public record Rule(String id, String name, Kind kind, boolean enabled, Expression applies, Expression condition) {}

    /** The project is present when someone acts on behalf of one project, such as approving for Banana. */
    public record Request(String employee, String action, String resource, Optional<String> project, LocalDate date) {}

    public Company {
        departments = Map.copyOf(departments);
        projects = Map.copyOf(projects);
        roles = Map.copyOf(roles);
        attributes = Map.copyOf(attributes);
        employees = Map.copyOf(employees);
        resources = Map.copyOf(resources);
        rules = List.copyOf(rules);

        for (var id : departments.keySet()) path(departments, id);
        for (var employee : employees.values()) {
            for (var id : employee.departments()) find(departments, id);
            for (var id : employee.projects()) find(projects, id);
            for (var role : employee.roles()) {
                find(roles, role.role());
                if (role.type() == ScopeType.DEPARTMENT) find(departments, role.scope().orElseThrow());
                if (role.type() == ScopeType.PROJECT) find(projects, role.scope().orElseThrow());
            }
            for (var entry : employee.custom().entrySet()) {
                var definition = find(attributes, entry.getKey());
                if (!definition.accepts(entry.getValue()))
                    throw new IllegalArgumentException(definition.label() + " does not accept " + entry.getValue());
            }
        }
        for (var resource : resources.values()) {
            switch (resource.ownerType()) {
                case EMPLOYEE -> find(employees, resource.owner());
                case DEPARTMENT -> find(departments, resource.owner());
                case PROJECT -> find(projects, resource.owner());
            }
            for (var id : resource.projects()) find(projects, id);
        }
        for (var rule : rules) PolicyCheck.check(rule, attributes);
    }

    public Result decide(Request request, Mode mode) {
        var policies = rules.stream().filter(Rule::enabled).map(r -> new Policy<Facts>(
                r.name(), r.kind(), r.applies()::evaluate, r.condition()::evaluate)).toList();
        return AuthorizationEngine.evaluate(facts(request), policies, mode);
    }

    public Facts facts(Request request) {
        var employee = find(employees, request.employee());
        var resource = find(resources, request.resource());
        var facts = new HashMap<String, Object>();

        // Membership reaches up. Someone in Backend also belongs to Engineering.
        var memberships = new LinkedHashSet<String>();
        for (var id : employee.departments()) memberships.addAll(path(departments, id));
        facts.put("user.id", request.employee());
        facts.put("user.departments", List.copyOf(memberships));
        facts.put("user.projects", List.copyOf(employee.projects()));
        facts.put("user.roles", employee.roles().stream().map(RoleAssignment::fields).toList());
        // The separate prefix stops a custom attribute from replacing a fact such as user.departments.
        employee.custom().forEach((key, value) -> facts.put(PolicyCheck.CUSTOM + key, value));

        facts.put("resource.type", resource.type());
        facts.put("resource.sensitivity", resource.sensitivity());
        facts.put("resource.owner_type", resource.ownerType().name().toLowerCase());
        facts.put("resource.owner", resource.owner());
        // Authority reaches down. A role over any department in this list covers the resource.
        facts.put("resource.owner_departments", resource.ownerType() == OwnerType.DEPARTMENT
                ? path(departments, resource.owner()) : List.of());
        facts.put("resource.projects", List.copyOf(resource.projects()));

        facts.put("request.action", request.action());
        facts.put("request.date", request.date());
        request.project().ifPresent(project -> {
            // Without this check, a Banana lead could approve a Hermes document by claiming to act for Banana.
            if (!resource.projects().contains(project))
                throw new IllegalArgumentException(resource.name() + " is not part of project " + project);
            facts.put("request.project", project);
        });
        return new Facts(facts);
    }

    /** Returns a new snapshot with one department under a different parent, or top level when empty. */
    public Company moveDepartment(String id, Optional<String> parent) {
        var changed = new HashMap<>(departments);
        changed.put(id, new Department(find(departments, id).name(), parent));
        return new Company(changed, projects, roles, attributes, employees, resources, rules);
    }

    /** The department followed by each one above it. */
    public List<String> departmentPath(String id) { return path(departments, id); }

    /** Rejects cycles and missing parents. */
    private static List<String> path(Map<String, Department> departments, String id) {
        var path = new LinkedHashSet<String>();
        for (var next = Optional.of(id); next.isPresent(); next = find(departments, next.get()).parent()) {
            if (!path.add(next.get())) throw new IllegalArgumentException("Department cycle through " + next.get());
        }
        return new ArrayList<>(path);
    }

    private static <T> T find(Map<String, T> records, String id) {
        var found = records.get(id);
        if (found == null) throw new IllegalArgumentException("Unknown id " + id);
        return found;
    }
}
