package accessgraph.company;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;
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
import accessgraph.AuthorizationEngine.Truth;
import accessgraph.Expression;
import accessgraph.Facts;

/**
 * One consistent snapshot of a fictional company. Turns a request into the facts that policies use.
 * Changes produce a new snapshot, so an earlier decision can always be replayed.
 */
public record Company(String name, Map<String, Department> departments, Map<String, Project> projects, Map<String, String> roles,
                      Map<String, AttributeDefinition> attributes, Map<String, Employee> employees,
                      Map<String, Resource> resources, List<Rule> rules, Set<Pending> pending) {

    /** Seeing that a document exists. Someone who can discover it and do nothing else sees it locked. */
    public static final String DISCOVER = "discover";
    /** What someone can do with a document once they know about it. */
    public static final List<String> DOCUMENT_USES = List.of("read", "approve");
    public static final Set<String> DOCUMENT_ACTIONS = Set.of(DISCOVER, "read", "approve");
    /** Asked about one role at a time. It covers giving the role out and taking it away. */
    public static final String ASSIGN_ROLES = "assign_roles";
    /** Asked about one department or project at a time. */
    public static final String APPROVE_MEMBERS = "approve_members";
    /** Asked about one role in one place at a time. */
    public static final String APPROVE_ROLES = "approve_roles";
    /** Asked about one person and one document at a time. */
    public static final String APPROVE_ACCESS = "approve_access";
    /** Needed on top of the right to approve access when a required rule stands in the way. */
    public static final String BYPASS_RULES = "bypass_rules";
    /** Asked about one fact at a time, such as training. Separate from editing people, because policies trust these records. */
    public static final String EDIT_ATTRIBUTES = "edit_attributes";
    /** Adding, changing and removing the facts themselves, and choosing who else may record each one. */
    public static final String DEFINE_FACTS = "define_facts";
    public static final Set<String> ADMINISTRATIVE_ACTIONS =
            Set.of("edit_policies", ASSIGN_ROLES, APPROVE_MEMBERS, APPROVE_ROLES, APPROVE_ACCESS, BYPASS_RULES, DEFINE_FACTS, "edit_organization", "edit_people", EDIT_ATTRIBUTES,
                    "edit_documents", "inspect_access");
    /** Fixed lists, so a misspelled type cannot slip past a requirement that names it. */
    public static final List<String> DOCUMENT_TYPES = List.of("budget", "design", "manual", "plan", "report");
    public static final List<String> SENSITIVITIES = List.of("public", "internal", "restricted");
    /** The role that the protected rule recognizes. It counts only when it applies to the whole company. */
    public static final String ADMINISTRATOR = "administrator";
    /**
     * Stands for the visitor, who controls the simulation from outside the company. Nobody inside it has this id. The
     * visitor may make every change without approval, and has no documents because they do not work there.
     */
    public static final String VISITOR = "visitor";
    /** Shown wherever this is the reason. It is not a policy, so nobody can switch it off. */
    static final String ADMINISTRATOR_RULE = "Is admin";
    /** Stands for a check that is not a policy. No policy can have this id. */
    private static final String BUILT_IN = "built-in:";
    /** The roles that put someone in charge of a department or project. */
    private static final String MANAGER = "manager", LEAD = "lead";

    public enum ScopeType { COMPANY, DEPARTMENT, PROJECT }
    public enum OwnerType { EMPLOYEE, DEPARTMENT, PROJECT }

    /** The parent is empty for a top-level department. */
    public record Department(String name, Optional<String> parent) {}

    /** The department that runs the project, if there is one. People from other departments can still join. */
    public record Project(String name, Optional<String> department) {}

    /** Something that a person can be proposed for and that someone in charge has to approve. */
    public sealed interface Ask permits Place, RoleAssignment, Reading {}

    /** Holds the role's id, so renaming a role cannot break a policy. Only a company-wide role has no scope. */
    public record RoleAssignment(String role, ScopeType type, Optional<String> scope) implements Ask {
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
    public record Place(ScopeType type, String id) implements Ask {
        public Place {
            if (type == ScopeType.COMPANY) throw new IllegalArgumentException("People join a department or a project");
        }
    }

    /**
     * An exception that lets one person read one document. It names the person because it depends on them which rules
     * stand in the way, and because nobody may approve their own.
     */
    public record Reading(String employee, String document) implements Ask {}

    /** Nobody has answered this request yet. It gives no access. */
    public record Pending(String employee, Ask ask, String requestedBy) {}

    /**
     * Lists direct memberships only. Custom attributes are the ones administrators define.
     * The roles in mayGive are the ones this person may give out, which is separate from holding them.
     * The facts in mayRecord are the ones this person was chosen to record, about anyone.
     * The exceptions are the documents this person may read whatever their memberships and roles say. Each lists the ids
     * of the required rules that its approver let them past. Any other required rule still applies.
     */
    public record Employee(String name, Set<String> departments, Set<String> projects,
                           List<RoleAssignment> roles, Map<String, Object> custom, Set<String> mayGive,
                           Set<String> mayRecord, Map<String, Set<String>> exceptions) {
        /** Someone who may give out no roles, was chosen to record nothing and has no exceptions. */
        public Employee(String name, Set<String> departments, Set<String> projects, List<RoleAssignment> roles, Map<String, Object> custom) {
            this(name, departments, projects, roles, custom, Set.of(), Set.of(), Map.of());
        }

        public Employee {
            departments = Set.copyOf(departments);
            projects = Set.copyOf(projects);
            roles = List.copyOf(roles);
            custom = new Facts(custom).values();
            mayGive = Set.copyOf(mayGive);
            mayRecord = Set.copyOf(mayRecord);
            exceptions = exceptions.entrySet().stream().collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, e -> Set.copyOf(e.getValue())));
        }

        boolean has(Ask ask) {
            return switch (ask) {
                case Place place -> (place.type() == ScopeType.DEPARTMENT ? departments : projects).contains(place.id());
                case RoleAssignment role -> roles.contains(role);
                case Reading reading -> exceptions.containsKey(reading.document());
            };
        }

        Employee withExceptions(Map<String, Set<String>> changed) {
            return new Employee(name, departments, projects, roles, custom, mayGive, mayRecord, changed);
        }

        Employee with(Ask ask) {
            var departments = new HashSet<>(this.departments);
            var projects = new HashSet<>(this.projects);
            var roles = new ArrayList<>(this.roles);
            switch (ask) {
                case Place place -> (place.type() == ScopeType.DEPARTMENT ? departments : projects).add(place.id());
                case RoleAssignment role -> roles.add(role);
                case Reading reading -> throw new IllegalArgumentException("An exception needs the rules it bypasses");
            }
            return new Employee(name, departments, projects, roles, custom, mayGive, mayRecord, exceptions);
        }
    }

    public record Resource(String name, String type, String sensitivity, OwnerType ownerType, String owner,
                           Set<String> projects) {}

    /**
     * A disabled rule has no effect on decisions. It is still checked, so it is safe to enable later. With a title, the
     * name is made from what it mentions, so that it follows a rename. Otherwise it stays as someone wrote it.
     */
    public record Rule(String id, String name, Kind kind, boolean enabled, Expression applies, Expression condition, Optional<PolicyTitle> title) {
        public Rule(String id, String name, Kind kind, boolean enabled, Expression applies, Expression condition) {
            this(id, name, kind, enabled, applies, condition, Optional.empty());
        }

        Rule named(Names names) {
            return title.map(t -> new Rule(id, t.words(names), kind, enabled, applies, condition, title)).orElse(this);
        }

        Rule switched(boolean on) { return new Rule(id, name, kind, on, applies, condition, title); }

        boolean sameLogic(Rule other) { return kind == other.kind && applies.equals(other.applies) && condition.equals(other.condition); }

        /** Whether someone edited nothing between these two. A title that follows a rename is not an edit. */
        boolean unedited(Rule other) {
            return enabled == other.enabled && sameLogic(other) && title.equals(other.title) && (title.isPresent() || name.equals(other.name));
        }
    }

    /** Everything that the title of a policy can mention. */
    record Names(Map<String, String> roles, Map<String, Department> departments, Map<String, Project> projects,
                 Map<String, AttributeDefinition> attributes, Map<String, Resource> resources) {}

    /**
     * A document action names a resource. An administrative action concerns the whole company and names none.
     * The project is present when someone acts on behalf of one project, such as approving for Banana.
     * The role is present when the action is assigning roles, the ask when it is approving something, and the fact
     * when it is recording something about a person.
     */
    public record Request(String employee, String action, Optional<String> resource, Optional<String> project,
                          Optional<String> role, Optional<Ask> ask, Optional<String> fact, LocalDate date) {
        public Request(String employee, String action, Optional<String> resource, Optional<String> project, LocalDate date) {
            this(employee, action, resource, project, Optional.empty(), Optional.empty(), Optional.empty(), date);
        }

        /** An administrative action. */
        static Request administer(String employee, String action, Optional<String> role, Optional<Ask> ask, LocalDate date) {
            return new Request(employee, action, Optional.empty(), Optional.empty(), role, ask, Optional.empty(), date);
        }

        /** Recording one fact about someone. It does not matter about whom. */
        static Request record(String employee, String fact, LocalDate date) {
            return new Request(employee, EDIT_ATTRIBUTES, Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.of(fact), date);
        }
    }

    /** A company where no request is waiting. */
    public Company(String name, Map<String, Department> departments, Map<String, Project> projects, Map<String, String> roles,
                   Map<String, AttributeDefinition> attributes, Map<String, Employee> employees,
                   Map<String, Resource> resources, List<Rule> rules) {
        this(name, departments, projects, roles, attributes, employees, resources, rules, Set.of());
    }

    public Company {
        Objects.requireNonNull(name);
        departments = Map.copyOf(departments);
        projects = Map.copyOf(projects);
        roles = Map.copyOf(roles);
        attributes = Map.copyOf(attributes);
        employees = Map.copyOf(employees);
        resources = Map.copyOf(resources);
        pending = Set.copyOf(pending);
        var names = new Names(roles, departments, projects, attributes, resources);
        rules = rules.stream().map(r -> r.named(names)).toList();

        if (employees.containsKey(VISITOR)) throw new IllegalArgumentException("This id is reserved");
        for (var id : departments.keySet()) path(departments, id);
        for (var project : projects.values()) if (project.department().isPresent()) find(departments, project.department().get());
        for (var employee : employees.values()) {
            for (var id : employee.departments()) find(departments, id);
            for (var id : employee.projects()) find(projects, id);
            for (var role : employee.roles()) checkExists(role, departments, projects, roles);
            for (var id : employee.mayGive()) {
                find(roles, id);
                if (id.equals(ADMINISTRATOR)) throw new IllegalArgumentException("Only an administrator can give out the administrator role");
            }
            for (var id : employee.mayRecord()) find(attributes, id);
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
        var ruleIds = rules.stream().map(Rule::id).collect(Collectors.toSet());
        for (var employee : employees.values()) for (var exception : employee.exceptions().entrySet()) {
            find(resources, exception.getKey());
            if (!ruleIds.containsAll(exception.getValue())) throw new IllegalArgumentException("An exception names an unknown policy");
        }
        for (var request : pending) {
            find(employees, request.requestedBy());
            var person = find(employees, request.employee());
            if (request.ask() instanceof Reading(var employee, var document)) {
                find(resources, document);
                if (!employee.equals(request.employee())) throw new IllegalArgumentException("An exception is for the person who needs it");
                // Someone with an exception can ask again, because a newer rule may stand in the way.
                continue;
            }
            checkExists(request.ask(), departments, projects, roles);
            if (person.has(request.ask())) throw new IllegalArgumentException("Nothing to ask for");
        }
        if (pending.stream().map(r -> List.of(r.employee(), r.ask())).distinct().count() < pending.size())
            throw new IllegalArgumentException("Already requested");
    }

    Names names() { return new Names(roles, departments, projects, attributes, resources); }

    private static void checkExists(Ask ask, Map<String, Department> departments, Map<String, Project> projects, Map<String, String> roles) {
        switch (ask) {
            case Place(var type, var id) when type == ScopeType.DEPARTMENT -> find(departments, id);
            case Place(var type, var id) -> find(projects, id);
            case RoleAssignment(var role, var type, var scope) -> {
                find(roles, role);
                scope.ifPresent(id -> checkExists(new Place(type, id), departments, projects, roles));
            }
            case Reading reading -> throw new IllegalArgumentException("Not a place or a role");
        }
    }

    /**
     * Applies the policies, except to an administrator, who can do everything. No policy is even asked about them, so no
     * change can lock everyone out, and no required rule keeps a document from them.
     *
     * <p>An approved exception opens one document for one person. It lets them past the required rules it names.
     */
    public Result decide(Request request, Mode mode) {
        if (request.employee().equals(VISITOR)) {
            // No policy is asked. Seeing documents is part of managing them, and using one takes an employee.
            boolean mayDo = ADMINISTRATIVE_ACTIONS.contains(request.action()) || request.action().equals(DISCOVER);
            return new Result(mayDo ? Decision.PERMIT : Decision.DENY, List.of(new Check(BUILT_IN + VISITOR, "The visitor can change everything", Kind.GRANT, mayDo ? Outcome.PASSED : Outcome.FAILED)));
        }
        var facts = facts(request);
        // Being one meets every requirement and is a way to get access.
        if (isAdministrator(request.employee())) return new Result(Decision.PERMIT, Stream.of(Kind.REQUIREMENT, Kind.GRANT)
                .map(kind -> new Check(BUILT_IN + ADMINISTRATOR, ADMINISTRATOR_RULE, kind, Outcome.PASSED)).toList());

        var exception = request.action().equals("read") ? employees.get(request.employee()).exceptions().get(request.resource().orElseThrow()) : null;
        var policies = new ArrayList<Policy<Facts>>();
        for (var r : rules) if (r.enabled()) policies.add(new Policy<>(r.id(), r.name(), r.kind(), r.applies()::evaluate, r.condition()::evaluate,
                exception != null && exception.contains(r.id()) && r.kind() == Kind.REQUIREMENT));
        if (exception != null) policies.add(new Policy<>(BUILT_IN + "exception", "Approved exception", Kind.GRANT, f -> Truth.TRUE, f -> Truth.TRUE, false));
        return AuthorizationEngine.evaluate(facts, policies, mode);
    }

    public Facts facts(Request request) { return facts(request, find(employees, request.employee())); }

    /** The facts as they would be if the person's record said this. */
    Facts facts(Request request, Employee employee) {
        boolean forDocument = DOCUMENT_ACTIONS.contains(request.action());
        if (!forDocument && !ADMINISTRATIVE_ACTIONS.contains(request.action()))
            throw new IllegalArgumentException("Unknown action " + request.action());
        if (forDocument != request.resource().isPresent())
            throw new IllegalArgumentException(request.action() + (forDocument ? " needs a document" : " does not take a document"));
        if (request.action().equals(ASSIGN_ROLES) != request.role().isPresent())
            throw new IllegalArgumentException(request.action() + (request.role().isPresent() ? " does not take a role" : " needs a role"));
        if (request.action().equals(EDIT_ATTRIBUTES) != request.fact().isPresent())
            throw new IllegalArgumentException(request.action() + (request.fact().isPresent() ? " does not take a fact" : " needs a fact"));
        var expected = switch (request.action()) {
            case APPROVE_MEMBERS -> request.ask().filter(Place.class::isInstance).isPresent();
            case APPROVE_ROLES -> request.ask().filter(RoleAssignment.class::isInstance).isPresent();
            case APPROVE_ACCESS -> request.ask().filter(Reading.class::isInstance).isPresent();
            default -> request.ask().isEmpty();
        };
        if (!expected) throw new IllegalArgumentException(request.action() + " was asked about the wrong thing");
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
            facts.put("request.role_givers", employees.keySet().stream().filter(id -> employees.get(id).mayGive().contains(role)).toList());
        });
        request.fact().ifPresent(fact -> {
            find(attributes, fact);
            facts.put("request.fact", fact);
            facts.put("request.recorders", employees.keySet().stream().filter(id -> employees.get(id).mayRecord().contains(fact)).toList());
        });
        request.ask().ifPresent(ask -> {
            var levels = inCharge(ask);
            facts.put("request.in_charge", levels.isEmpty() ? List.of() : levels.getFirst());
            facts.put("request.higher_up", levels.stream().skip(1).flatMap(List::stream).distinct().toList());
        });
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

    /** Whether someone may do this with a document. The project is the one to act for, or null. */
    public record Access(String action, boolean allowed, String project) {}

    /** What this person can do with a document. A refusal names a project so that its explanation is specific. */
    public List<Access> uses(String employee, String resource, LocalDate date) {
        return DOCUMENT_USES.stream().map(action -> allowed(employee, action, resource, date)
                .map(request -> new Access(action, true, request.project().orElse(null)))
                .orElseGet(() -> new Access(action, false, find(resources, resource).projects().stream().sorted().findFirst().orElse(null)))).toList();
    }

    /** The documents this person may know about. Someone who may inspect access may know about all of them. */
    Set<String> known(String employee, LocalDate date) {
        return mayAdminister(employee, "inspect_access", date) ? resources.keySet()
                : resources.keySet().stream().filter(id -> canSee(employee, id, date)).collect(Collectors.toSet());
    }

    /** Anyone who can use a document can see it, even if no policy mentions discovering it. */
    public boolean canSee(String employee, String resource, LocalDate date) {
        return Stream.concat(Stream.of(DISCOVER), DOCUMENT_USES.stream())
                .anyMatch(action -> allowed(employee, action, resource, date).isPresent());
    }

    /** For actions that concern one role, place or fact at a time, this means at least one. */
    public boolean mayAdminister(String employee, String action, LocalDate date) {
        if (action.equals(ASSIGN_ROLES)) return !assignableRoles(employee, date).isEmpty();
        if (action.equals(EDIT_ATTRIBUTES)) return !recordableFacts(employee, date).isEmpty();
        if (action.equals(APPROVE_MEMBERS)) return !approvablePlaces(employee, date).isEmpty();
        if (action.equals(APPROVE_ROLES)) return roles.keySet().stream().flatMap(role -> places().map(p -> new RoleAssignment(role, p.type(), Optional.of(p.id()))))
                .anyMatch(role -> mayApprove(employee, role, date));
        if (action.equals(APPROVE_ACCESS)) return resources.keySet().stream().anyMatch(id -> oversees(employee, id, date));
        return decide(new Request(employee, action, Optional.empty(), Optional.empty(), date), Mode.STANDARD).decision() == Decision.PERMIT;
    }

    /** The roles this person may give out and take away. A policy can never extend this to the administrator role. */
    public List<String> assignableRoles(String employee, LocalDate date) {
        return roles.keySet().stream().sorted().filter(role -> !role.equals(ADMINISTRATOR) || isAdministrator(employee))
                .filter(role -> decide(Request.administer(employee, ASSIGN_ROLES, Optional.of(role), Optional.empty(), date),
                        Mode.STANDARD).decision() == Decision.PERMIT).toList();
    }

    /** The facts that this person may record about anyone, including themselves. */
    public List<String> recordableFacts(String employee, LocalDate date) {
        return attributes.keySet().stream().sorted()
                .filter(fact -> decide(Request.record(employee, fact, date), Mode.STANDARD).decision() == Decision.PERMIT).toList();
    }

    /**
     * The people in charge, nearest level first. Levels without anyone are left out, and an empty list means that
     * only an administrator is left.
     *
     * <p>A department has its managers, then those of each department above it. A project has its leads, then the
     * managers of the department that runs it and of those above. Putting someone in charge of a place takes someone
     * above that place, or the current manager would choose who replaces them. Any other role in a place belongs to
     * the people in charge there. Nobody but an administrator covers the whole company.
     *
     * <p>A document belongs to the people in charge of the department or project that owns it. A person's own document
     * is theirs first, then belongs to those in charge of their departments. Nobody is in charge of their own request.
     */
    public List<List<String>> inCharge(Ask ask) {
        return switch (ask) {
            case Place place -> {
                var levels = new ArrayList<List<String>>();
                if (place.type() == ScopeType.PROJECT) levels.add(holders(headOf(place)));
                departmentsOver(place).forEach(id -> levels.add(holders(headOf(new Place(ScopeType.DEPARTMENT, id)))));
                levels.removeIf(List::isEmpty);
                yield levels;
            }
            case RoleAssignment role when role.type() == ScopeType.COMPANY || role.role().equals(ADMINISTRATOR) -> List.of();
            case RoleAssignment role -> {
                var place = new Place(role.type(), role.scope().orElseThrow());
                boolean leads = role.role().equals(MANAGER) || role.role().equals(LEAD) && role.type() == ScopeType.PROJECT;
                if (!leads) yield inCharge(place);
                var above = place.type() == ScopeType.DEPARTMENT ? find(departments, place.id()).parent() : find(projects, place.id()).department();
                yield above.map(id -> inCharge(new Place(ScopeType.DEPARTMENT, id))).orElse(List.of());
            }
            case Reading reading -> {
                var document = find(resources, reading.document());
                var levels = switch (document.ownerType()) {
                    case DEPARTMENT -> inCharge(new Place(ScopeType.DEPARTMENT, document.owner()));
                    case PROJECT -> inCharge(new Place(ScopeType.PROJECT, document.owner()));
                    case EMPLOYEE -> Stream.concat(Stream.of(List.of(document.owner())), employees.get(document.owner()).departments().stream().sorted()
                            .flatMap(id -> inCharge(new Place(ScopeType.DEPARTMENT, id)).stream())).toList();
                };
                yield levels.stream().map(level -> level.stream().filter(id -> !id.equals(reading.employee())).toList())
                        .filter(level -> !level.isEmpty()).toList();
            }
        };
    }

    /** Whether this person may answer requests for this document at all. They must know that it exists. */
    public boolean oversees(String employee, String document, LocalDate date) {
        // An empty name stands for anyone who might ask.
        return decide(Request.administer(employee, APPROVE_ACCESS, Optional.empty(), Optional.of(new Reading("", document)), date), Mode.STANDARD)
                .decision() == Decision.PERMIT && (canSee(employee, document, date) || mayAdminister(employee, "inspect_access", date));
    }

    /** The ids of the required rules that stop this person from reading this document now, in order. */
    public Set<String> obstacles(Reading reading, LocalDate date) {
        var facts = facts(new Request(reading.employee(), "read", Optional.of(reading.document()), Optional.empty(), date));
        var found = new LinkedHashSet<String>();
        for (var rule : rules) if (rule.enabled() && rule.kind() == Kind.REQUIREMENT) {
            var outcome = AuthorizationEngine.evaluate(facts, List.of(new Policy<Facts>(rule.name(), rule.kind(), rule.applies()::evaluate,
                    rule.condition()::evaluate)), Mode.EXPLAIN).trace().getFirst().outcome();
            if (AuthorizationEngine.blocks(outcome)) found.add(rule.id());
        }
        return found;
    }

    /** Such as ", past “Employee training”". Empty when an exception bypasses nothing. */
    String past(Set<String> ids) { return ids.isEmpty() ? "" : ", past “" + String.join("” and “", ruleNames(ids)) + "”"; }

    /** The names of these rules, in the order in which they are checked. */
    private List<String> ruleNames(Set<String> ids) { return rules.stream().filter(r -> ids.contains(r.id())).map(Rule::name).toList(); }

    /** The same names as this person may know them. */
    public List<String> ruleNames(Set<String> ids, String viewer, LocalDate date) {
        return rules.stream().filter(r -> ids.contains(r.id())).map(r -> nameFor(r, viewer, date)).toList();
    }

    /** The ids of the policies whose names this person may not know, each with what they see instead. */
    Map<String, String> unknownNames(String viewer, LocalDate date) {
        var known = known(viewer, date);
        var unknown = new HashMap<String, String>();
        for (var rule : rules) {
            var name = PolicyText.of(rule, this, known).name();
            if (!name.equals(rule.name())) unknown.put(rule.id(), name);
        }
        return unknown;
    }

    private List<String> departmentsOver(Place place) {
        if (place.type() == ScopeType.DEPARTMENT) return path(departments, place.id());
        return find(projects, place.id()).department().map(id -> path(departments, id)).orElse(List.of());
    }

    /** The departments without a manager of their own and the projects without a lead. */
    public Set<Place> withoutHead() {
        return Stream.concat(departments.keySet().stream().map(id -> new Place(ScopeType.DEPARTMENT, id)), projects.keySet().stream().map(id -> new Place(ScopeType.PROJECT, id)))
                .filter(place -> holders(headOf(place)).isEmpty()).collect(Collectors.toSet());
    }

    /** Whether this role puts its holder in charge of one department or project. */
    public static boolean isHead(RoleAssignment role) {
        return role.type() != ScopeType.COMPANY && role.equals(headOf(new Place(role.type(), role.scope().orElseThrow())));
    }

    static RoleAssignment headOf(Place place) {
        return new RoleAssignment(place.type() == ScopeType.PROJECT ? LEAD : MANAGER, place.type(), Optional.of(place.id()));
    }

    private List<String> holders(RoleAssignment role) {
        return employees.keySet().stream().filter(id -> employees.get(id).has(role)).sorted().toList();
    }

    /**
     * Includes stepping in for someone nearer. Letting someone past a required rule takes a right of its own.
     * Only an administrator can answer their own request, because nobody may be left to ask.
     */
    public boolean mayApprove(String employee, Ask ask, LocalDate date) {
        if (ask instanceof Reading reading) return (!employee.equals(reading.employee()) || isAdministrator(employee))
                && oversees(employee, reading.document(), date)
                && (obstacles(reading, date).isEmpty() || mayAdminister(employee, BYPASS_RULES, date));
        if (ask instanceof RoleAssignment role && role.role().equals(ADMINISTRATOR) && !isAdministrator(employee)) return false;
        return decide(Request.administer(employee, approval(ask), Optional.empty(), Optional.of(ask), date), Mode.STANDARD)
                .decision() == Decision.PERMIT;
    }

    static String approval(Ask ask) {
        return switch (ask) {
            case Place place -> APPROVE_MEMBERS;
            case RoleAssignment role -> APPROVE_ROLES;
            case Reading reading -> APPROVE_ACCESS;
        };
    }

    /**
     * The people whose answer this normally is, which is the nearest level where anyone may approve. Someone who may not,
     * such as for missing training, is passed over. Empty means that only an administrator is left.
     */
    public List<String> approvers(Ask ask, LocalDate date) {
        return inCharge(ask).stream().map(level -> level.stream().filter(id -> mayApprove(id, ask, date)).toList())
                .filter(level -> !level.isEmpty()).findFirst().orElse(List.of());
    }

    /** Whether this person needs nobody else. Someone who could only step in still has to ask first. */
    boolean decidesAlone(String actor, Ask ask, LocalDate date) {
        return isAdministrator(actor) || approvers(ask, date).contains(actor);
    }

    /** The name of whoever makes a change. */
    public String nameOf(String actor) { return actor.equals(VISITOR) ? "Visitor" : find(employees, actor).name(); }

    /** The names of those whose answer it normally is, if this person would be answering instead of them. */
    public List<String> steppingInFor(String actor, Ask ask, LocalDate date) {
        // The visitor stands above all of this and takes nobody's place.
        if (actor.equals(VISITOR)) return List.of();
        var normal = approvers(ask, date);
        return normal.contains(actor) ? List.of() : normal.stream().map(id -> employees.get(id).name()).toList();
    }

    /** Every place whose new members this person may approve, including by stepping in. */
    public List<Place> approvablePlaces(String employee, LocalDate date) {
        return places().filter(place -> mayApprove(employee, place, date)).toList();
    }

    Stream<Place> places() {
        return Stream.concat(departments.keySet().stream().sorted().map(id -> new Place(ScopeType.DEPARTMENT, id)),
                projects.keySet().stream().sorted().map(id -> new Place(ScopeType.PROJECT, id)));
    }

    public String nameOf(Place place) {
        return place.type() == ScopeType.DEPARTMENT ? find(departments, place.id()).name() : find(projects, place.id()).name();
    }

    /** Such as "Manager of Backend". */
    public String nameOf(RoleAssignment role) {
        return find(roles, role.role()) + role.scope().map(id -> " of " + nameOf(new Place(role.type(), id))).orElse(" across the company");
    }

    /** Such as "Maya joining Backend", "Hana as Manager of Backend" or "Sally reading Hermes Budget". */
    public String describe(Pending request) {
        return find(employees, request.employee()).name() + switch (request.ask()) {
            case Place place -> " joining " + nameOf(place);
            case RoleAssignment role -> " as " + nameOf(role);
            case Reading reading -> " reading " + find(resources, reading.document()).name();
        };
    }

    public boolean isAdministrator(String employee) {
        return employee.equals(VISITOR) || find(employees, employee).roles().contains(new RoleAssignment(ADMINISTRATOR, ScopeType.COMPANY, Optional.empty()));
    }

    public boolean hasAdministrator() { return employees.keySet().stream().anyMatch(this::isAdministrator); }

    /** Replaces the roles that this person may give out. */
    public Company setGiving(String id, Set<String> mayGive) {
        var p = find(employees, id);
        return savePerson(id, new Employee(p.name(), p.departments(), p.projects(), p.roles(), p.custom(), mayGive, p.mayRecord(), p.exceptions()));
    }

    /** Gives the role at once if the actor needs nobody else. Otherwise it waits as a request. */
    public Company proposeRole(String employee, RoleAssignment role, String actor, LocalDate date) {
        if (find(employees, employee).has(role)) throw new IllegalArgumentException("Already assigned");
        checkExists(role, departments, projects, roles);
        return decidesAlone(actor, role, date) ? savePerson(employee, find(employees, employee).with(role))
                : withPending(Stream.concat(pending.stream(), Stream.of(new Pending(employee, role, actor))).toList());
    }

    public Company removeRole(String employee, RoleAssignment role) {
        var remaining = new ArrayList<>(find(employees, employee).roles());
        if (!remaining.remove(role)) throw new IllegalArgumentException("Not assigned");
        var p = employees.get(employee);
        return savePerson(employee, new Employee(p.name(), p.departments(), p.projects(), remaining, p.custom(), p.mayGive(), p.mayRecord(), p.exceptions()));
    }

    /** Adds the person, or replaces the one with this id. Requests for what they now have are settled. */
    public Company savePerson(String id, Employee person) {
        var changed = new HashMap<>(employees);
        changed.put(id, person);
        return new Company(name, departments, projects, roles, attributes, changed, resources, rules,
                pending.stream().filter(r -> !r.employee().equals(id) || r.ask() instanceof Reading || !person.has(r.ask())).collect(Collectors.toSet()));
    }

    /**
     * Saves the person as proposed, except for places that they would join and the actor cannot decide alone.
     * Those wait as requests. Leaving a place needs no approval.
     */
    public Company proposePerson(String id, Employee proposed, String actor, LocalDate date) {
        var before = Optional.ofNullable(employees.get(id));
        var waiting = Stream.concat(proposed.departments().stream().map(d -> new Place(ScopeType.DEPARTMENT, d)),
                        proposed.projects().stream().map(p -> new Place(ScopeType.PROJECT, p)))
                .filter(place -> before.isEmpty() || !before.get().has(place))
                .filter(place -> !decidesAlone(actor, place, date)).toList();
        var departments = new HashSet<>(proposed.departments());
        var projects = new HashSet<>(proposed.projects());
        for (var place : waiting) (place.type() == ScopeType.DEPARTMENT ? departments : projects).remove(place.id());
        var saved = savePerson(id, new Employee(proposed.name(), departments, projects, proposed.roles(), proposed.custom(), proposed.mayGive(), proposed.mayRecord(), proposed.exceptions()));
        return saved.withPending(Stream.concat(saved.pending.stream(), waiting.stream().filter(place -> request(id, place).isEmpty())
                .map(place -> new Pending(id, place, actor))).toList());
    }

    public Optional<Pending> request(String employee, Ask ask) {
        return pending.stream().filter(r -> r.employee().equals(employee) && r.ask().equals(ask)).findFirst();
    }

    /** Asks for an exception. It always waits, even for someone who could approve it, so that every one is answered. */
    public Company requestReading(String employee, String document, LocalDate date) {
        if (allowed(employee, "read", document, date).isPresent()) throw new IllegalArgumentException("You can already read this document");
        return withPending(Stream.concat(pending.stream(), Stream.of(new Pending(employee, new Reading(employee, document), employee))).toList());
    }

    public Company endException(String employee, String document) {
        var remaining = new HashMap<>(find(employees, employee).exceptions());
        if (remaining.remove(document) == null) throw new IllegalStateException("This exception has already ended");
        return savePerson(employee, employees.get(employee).withExceptions(remaining));
    }

    /** The person gets what was asked for, which also settles the request. An exception covers only what stops them today. */
    public Company approve(String employee, Ask ask, LocalDate date) {
        waiting(employee, ask);
        if (ask instanceof Reading reading) {
            var person = find(employees, employee);
            if (allowed(employee, "read", reading.document(), date).isPresent())
                throw new IllegalStateException(person.name() + " can already read this. Decline the request instead");
            var exceptions = new HashMap<>(person.exceptions());
            exceptions.put(reading.document(), obstacles(reading, date));
            return decline(employee, ask).savePerson(employee, person.withExceptions(exceptions));
        }
        return savePerson(employee, find(employees, employee).with(ask));
    }

    public Company decline(String employee, Ask ask) {
        var declined = waiting(employee, ask);
        return withPending(pending.stream().filter(r -> !r.equals(declined)).toList());
    }

    /** Ends the requests to read a document that its requester can read by now, whatever made that possible. */
    Company settled(LocalDate date) {
        var left = pending.stream().filter(r -> !(r.ask() instanceof Reading reading && canRead(reading, date))).toList();
        return left.size() == pending.size() ? this : withPending(left);
    }

    boolean canRead(Reading reading, LocalDate date) { return allowed(reading.employee(), "read", reading.document(), date).isPresent(); }

    private Pending waiting(String employee, Ask ask) {
        return request(employee, ask).orElseThrow(() -> new IllegalStateException("This request is no longer waiting"));
    }

    /** Takes a list, so that asking for the same thing twice is refused instead of ignored. */
    private Company withPending(List<Pending> changed) {
        if (changed.stream().map(r -> List.of(r.employee(), r.ask())).distinct().count() < changed.size())
            throw new IllegalArgumentException("Already requested");
        return new Company(name, departments, projects, roles, attributes, employees, resources, rules, new HashSet<>(changed));
    }

    public Company removePerson(String id) {
        find(employees, id);
        if (resources.values().stream().anyMatch(r -> r.ownerType() == OwnerType.EMPLOYEE && r.owner().equals(id)))
            throw new IllegalStateException("This person owns a document. Give it another owner first");
        var changed = new HashMap<>(employees);
        changed.remove(id);
        return new Company(name, departments, projects, roles, attributes, changed, resources, rules,
                pending.stream().filter(r -> !r.employee().equals(id) && !r.requestedBy().equals(id)).collect(Collectors.toSet()));
    }

    /** Adds the document, or replaces the one with this id. */
    public Company saveDocument(String id, Resource document) {
        var changed = new HashMap<>(resources);
        changed.put(id, document);
        return new Company(name, departments, projects, roles, attributes, employees, changed, rules, pending);
    }

    /** Also removes the policies that name it, like removing a fact. */
    public Company removeDocument(String id) {
        find(resources, id);
        var changed = new HashMap<>(resources);
        changed.remove(id);
        var gone = goneWith(PolicyCheck.Named.DOCUMENT, id);
        return new Company(name, departments, projects, roles, attributes, updated(p -> {
            var exceptions = new HashMap<>(withoutRules(p.exceptions(), gone));
            exceptions.remove(id);
            return exceptions;
        }), changed, rules.stream().filter(r -> !gone.contains(r.id())).toList(), pending.stream().filter(r -> !(r.ask() instanceof Reading reading && reading.document().equals(id))).collect(Collectors.toSet()));
    }

    private Map<String, Employee> updated(Function<Employee, Map<String, Set<String>>> exceptions) {
        return people((id, p) -> p.withExceptions(exceptions.apply(p)));
    }

    /**
     * Replaces the policy with the same id in place, or adds a new one at the end. When its logic changes, exceptions
     * stop covering it, because whoever approved them agreed to bypass something else.
     */
    public Company savePolicy(Rule rule) {
        var changed = new ArrayList<>(rules);
        int index = rules.stream().map(Rule::id).toList().indexOf(rule.id());
        if (index < 0) changed.add(rule);
        else changed.set(index, rule);
        boolean same = index >= 0 && rules.get(index).sameLogic(rule);
        return new Company(name, departments, projects, roles, attributes, same ? employees : updated(p -> withoutRules(p.exceptions(), Set.of(rule.id()))),
                resources, changed, pending);
    }

    /**
     * Adds the fact, or changes the one with this id, and sets who may record it besides administrators. Everyone starts
     * without a record. The type stays, because nothing says what an old value would mean as another type.
     */
    public Company saveFact(String id, AttributeDefinition fact, Set<String> recorders) {
        for (var person : recorders) find(employees, person);
        var old = attributes.get(id);
        if (old != null && (old.type() != fact.type() || !old.itemType().equals(fact.itemType())))
            throw new IllegalArgumentException("A fact keeps its type. Add another fact instead");
        if (attributes.entrySet().stream().anyMatch(e -> !e.getKey().equals(id) && e.getValue().label().equalsIgnoreCase(fact.label())))
            throw new IllegalArgumentException("There is already a fact called “" + fact.label() + "”");
        var changed = new HashMap<>(attributes);
        changed.put(id, fact);
        if (employees.values().stream().map(p -> p.custom().get(id)).anyMatch(value -> value != null && !fact.accepts(value)))
            throw new IllegalStateException("Someone still has a removed choice on record");
        for (var rule : rules) try {
            PolicyCheck.check(rule, changed);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("A policy still uses a removed choice");
        }
        return new Company(name, departments, projects, roles, changed, people((person, p) -> {
            var mayRecord = new HashSet<>(p.mayRecord());
            if (recorders.contains(person)) mayRecord.add(id);
            else mayRecord.remove(id);
            return new Employee(p.name(), p.departments(), p.projects(), p.roles(), p.custom(), p.mayGive(), mayRecord, p.exceptions());
        }), resources, rules, pending);
    }

    /** The policy's name as this person may know it. The name can contain a document that is hidden from them. */
    String nameFor(Rule rule, String employee, LocalDate date) {
        return PolicyText.of(rule, this, known(employee, date)).name();
    }

    /** The policies that name this department, project, document or fact, including the ones that are switched off. */
    List<Rule> rulesNaming(PolicyCheck.Named type, String id) { return rules.stream().filter(r -> PolicyCheck.names(r, type, id)).toList(); }

    /**
     * The policies that go away together with something they name. Those must be switched off first, so removing it
     * never changes what someone may do with anything else.
     */
    private Set<String> goneWith(PolicyCheck.Named type, String id) {
        var naming = rulesNaming(type, id);
        if (naming.stream().anyMatch(Rule::enabled)) throw new IllegalStateException("An active policy still names this " + type.word());
        return naming.stream().map(Rule::id).collect(Collectors.toSet());
    }

    private static Map<String, Set<String>> withoutRules(Map<String, Set<String>> exceptions, Set<String> gone) {
        return exceptions.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, e -> without(e.getValue(), gone)));
    }

    /** Removes the fact, what is recorded for it, and the policies that use it. */
    public Company removeFact(String id) {
        find(attributes, id);
        var gone = goneWith(PolicyCheck.Named.FACT, id);
        var changed = new HashMap<>(attributes);
        changed.remove(id);
        return new Company(name, departments, projects, roles, changed, people((person, p) -> {
            var custom = new HashMap<>(p.custom());
            custom.remove(id);
            return new Employee(p.name(), p.departments(), p.projects(), p.roles(), custom, p.mayGive(), without(p.mayRecord(), Set.of(id)),
                    withoutRules(p.exceptions(), gone));
        }), resources, rules.stream().filter(r -> !gone.contains(r.id())).toList(), pending);
    }

    private static Set<String> without(Set<String> ids, Set<String> gone) {
        return ids.stream().filter(id -> !gone.contains(id)).collect(Collectors.toSet());
    }

    private Map<String, Employee> people(BiFunction<String, Employee, Employee> change) {
        return employees.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, e -> change.apply(e.getKey(), e.getValue())));
    }

    /** Returns a new snapshot with another company name. No decision depends on it. */
    public Company rename(String name) {
        if (name.equals(this.name)) throw new IllegalArgumentException("Nothing would change");
        return new Company(name, departments, projects, roles, attributes, employees, resources, rules, pending);
    }

    /** Adds the department or project, or renames and moves the one with this id. Previews show places by name, so no two share one. */
    public Company savePlace(Place place, String name, Optional<String> parent) {
        if (places().anyMatch(other -> !other.equals(place) && nameOf(other).equalsIgnoreCase(name)))
            throw new IllegalArgumentException("There is already a department or project called “" + name + "”");
        var departments = new HashMap<>(this.departments);
        var projects = new HashMap<>(this.projects);
        if (place.type() == ScopeType.DEPARTMENT) departments.put(place.id(), new Department(name, parent));
        else projects.put(place.id(), new Project(name, parent));
        return new Company(this.name, departments, projects, roles, attributes, employees, resources, rules, pending);
    }

    /** Makes this person a member and the head, without asking anyone. */
    Company putInCharge(String person, Place place) {
        var p = find(employees, person);
        return savePerson(person, (p.has(place) ? p : p.with(place)).with(headOf(place)));
    }

    /**
     * Removes an empty department or project, with its roles, members, requests and the policies that name it. Whatever is
     * inside has to move first, because this could only guess where it belongs. The message names no document, since some can be hidden.
     */
    public Company removePlace(Place place) {
        var name = nameOf(place);
        var inside = Stream.concat(departments.values().stream().filter(d -> d.parent().equals(Optional.of(place.id()))).map(Department::name),
                projects.values().stream().filter(p -> p.department().equals(Optional.of(place.id()))).map(Project::name)).sorted().toList();
        if (place.type() == ScopeType.DEPARTMENT && !inside.isEmpty())
            throw new IllegalStateException("Move or remove " + Company.list(inside) + " first. " + (inside.size() == 1 ? "It is" : "They are") + " part of " + name);
        boolean owns = resources.values().stream().anyMatch(r -> r.owner().equals(place.id()) && r.ownerType().name().equals(place.type().name())
                || place.type() == ScopeType.PROJECT && r.projects().contains(place.id()));
        if (owns) throw new IllegalStateException(name + " still has documents. Move or remove them first");
        var gone = goneWith(PolicyCheck.Named.of(place.type()), place.id());
        var departments = new HashMap<>(this.departments);
        var projects = new HashMap<>(this.projects);
        (place.type() == ScopeType.DEPARTMENT ? departments : projects).remove(place.id());
        return new Company(this.name, departments, projects, roles, attributes, people((id, p) -> new Employee(p.name(),
                place.type() == ScopeType.DEPARTMENT ? without(p.departments(), Set.of(place.id())) : p.departments(),
                place.type() == ScopeType.PROJECT ? without(p.projects(), Set.of(place.id())) : p.projects(),
                p.roles().stream().filter(role -> !concerns(role, place)).toList(), p.custom(), p.mayGive(), p.mayRecord(), withoutRules(p.exceptions(), gone))),
                resources, rules.stream().filter(r -> !gone.contains(r.id())).toList(), pending.stream().filter(r -> !concerns(r.ask(), place)).collect(Collectors.toSet()));
    }

    private static boolean concerns(Ask ask, Place place) {
        return ask.equals(place) || ask instanceof RoleAssignment role && role.type() == place.type() && role.scope().equals(Optional.of(place.id()));
    }

    boolean has(Place place) { return (place.type() == ScopeType.DEPARTMENT ? departments : projects).containsKey(place.id()); }

    /** How many departments sit inside each other. */
    int depth() { return departments.keySet().stream().mapToInt(id -> path(departments, id).size()).max().orElse(0); }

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

    /** Such as "Backend, Kiwi and Sales". */
    static String list(List<String> names) {
        int last = names.size() - 1;
        return last < 1 ? String.join("", names) : String.join(", ", names.subList(0, last)) + " and " + names.get(last);
    }

    private static <T> T find(Map<String, T> records, String id) {
        var found = records.get(id);
        if (found == null) throw new IllegalArgumentException("Unknown id " + id);
        return found;
    }
}
