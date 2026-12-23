package accessgraph.app;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import tools.jackson.databind.JsonNode;
import accessgraph.AuthorizationEngine.Kind;
import accessgraph.AuthorizationEngine.Mode;
import accessgraph.AuthorizationEngine.Result;
import accessgraph.company.AttributeDefinition;
import accessgraph.company.Change;
import accessgraph.company.Company;
import accessgraph.company.Company.*;
import accessgraph.company.CompanyService;
import accessgraph.company.CompanyStore;
import accessgraph.company.PolicyJson;
import accessgraph.company.Preview;

/**
 * The web API. The View-As header names the employee the visitor is acting as. It is not a login.
 * Whoever knows a simulation's random id controls that simulation, and all of its data is fictional.
 */
@RestController
@RequestMapping("/api/simulations")
public class CompanyController {
    private static final String VIEW_AS = "View-As";

    public record Started(UUID simulation) {}
    public record Person(String id, String name) {}
    /** The project is the one to act for, or null. A refused action names one so that its explanation is specific. */
    public record Access(String action, boolean allowed, String project) {}
    public record Document(String id, String name, String type, String sensitivity, List<Access> access) {}
    /** The scope is null for a role that covers the whole company. */
    public record RoleView(String role, String scope) {}
    /** The value is null when it was never recorded, which differs from false. */
    public record AttributeView(String label, Object value) {}
    public record Profile(String name, List<String> departments, List<String> projects, List<RoleView> roles,
                          List<AttributeView> attributes) {}
    /** The role is needed only for assigning roles, and the place only for approving members. */
    public record Question(String employee, String action, String resource, String project, String role, Place place, Mode mode) {}
    /** The type says which change this is. A field that belongs to another type is an error. */
    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
    @JsonSubTypes({
        @JsonSubTypes.Type(value = MoveBody.class, name = "move_department"),
        @JsonSubTypes.Type(value = AssignBody.class, name = "assign_role"),
        @JsonSubTypes.Type(value = RemoveBody.class, name = "remove_role"),
        @JsonSubTypes.Type(value = DelegateBody.class, name = "delegate_roles"),
        @JsonSubTypes.Type(value = PolicyBody.class, name = "save_policy"),
        @JsonSubTypes.Type(value = EnableBody.class, name = "enable_policy"),
        @JsonSubTypes.Type(value = PersonBody.class, name = "save_person"),
        @JsonSubTypes.Type(value = ApproveBody.class, name = "approve_join"),
        @JsonSubTypes.Type(value = DeclineBody.class, name = "decline_join"),
        @JsonSubTypes.Type(value = RemovePersonBody.class, name = "remove_person"),
        @JsonSubTypes.Type(value = DocumentBody.class, name = "save_document"),
        @JsonSubTypes.Type(value = RemoveDocumentBody.class, name = "remove_document")})
    public sealed interface ChangeBody { Change toChange(); }

    public record MoveBody(String department, String parent) implements ChangeBody {
        public Change toChange() {
            needs(department, "department");
            return new Change.MoveDepartment(department, Optional.ofNullable(parent));
        }
    }

    public record AssignBody(String employee, String role, ScopeType scopeType, String scope) implements ChangeBody {
        public Change toChange() { return new Change.AssignRole(employee, assignment(employee, role, scopeType, scope)); }
    }

    public record RemoveBody(String employee, String role, ScopeType scopeType, String scope) implements ChangeBody {
        public Change toChange() { return new Change.RemoveRole(employee, assignment(employee, role, scopeType, scope)); }
    }

    /** The complete list of roles that holders of this role may give out. It replaces the current one. */
    public record DelegateBody(String role, List<String> assignable) implements ChangeBody {
        public Change toChange() {
            needs(role, "role");
            return new Change.DelegateRoles(role, ids(assignable, "assignable"));
        }
    }

    public record PolicyBody(String id, String name, Kind kind, Boolean enabled, JsonNode applies, JsonNode condition)
            implements ChangeBody {
        public Change toChange() {
            needs(id, "id");
            needs(name, "name");
            needs(kind, "kind");
            needs(enabled, "enabled");
            needs(applies, "applies");
            needs(condition, "condition");
            return new Change.SavePolicy(new Rule(id, name, kind, enabled,
                    PolicyJson.read(applies, id + ".applies"), PolicyJson.read(condition, id + ".condition")));
        }
    }

