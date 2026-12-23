package accessgraph.company;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import accessgraph.AuthorizationEngine;
import accessgraph.AuthorizationEngine.Check;
import accessgraph.AuthorizationEngine.Decision;
import accessgraph.AuthorizationEngine.Kind;
import accessgraph.AuthorizationEngine.Mode;
import accessgraph.AuthorizationEngine.Outcome;
import accessgraph.AuthorizationEngine.Policy;
import accessgraph.AuthorizationEngine.Result;
import accessgraph.Expression;
import accessgraph.Facts;

/**
 * One consistent snapshot of a fictional company. Turns a request into the facts that policies use.
 * Changes produce a new snapshot, so an earlier decision can always be replayed.
 */
public record Company(Map<String, Department> departments, Map<String, Project> projects, Map<String, Role> roles,
                      Map<String, AttributeDefinition> attributes, Map<String, Employee> employees,
                      Map<String, Resource> resources, List<Rule> rules, Set<JoinRequest> joinRequests) {

    /** Seeing that a document exists. Someone who can discover it and do nothing else sees it locked. */
    public static final String DISCOVER = "discover";
    /** What someone can do with a document once they know about it. */
    public static final List<String> DOCUMENT_USES = List.of("read", "approve");
    public static final Set<String> DOCUMENT_ACTIONS = Set.of(DISCOVER, "read", "approve");
    /** Asked about one role at a time. It covers giving the role out and taking it away. */
    public static final String ASSIGN_ROLES = "assign_roles";
    /** Asked about one department or project at a time. */
    public static final String APPROVE_MEMBERS = "approve_members";
    public static final Set<String> ADMINISTRATIVE_ACTIONS =
            Set.of("edit_policies", ASSIGN_ROLES, APPROVE_MEMBERS, "edit_organization", "edit_people", "edit_documents", "inspect_access");
    /** Fixed lists, so a misspelled type cannot slip past a requirement that names it. */
    public static final List<String> DOCUMENT_TYPES = List.of("budget", "design", "manual", "plan", "report");
    public static final List<String> SENSITIVITIES = List.of("public", "internal", "restricted");
    /** The role that the protected rule recognizes. It counts only when it applies to the whole company. */
    public static final String ADMINISTRATOR = "administrator";

    public enum ScopeType { COMPANY, DEPARTMENT, PROJECT }
    public enum OwnerType { EMPLOYEE, DEPARTMENT, PROJECT }

    /** The parent is empty for a top-level department. */
    public record Department(String name, Optional<String> parent) {}

    /** The department that runs the project, if there is one. People from other departments can still join. */
    public record Project(String name, Optional<String> department) {}

    /** Lists the roles that its holders may give out. A policy decides what that list is worth. */
    public record Role(String name, Set<String> assignable) {
        public Role { assignable = Set.copyOf(assignable); }
    }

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

    /** A department or project that people can join. */
    public record Place(ScopeType type, String id) {
        public Place {
            if (type == ScopeType.COMPANY) throw new IllegalArgumentException("People join a department or a project");
        }
    }

    /** Someone was proposed for a place, and nobody in charge of it has answered yet. It gives no access. */
    public record JoinRequest(String employee, Place place, String requestedBy) {}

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

    /**
     * A document action names a resource. An administrative action concerns the whole company and names none.
     * The project is present when someone acts on behalf of one project, such as approving for Banana.
     * The role is present when the action is assigning roles, and the place when it is approving members.
     */
    public record Request(String employee, String action, Optional<String> resource, Optional<String> project,
                          Optional<String> role, Optional<Place> place, LocalDate date) {
        public Request(String employee, String action, Optional<String> resource, Optional<String> project, LocalDate date) {
            this(employee, action, resource, project, Optional.empty(), Optional.empty(), date);
        }

        /** An administrative action. */
        static Request administer(String employee, String action, Optional<String> role, Optional<Place> place, LocalDate date) {
            return new Request(employee, action, Optional.empty(), Optional.empty(), role, place, date);
        }
    }

    /** A company where nobody is waiting to join anything. */
    public Company(Map<String, Department> departments, Map<String, Project> projects, Map<String, Role> roles,
                   Map<String, AttributeDefinition> attributes, Map<String, Employee> employees,
                   Map<String, Resource> resources, List<Rule> rules) {
        this(departments, projects, roles, attributes, employees, resources, rules, Set.of());
    }

    public Company {
        departments = Map.copyOf(departments);
        projects = Map.copyOf(projects);
        roles = Map.copyOf(roles);
        attributes = Map.copyOf(attributes);
        employees = Map.copyOf(employees);
        resources = Map.copyOf(resources);
        rules = List.copyOf(rules);
        joinRequests = Set.copyOf(joinRequests);

        for (var id : departments.keySet()) path(departments, id);
        for (var project : projects.values()) if (project.department().isPresent()) find(departments, project.department().get());
        for (var role : roles.values()) for (var id : role.assignable()) {
            find(roles, id);
            if (id.equals(ADMINISTRATOR)) throw new IllegalArgumentException("Only an administrator can give out the administrator role");
        }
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
            if (!DOCUMENT_TYPES.contains(resource.type())) throw new IllegalArgumentException("Unknown document type " + resource.type());
            if (!SENSITIVITIES.contains(resource.sensitivity())) throw new IllegalArgumentException("Unknown sensitivity " + resource.sensitivity());
            switch (resource.ownerType()) {
                case EMPLOYEE -> find(employees, resource.owner());
                case DEPARTMENT -> find(departments, resource.owner());
                case PROJECT -> find(projects, resource.owner());
            }
            for (var id : resource.projects()) find(projects, id);
        }
        for (var rule : rules) PolicyCheck.check(rule, attributes);
        for (var request : joinRequests) {
            find(employees, request.requestedBy());
            if (request.place().type() == ScopeType.DEPARTMENT) find(departments, request.place().id());
            else find(projects, request.place().id());
            if (belongsTo(find(employees, request.employee()), request.place())) throw new IllegalArgumentException("Already a member");
        }
        if (joinRequests.stream().map(r -> List.of(r.employee(), r.place())).distinct().count() < joinRequests.size())
            throw new IllegalArgumentException("Already requested");
    }

    /**
     * Applies the policies, with one protected exception. An administrator can always administer the company,
     * whatever the policies say, so no change can lock everyone out. The exception does not cover documents.
     */
    public Result decide(Request request, Mode mode) {
        var facts = facts(request);
        boolean isProtected = ADMINISTRATIVE_ACTIONS.contains(request.action()) && isAdministrator(request.employee());
        var trace = new ArrayList<Check>();
        if (isProtected) trace.add(new Check("Protected administrator rule", Kind.GRANT, Outcome.PASSED));
        if (isProtected && mode == Mode.STANDARD) return new Result(Decision.PERMIT, trace);

        var policies = rules.stream().filter(Rule::enabled).map(r -> new Policy<Facts>(
                r.name(), r.kind(), r.applies()::evaluate, r.condition()::evaluate)).toList();
        var result = AuthorizationEngine.evaluate(facts, policies, mode);
        trace.addAll(result.trace());
        return new Result(isProtected ? Decision.PERMIT : result.decision(), trace);
    }

    public Facts facts(Request request) {
        var employee = find(employees, request.employee());
        boolean forDocument = DOCUMENT_ACTIONS.contains(request.action());
        if (!forDocument && !ADMINISTRATIVE_ACTIONS.contains(request.action()))
            throw new IllegalArgumentException("Unknown action " + request.action());
        if (forDocument != request.resource().isPresent())
            throw new IllegalArgumentException(request.action() + (forDocument ? " needs a document" : " does not take a document"));
        if (request.action().equals(ASSIGN_ROLES) != request.role().isPresent())
            throw new IllegalArgumentException(request.action() + (request.role().isPresent() ? " does not take a role" : " needs a role"));
        if (request.action().equals(APPROVE_MEMBERS) != request.place().isPresent())
            throw new IllegalArgumentException(request.action() + (request.place().isPresent() ? " does not take a place" : " needs a place"));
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

        facts.put("request.action", request.action());
        facts.put("request.date", request.date());
        request.role().ifPresent(role -> {
            find(roles, role);
            facts.put("request.role_givers", roles.keySet().stream().filter(id -> roles.get(id).assignable().contains(role)).toList());
        });
        request.place().ifPresent(place -> facts.put("request.in_charge", inCharge(place)));
        if (forDocument) documentFacts(request.resource().get(), request.project(), facts);
        else {
            if (request.project().isPresent()) throw new IllegalArgumentException(request.action() + " does not take a project");
            // Company settings count as internal, so requirements such as training also cover people given limited rights.
            facts.putAll(Map.of("resource.type", "company", "resource.sensitivity", "internal",
                    "resource.owner_departments", List.of(), "resource.projects", List.of(),
                    "resource.departments", List.of(), "resource.department_paths", List.of()));
        }
        return new Facts(facts);
    }

    private void documentFacts(String id, Optional<String> forProject, Map<String, Object> facts) {
        var resource = find(resources, id);
        facts.put("resource.id", id);
        facts.put("resource.type", resource.type());
        facts.put("resource.sensitivity", resource.sensitivity());
        facts.put("resource.owner_type", resource.ownerType().name().toLowerCase());
        facts.put("resource.owner", resource.owner());
        // Authority reaches down. A role over any department in this list covers the resource.
        facts.put("resource.owner_departments", resource.ownerType() == OwnerType.DEPARTMENT
                ? path(departments, resource.owner()) : List.of());
        facts.put("resource.projects", List.copyOf(resource.projects()));

        // Wider than ownership. A document also relates to the departments that run its projects.
        var related = new LinkedHashSet<String>();
        if (resource.ownerType() == OwnerType.DEPARTMENT) related.add(resource.owner());
        if (resource.ownerType() == OwnerType.PROJECT) projects.get(resource.owner()).department().ifPresent(related::add);
        for (var project : resource.projects()) projects.get(project).department().ifPresent(related::add);
        var paths = new LinkedHashSet<String>();
        for (var department : related) paths.addAll(path(departments, department));
        facts.put("resource.departments", List.copyOf(related));
        facts.put("resource.department_paths", List.copyOf(paths));

        forProject.ifPresent(project -> {
            // Without this check, a Banana lead could approve a Hermes document by claiming to act for Banana.
            if (!resource.projects().contains(project))
                throw new IllegalArgumentException(resource.name() + " is not part of project " + project);
            facts.put("request.project", project);
        });
    }

    /**
     * Finds a request that is allowed, if there is one. Someone may be able to approve a document
     * on behalf of only one of its projects, so this tries each of them.
     */
    public Optional<Request> allowed(String employee, String action, String resource, LocalDate date) {
        return Stream.concat(Stream.of(Optional.<String>empty()),
                        find(resources, resource).projects().stream().sorted().map(Optional::of))
                .map(project -> new Request(employee, action, Optional.of(resource), project, date))
                .filter(request -> decide(request, Mode.STANDARD).decision() == Decision.PERMIT).findFirst();
    }

    /** Anyone who can use a document can see it, even if no policy mentions discovering it. */
    public boolean canSee(String employee, String resource, LocalDate date) {
        return Stream.concat(Stream.of(DISCOVER), DOCUMENT_USES.stream())
                .anyMatch(action -> allowed(employee, action, resource, date).isPresent());
    }

    /** For assigning roles, this means at least one role. For approving members, it means at least one place. */
    public boolean mayAdminister(String employee, String action, LocalDate date) {
        if (action.equals(ASSIGN_ROLES)) return !assignableRoles(employee, date).isEmpty();
        if (action.equals(APPROVE_MEMBERS)) return !placesInCharge(employee, date).isEmpty();
        return decide(new Request(employee, action, Optional.empty(), Optional.empty(), date), Mode.STANDARD).decision() == Decision.PERMIT;
    }

    /** The roles this person may give out and take away. A policy can never extend this to the administrator role. */
    public List<String> assignableRoles(String employee, LocalDate date) {
        return roles.keySet().stream().sorted().filter(role -> !role.equals(ADMINISTRATOR) || isAdministrator(employee))
                .filter(role -> decide(Request.administer(employee, ASSIGN_ROLES, Optional.of(role), Optional.empty(), date),
                        Mode.STANDARD).decision() == Decision.PERMIT).toList();
    }

    /**
     * The nearest people in charge of a place. A project has its leads, and otherwise whoever is in charge of the
     * department that runs it. A department has its managers, and otherwise those of the closest department above it
     * that has any. Empty means that only an administrator is left.
     */
    public List<String> inCharge(Place place) {
        var departmentId = Optional.of(place.id());
        if (place.type() == ScopeType.PROJECT) {
            departmentId = find(projects, place.id()).department();
            var leads = holders(new RoleAssignment("lead", ScopeType.PROJECT, Optional.of(place.id())));
            if (!leads.isEmpty()) return leads;
        }
        if (departmentId.isEmpty()) return List.of();
        for (var id : path(departments, departmentId.get())) {
            var managers = holders(new RoleAssignment("manager", ScopeType.DEPARTMENT, Optional.of(id)));
            if (!managers.isEmpty()) return managers;
        }
        return List.of();
    }

    private List<String> holders(RoleAssignment role) {
        return employees.keySet().stream().filter(id -> employees.get(id).roles().contains(role)).sorted().toList();
    }

    public boolean mayApprove(String employee, Place place, LocalDate date) {
        return decide(Request.administer(employee, APPROVE_MEMBERS, Optional.empty(), Optional.of(place), date), Mode.STANDARD)
                .decision() == Decision.PERMIT;
    }

    /** The people a request waits for. Someone in charge who may not approve, such as for missing training, is left out. */
    public List<String> approvers(Place place, LocalDate date) {
        return inCharge(place).stream().filter(id -> mayApprove(id, place, date)).toList();
    }

    /** Every place whose new members this person may approve. */
    public List<Place> placesInCharge(String employee, LocalDate date) {
        return Stream.concat(departments.keySet().stream().sorted().map(id -> new Place(ScopeType.DEPARTMENT, id)),
                        projects.keySet().stream().sorted().map(id -> new Place(ScopeType.PROJECT, id)))
                .filter(place -> mayApprove(employee, place, date)).toList();
    }

    public String nameOf(Place place) {
        return place.type() == ScopeType.DEPARTMENT ? find(departments, place.id()).name() : find(projects, place.id()).name();
    }

    private static boolean belongsTo(Employee person, Place place) {
        return (place.type() == ScopeType.DEPARTMENT ? person.departments() : person.projects()).contains(place.id());
    }

    public boolean isAdministrator(String employee) {
        return find(employees, employee).roles().contains(new RoleAssignment(ADMINISTRATOR, ScopeType.COMPANY, Optional.empty()));
    }

    public boolean hasAdministrator() { return employees.keySet().stream().anyMatch(this::isAdministrator); }

    /** Replaces the list of roles that holders of this role may give out. */
    public Company delegateRoles(String id, Set<String> assignable) {
        var changed = new HashMap<>(roles);
        changed.put(id, new Role(find(roles, id).name(), assignable));
        return new Company(departments, projects, changed, attributes, employees, resources, rules, joinRequests);
    }

    public Company assignRole(String employee, RoleAssignment role) {
        var assigned = new ArrayList<>(find(employees, employee).roles());
        if (assigned.contains(role)) throw new IllegalArgumentException("Already assigned");
        assigned.add(role);
        return withRoles(employee, assigned);
    }

    public Company removeRole(String employee, RoleAssignment role) {
        var remaining = new ArrayList<>(find(employees, employee).roles());
        if (!remaining.remove(role)) throw new IllegalArgumentException("Not assigned");
        return withRoles(employee, remaining);
    }

    private Company withRoles(String id, List<RoleAssignment> assigned) {
        var before = find(employees, id);
        return savePerson(id, new Employee(before.name(), before.departments(), before.projects(), assigned, before.custom()));
    }

    /** Adds the person, or replaces the one with this id. Joining a place settles any request for it. */
    public Company savePerson(String id, Employee person) {
        var changed = new HashMap<>(employees);
        changed.put(id, person);
        return new Company(departments, projects, roles, attributes, changed, resources, rules,
                requests(r -> !r.employee().equals(id) || !belongsTo(person, r.place())));
    }

    /**
     * Saves the person as proposed, except for places that they would join without the actor being allowed to approve it.
     * Those wait as requests. Leaving a place needs no approval.
     */
    public Company proposePerson(String id, Employee proposed, String actor, LocalDate date) {
        var before = Optional.ofNullable(employees.get(id));
        var waiting = Stream.concat(proposed.departments().stream().map(d -> new Place(ScopeType.DEPARTMENT, d)),
                        proposed.projects().stream().map(p -> new Place(ScopeType.PROJECT, p)))
                .filter(place -> before.isEmpty() || !belongsTo(before.get(), place))
                .filter(place -> !mayApprove(actor, place, date)).toList();
        var departments = new HashSet<>(proposed.departments());
        var projects = new HashSet<>(proposed.projects());
        for (var place : waiting) (place.type() == ScopeType.DEPARTMENT ? departments : projects).remove(place.id());
        var saved = savePerson(id, new Employee(proposed.name(), departments, projects, proposed.roles(), proposed.custom()));
        var requests = new HashSet<>(saved.joinRequests);
        for (var place : waiting) if (joinRequest(id, place).isEmpty()) requests.add(new JoinRequest(id, place, actor));
        return saved.withRequests(requests);
    }

    public Optional<JoinRequest> joinRequest(String employee, Place place) {
        return joinRequests.stream().filter(r -> r.employee().equals(employee) && r.place().equals(place)).findFirst();
    }

    /** The person joins, which also settles the request. */
    public Company approveJoin(String employee, Place place) {
        waiting(employee, place);
        var person = find(employees, employee);
        var departments = new HashSet<>(person.departments());
        var projects = new HashSet<>(person.projects());
        (place.type() == ScopeType.DEPARTMENT ? departments : projects).add(place.id());
        return savePerson(employee, new Employee(person.name(), departments, projects, person.roles(), person.custom()));
    }

    public Company declineJoin(String employee, Place place) {
        var declined = waiting(employee, place);
        return withRequests(requests(r -> !r.equals(declined)));
    }

    private JoinRequest waiting(String employee, Place place) {
        return joinRequest(employee, place).orElseThrow(() -> new IllegalStateException("This request is no longer waiting"));
    }

    private Set<JoinRequest> requests(Predicate<JoinRequest> kept) {
        return joinRequests.stream().filter(kept).collect(Collectors.toSet());
    }

    private Company withRequests(Set<JoinRequest> changed) {
        return new Company(departments, projects, roles, attributes, employees, resources, rules, changed);
    }

    public Company removePerson(String id) {
        find(employees, id);
        if (resources.values().stream().anyMatch(r -> r.ownerType() == OwnerType.EMPLOYEE && r.owner().equals(id)))
            throw new IllegalStateException("This person owns a document. Give it another owner first");
        var changed = new HashMap<>(employees);
        changed.remove(id);
        return new Company(departments, projects, roles, attributes, changed, resources, rules,
                requests(r -> !r.employee().equals(id) && !r.requestedBy().equals(id)));
    }

    /** Adds the document, or replaces the one with this id. */
    public Company saveDocument(String id, Resource document) {
        var changed = new HashMap<>(resources);
        changed.put(id, document);
        return new Company(departments, projects, roles, attributes, employees, changed, rules, joinRequests);
    }

    public Company removeDocument(String id) {
        find(resources, id);
        var changed = new HashMap<>(resources);
        changed.remove(id);
        return new Company(departments, projects, roles, attributes, employees, changed, rules, joinRequests);
    }

    /** Replaces the policy with the same id in place, or adds a new one at the end. */
    public Company savePolicy(Rule rule) {
        var changed = new ArrayList<>(rules);
        int index = rules.stream().map(Rule::id).toList().indexOf(rule.id());
        if (index < 0) changed.add(rule);
        else changed.set(index, rule);
        return new Company(departments, projects, roles, attributes, employees, resources, changed, joinRequests);
    }

    /** Returns a new snapshot with one department under a different parent, or top level when empty. */
    public Company moveDepartment(String id, Optional<String> parent) {
        var changed = new HashMap<>(departments);
        changed.put(id, new Department(find(departments, id).name(), parent));
        return new Company(changed, projects, roles, attributes, employees, resources, rules, joinRequests);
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