    public record EnableBody(String policy, Boolean enabled) implements ChangeBody {
        public Change toChange() {
            needs(policy, "policy");
            needs(enabled, "enabled");
            return new Change.EnablePolicy(policy, enabled);
        }
    }

    /** Leave out the person to add someone. */
    public record PersonBody(String person, String name, List<String> departments, List<String> projects, JsonNode attributes)
            implements ChangeBody {
        public Change toChange() {
            needs(name, "name");
            needs(attributes, "attributes");
            return new Change.SavePerson(Optional.ofNullable(person), name, ids(departments, "departments"),
                    ids(projects, "projects"), attributes);
        }
    }

    public record ApproveBody(String employee, ScopeType placeType, String place) implements ChangeBody {
        public Change toChange() { return new Change.ApproveJoin(employee, joins(employee, placeType, place)); }
    }

    public record DeclineBody(String employee, ScopeType placeType, String place) implements ChangeBody {
        public Change toChange() { return new Change.DeclineJoin(employee, joins(employee, placeType, place)); }
    }

    public record RemovePersonBody(String person) implements ChangeBody {
        public Change toChange() {
            needs(person, "person");
            return new Change.RemovePerson(person);
        }
    }

    /** Leave out the document to add one. */
    public record DocumentBody(String document, String name, String documentType, String sensitivity, OwnerType ownerType,
                               String owner, List<String> projects) implements ChangeBody {
        public Change toChange() {
            needs(name, "name");
            needs(documentType, "documentType");
            needs(sensitivity, "sensitivity");
            needs(ownerType, "ownerType");
            needs(owner, "owner");
            return new Change.SaveDocument(Optional.ofNullable(document), name, documentType, sensitivity, ownerType, owner,
                    ids(projects, "projects"));
        }
    }

    public record RemoveDocumentBody(String document) implements ChangeBody {
        public Change toChange() {
            needs(document, "document");
            return new Change.RemoveDocument(document);
        }
    }

    public record Confirmation(ChangeBody change, String token) {}
    /**
     * A request that this person can answer or made themselves. It waits for any one of the approvers, or for an
     * administrator when there are none.
     */
    public record JoinView(String employee, String name, ScopeType placeType, String place, String placeName, String requestedBy,
                           List<String> approvers, boolean canApprove, boolean canTakeBack) {}
    public record PolicyView(String id, String name, Kind kind, boolean enabled) {}
    /** Roles need the right to assign them. Everything after them needs the right to edit people. */
    public record PersonDetails(String name, List<RoleAssignment> roles, Set<String> departments, Set<String> projects,
                                Map<String, Object> attributes) {}
    /**
     * What the administration screens need. A part is null when this person may not use it.
     * Assignable roles are the ones this person may give out. Delegations say the same for the holders of each role.
     */
    public record Administration(Map<String, Department> departments, Map<String, Project> projects, Map<String, String> roles,
                                 Map<String, PersonDetails> people, Map<String, AttributeDefinition> attributes,
                                 Map<String, Resource> documents, List<String> documentTypes, List<String> sensitivities,
                                 List<PolicyView> policies, List<String> assignableRoles, Map<String, Set<String>> delegations,
                                 List<JoinView> requests) {}
    public record Problem(String message, Result explanation) {}

    private final CompanyStore store;
    private final CompanyService service;

    CompanyController(CompanyStore store, CompanyService service) {
        this.store = store;
        this.service = service;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Started start() { return new Started(service.start()); }

    @PostMapping("/{simulation}/reset")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void reset(@PathVariable UUID simulation) { service.reset(simulation); }

    /** The choices for View As. Open to everyone, so a visitor can always switch back. */
    @GetMapping("/{simulation}/people")
    List<Person> people(@PathVariable UUID simulation) {
        return new TreeMap<>(store.load(simulation).employees()).entrySet().stream()
                .map(e -> new Person(e.getKey(), e.getValue().name())).toList();
    }

    /** What this person can administer. The interface shows only these controls. */
    @GetMapping("/{simulation}/permissions")
    List<String> permissions(@PathVariable UUID simulation, @RequestHeader(VIEW_AS) String actor) {
        var company = store.load(simulation);
        return Company.ADMINISTRATIVE_ACTIONS.stream().sorted()
                .filter(action -> company.mayAdminister(actor, action, LocalDate.now())).toList();
    }

    /** What the company records about this person. Everyone can see their own. */
    @GetMapping("/{simulation}/profile")
    Profile profile(@PathVariable UUID simulation, @RequestHeader(VIEW_AS) String actor) {
        var company = store.load(simulation);
        var person = company.employees().get(actor);
        if (person == null) throw new IllegalArgumentException("Unknown id " + actor);
        return new Profile(person.name(),
                person.departments().stream().map(id -> company.departments().get(id).name()).sorted().toList(),
                person.projects().stream().map(id -> company.projects().get(id).name()).sorted().toList(),
                person.roles().stream().map(role -> new RoleView(company.roles().get(role.role()).name(), switch (role.type()) {
                    case COMPANY -> null;
                    case DEPARTMENT -> company.departments().get(role.scope().orElseThrow()).name();
                    case PROJECT -> company.projects().get(role.scope().orElseThrow()).name();
                })).toList(),
                new TreeMap<>(company.attributes()).entrySet().stream()
                        .map(e -> new AttributeView(e.getValue().label(), person.custom().get(e.getKey()))).toList());
    }

    /** The documents this person can see and what they can do with each. Hidden ones are not mentioned or counted. */
    @GetMapping("/{simulation}/documents")
    List<Document> documents(@PathVariable UUID simulation, @RequestHeader(VIEW_AS) String actor) {
        var company = store.load(simulation);
        var documents = new ArrayList<Document>();
        new TreeMap<>(company.resources()).forEach((id, resource) -> {
            if (!company.canSee(actor, id, LocalDate.now())) return;
            var access = Company.DOCUMENT_USES.stream().map(action -> company.allowed(actor, action, id, LocalDate.now())
                    .map(request -> new Access(action, true, request.project().orElse(null)))
                    .orElseGet(() -> new Access(action, false, resource.projects().stream().sorted().findFirst().orElse(null)))).toList();
            documents.add(new Document(id, resource.name(), resource.type(), resource.sensitivity(), access));
        });
        return documents;
    }

    /** Explains one decision. People can ask about themselves. Asking about others needs permission. */
    @PostMapping("/{simulation}/decisions")
    Result decide(@PathVariable UUID simulation, @RequestHeader(VIEW_AS) String actor, @RequestBody Question question) {
        var company = store.load(simulation);
        needs(question.employee(), "employee");
        needs(question.action(), "action");
        if (!question.employee().equals(actor)) CompanyService.require(company, actor, "inspect_access");
        // A hidden document gets the same answer as one that does not exist, or asking would reveal it.
        else if (question.resource() != null && !company.canSee(actor, question.resource(), LocalDate.now())
                && !company.mayAdminister(actor, "inspect_access", LocalDate.now()))
            throw new IllegalArgumentException("Unknown id " + question.resource());
        return company.decide(new Request(question.employee(), question.action(), Optional.ofNullable(question.resource()),
                Optional.ofNullable(question.project()), Optional.ofNullable(question.role()),
                Optional.ofNullable(question.place()), LocalDate.now()), question.mode() == null ? Mode.EXPLAIN : question.mode());
    }

    /** Only what this person needs for the changes they may make. Names of hidden documents are never included. */
    @GetMapping("/{simulation}/administration")
    Administration administration(@PathVariable UUID simulation, @RequestHeader(VIEW_AS) String actor) {
        var company = store.load(simulation);
        var today = LocalDate.now();
        var allowed = Company.ADMINISTRATIVE_ACTIONS.stream().filter(a -> company.mayAdminister(actor, a, today)).toList();
        // Someone with no rights at all gets the usual refusal and explanation.
        if (allowed.isEmpty()) CompanyService.require(company, actor, "inspect_access");
        boolean roles = allowed.contains("assign_roles"), people = allowed.contains("edit_people");
        var details = new TreeMap<String, PersonDetails>();
        company.employees().forEach((id, e) -> details.put(id, new PersonDetails(e.name(), roles ? e.roles() : null,
                people ? e.departments() : null, people ? e.projects() : null, people ? e.custom() : null)));
        var documents = new TreeMap<>(company.resources());
        documents.keySet().removeIf(id -> !allowed.contains("inspect_access") && !company.canSee(actor, id, today));
        boolean policies = allowed.contains("edit_policies");
        var names = new TreeMap<String, String>();
        var delegations = new TreeMap<String, Set<String>>();
        company.roles().forEach((id, role) -> {
            names.put(id, role.name());
            if (!id.equals(Company.ADMINISTRATOR)) delegations.put(id, role.assignable());
        });
        var requests = company.joinRequests().stream().map(r -> new JoinView(r.employee(), company.employees().get(r.employee()).name(),
                        r.place().type(), r.place().id(), company.nameOf(r.place()), company.employees().get(r.requestedBy()).name(),
                        company.approvers(r.place(), today).stream().map(id -> company.employees().get(id).name()).toList(),
                        company.mayApprove(actor, r.place(), today), r.requestedBy().equals(actor)))
                .filter(r -> r.canApprove() || r.canTakeBack())
                .sorted(Comparator.comparing(JoinView::name).thenComparing(JoinView::placeName).thenComparing(JoinView::employee)).toList();
        // Someone who only answers requests needs none of the lists that fill the forms.
        if (allowed.equals(List.of(Company.APPROVE_MEMBERS))) return new Administration(Map.of(), Map.of(), Map.of(), Map.of(),
                null, null, List.of(), List.of(), null, List.of(), null, requests);
        return new Administration(company.departments(), company.projects(), names, details,
                people ? company.attributes() : null, allowed.contains("edit_documents") ? documents : null,
                Company.DOCUMENT_TYPES, Company.SENSITIVITIES, !policies ? null
                        : company.rules().stream().map(r -> new PolicyView(r.id(), r.name(), r.kind(), r.enabled())).toList(),
                company.assignableRoles(actor, today), policies ? delegations : null, requests);
    }

    /** Shows who would gain or lose access. Saves nothing. */
    @PostMapping("/{simulation}/changes/preview")
    Preview preview(@PathVariable UUID simulation, @RequestHeader(VIEW_AS) String actor, @RequestBody ChangeBody change) {
        return service.preview(simulation, actor, change.toChange());
    }

    /** The only way to change a company. It needs the token from a preview of the same change. */
    @PostMapping("/{simulation}/changes")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void confirm(@PathVariable UUID simulation, @RequestHeader(VIEW_AS) String actor, @RequestBody Confirmation body) {
        needs(body.change(), "change");
        needs(body.token(), "token");
        service.confirm(simulation, actor, body.change().toChange(), body.token());
    }

    private static RoleAssignment assignment(String employee, String role, ScopeType type, String scope) {
        needs(employee, "employee");
        needs(role, "role");
        needs(type, "scopeType");
        return new RoleAssignment(role, type, Optional.ofNullable(scope));
    }

    private static Place joins(String employee, ScopeType type, String place) {
        needs(employee, "employee");
        needs(type, "placeType");
        needs(place, "place");
        return new Place(type, place);
    }

    private static List<String> ids(List<String> values, String field) {
        needs(values, field);
        for (var value : values) needs(value, field);
        return values;
    }

    private static void needs(Object value, String field) {
        if (value == null) throw new IllegalArgumentException("Missing " + field);
    }

    @ExceptionHandler
    @ResponseStatus(HttpStatus.FORBIDDEN)
    Problem denied(CompanyService.AccessDenied e) { return new Problem(e.getMessage(), e.result()); }

    @ExceptionHandler
    @ResponseStatus(HttpStatus.NOT_FOUND)
    Problem missing(NoSuchElementException e) { return new Problem(e.getMessage(), null); }

    @ExceptionHandler
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    Problem invalid(IllegalArgumentException e) { return new Problem(e.getMessage(), null); }

    @ExceptionHandler
    @ResponseStatus(HttpStatus.CONFLICT)
    Problem conflict(IllegalStateException e) { return new Problem(e.getMessage(), null); }
}
