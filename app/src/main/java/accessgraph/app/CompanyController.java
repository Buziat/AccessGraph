package accessgraph.app;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Predicate;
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
import accessgraph.AuthorizationEngine.Truth;
import accessgraph.Facts;
import accessgraph.company.AccessMap;
import accessgraph.company.AccessReport;
import accessgraph.company.AttributeDefinition;
import accessgraph.company.Change;
import accessgraph.company.Company;
import accessgraph.company.Company.*;
import accessgraph.company.CompanyService;
import accessgraph.company.CompanyStore;
import accessgraph.company.Explanation;
import accessgraph.company.History;
import accessgraph.company.PolicyJson;
import accessgraph.company.PolicySentence;
import accessgraph.company.PolicyText;
import accessgraph.company.Preview;

/**
 * The web API. The View-As header names the employee the visitor is acting as. It is not a login.
 * Whoever knows a simulation's random id controls that simulation, and all of its data is fictional. The header can also
 * name the visitor themselves, who may change everything.
 */
@RestController
@RequestMapping("/api/simulations")
public class CompanyController {
    private static final String VIEW_AS = "View-As";

    public record Started(UUID simulation) {}
    public record Person(String id, String name) {}
    /** The head is the manager of that department or the lead of that project. */
    public record ChartRole(String name, ScopeType type, String scope, boolean head) {}
    public record ChartPerson(String id, String name, Set<String> departments, Set<String> projects, List<ChartRole> roles) {}
    /** Counts only the policies that are switched on. */
    public record Chart(String name, Map<String, Department> departments, Map<String, Project> projects, List<ChartPerson> people, int documents, int policies) {}
    /** The request is the one this person made to read it and nobody has answered yet, or null. */
    public record Document(String id, String name, String type, String sensitivity, List<Access> access, PendingView request) {}
    /** An exception in effect, with the required rules it goes past. */
    public record ExceptionView(String employee, String name, String document, String documentName, List<String> bypassed) {}
    /** The scope is null for a role that covers the whole company. */
    public record RoleView(String role, String scope) {}
    /** The value is null when it was never recorded, which differs from false. */
    public record AttributeView(String label, Object value) {}
    public record Profile(String name, List<String> departments, List<String> projects, List<RoleView> roles,
                          List<AttributeView> attributes) {}
    /** The role is needed only for assigning roles, the place for approving members, the assignment
     *  for approving roles and the fact for recording something about a person. */
    public record Question(String employee, String action, String resource, String project, String role, Place place,
                           RoleAssignment assignment, String fact, Mode mode) {}
    /** The type says which change this is. A field that belongs to another type is an error. */
    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
    @JsonSubTypes({
        @JsonSubTypes.Type(value = RenameBody.class, name = "rename_company"),
        @JsonSubTypes.Type(value = PlaceBody.class, name = "save_place"),
        @JsonSubTypes.Type(value = RemovePlaceBody.class, name = "remove_place"),
        @JsonSubTypes.Type(value = AssignBody.class, name = "assign_role"),
        @JsonSubTypes.Type(value = RemoveBody.class, name = "remove_role"),
        @JsonSubTypes.Type(value = GivingBody.class, name = "set_giving"),
        @JsonSubTypes.Type(value = WriteBody.class, name = "write_policy"),
        @JsonSubTypes.Type(value = PolicyBody.class, name = "save_policy"),
        @JsonSubTypes.Type(value = EnableBody.class, name = "enable_policy"),
        @JsonSubTypes.Type(value = PersonBody.class, name = "save_person"),
        @JsonSubTypes.Type(value = ApproveBody.class, name = "approve"),
        @JsonSubTypes.Type(value = DeclineBody.class, name = "decline"),
        @JsonSubTypes.Type(value = AskBody.class, name = "request_access"),
        @JsonSubTypes.Type(value = EndBody.class, name = "end_exception"),
        @JsonSubTypes.Type(value = FactBody.class, name = "save_fact"),
        @JsonSubTypes.Type(value = RemoveFactBody.class, name = "remove_fact"),
        @JsonSubTypes.Type(value = RemovePersonBody.class, name = "remove_person"),
        @JsonSubTypes.Type(value = DocumentBody.class, name = "save_document"),
        @JsonSubTypes.Type(value = RemoveDocumentBody.class, name = "remove_document")})
    public sealed interface ChangeBody { Change toChange(); }

    public record RenameBody(String name) implements ChangeBody {
        public Change toChange() {
            needs(name, "name");
            return new Change.RenameCompany(name);
        }
    }

    /** Leave out the place to add one, which also needs a head. The parent is the department it is part of, or null. */
    public record PlaceBody(ScopeType placeType, String place, String name, String parent, String head) implements ChangeBody {
        public Change toChange() {
            needs(placeType, "placeType");
            needs(name, "name");
            return new Change.SavePlace(placeType, Optional.ofNullable(place), name, Optional.ofNullable(parent), Optional.ofNullable(head));
        }
    }

    public record RemovePlaceBody(ScopeType placeType, String place) implements ChangeBody {
        public Change toChange() {
            needs(placeType, "placeType");
            needs(place, "place");
            return new Change.RemovePlace(new Place(placeType, place));
        }
    }

    public record AssignBody(String employee, String role, ScopeType scopeType, String scope) implements ChangeBody {
        public Change toChange() { return new Change.AssignRole(employee, assignment(employee, role, scopeType, scope)); }
    }

    public record RemoveBody(String employee, String role, ScopeType scopeType, String scope) implements ChangeBody {
        public Change toChange() { return new Change.RemoveRole(employee, assignment(employee, role, scopeType, scope)); }
    }

    /** The complete list of roles that this person may give out. It replaces the current one. */
    public record GivingBody(String employee, List<String> roles) implements ChangeBody {
        public Change toChange() {
            needs(employee, "employee");
            return new Change.SetGiving(employee, ids(roles, "roles"));
        }
    }

    /** A policy written by filling in the blanks. PolicyBody takes any logic instead. */
    public record WriteBody(boolean only, PolicySentence.Who who, List<String> actions, PolicySentence.Documents documents) implements ChangeBody {
        public Change toChange() { return new Change.WritePolicy(new PolicySentence(only, who, actions, documents)); }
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

    /** Leave out the person to add someone. The attributes name only the ones that change, and null clears one. */
    public record PersonBody(String person, String name, List<String> departments, List<String> projects, JsonNode attributes)
            implements ChangeBody {
        public Change toChange() {
            needs(name, "name");
            needs(attributes, "attributes");
            return new Change.SavePerson(Optional.ofNullable(person), name, ids(departments, "departments"),
                    ids(projects, "projects"), attributes);
        }
    }

    /** The person viewing asks for themselves. */
    public record AskBody(String document) implements ChangeBody {
        public Change toChange() {
            needs(document, "document");
            return new Change.RequestAccess(document);
        }
    }

    public record EndBody(String employee, String document) implements ChangeBody {
        public Change toChange() {
            needs(employee, "employee");
            needs(document, "document");
            return new Change.EndException(employee, document);
        }
    }

    /** With a document, the request is about reading it. Otherwise, without a role, it is about joining the scope. */
    public record ApproveBody(String employee, String role, ScopeType scopeType, String scope, String document) implements ChangeBody {
        public Change toChange() { return new Change.Approve(employee, ask(employee, role, scopeType, scope, document)); }
    }

    public record DeclineBody(String employee, String role, ScopeType scopeType, String scope, String document) implements ChangeBody {
        public Change toChange() { return new Change.Decline(employee, ask(employee, role, scopeType, scope, document)); }
    }

    /** Leave out the fact to add one. The options are the choices, and empty for any other type. */
    public record FactBody(String fact, String label, AttributeDefinition.Type valueType, List<String> options, List<String> recorders) implements ChangeBody {
        public Change toChange() {
            needs(label, "label");
            needs(valueType, "valueType");
            return new Change.SaveFact(Optional.ofNullable(fact), label, valueType, ids(options, "options"), ids(recorders, "recorders"));
        }
    }

    public record RemoveFactBody(String fact) implements ChangeBody {
        public Change toChange() {
            needs(fact, "fact");
            return new Change.RemoveFact(fact);
        }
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

    /** The nonce and the token come from the preview. Only an addition has a nonce. */
    public record Confirmation(ChangeBody change, UUID nonce, String token) {}
    /**
     * A request that this person can answer or made themselves. It waits for any one of the approvers, or for an
     * administrator when there are none. Someone who is not an approver and can answer anyway would be stepping in.
     * Needless means that the person can read the document by now. Hidden means that it is about a document that this
     * viewer can no longer see, so nothing else is said about it.
     */
    public record PendingView(String employee, String role, ScopeType scopeType, String scope, String document, List<String> bypassed, String text, String requestedBy,
                              List<String> approvers, boolean canApprove, boolean steppingIn, boolean canTakeBack, boolean needless, boolean hidden) {}
    /**
     * An entry about a role or a right is in effect until that role or right is taken away. Only the latest one counts.
     * Undoing it takes the right to give out that role.
     */
    public record EventView(Instant at, String actor, String askedBy, List<String> steppedInFor, History.Kind kind, String text,
                            String person, String role, ScopeType scopeType, String scope, boolean inEffect, boolean canUndo) {}
    /** What a policy is about. One that covers using documents counts as that, whatever else it covers. */
    public enum About { SEE, USE, COMPANY }
    public record PolicyView(String id, boolean enabled, About about, PolicyText text) {
        static PolicyView of(Rule rule, PolicyText text) {
            // Knowing only the action, a policy that could still apply to it has an open result.
            Predicate<String> covers = action -> rule.applies().evaluate(new Facts(Map.of("request.action", action))) != Truth.FALSE;
            return new PolicyView(rule.id(), rule.enabled(), Company.DOCUMENT_USES.stream().anyMatch(covers) ? About.USE
                    : covers.test(Company.DISCOVER) ? About.SEE : About.COMPANY, text);
        }
    }
    /**
     * The roles, and the ones they may give out, need the right to assign roles. The facts they may record need the
     * right to define facts. The attributes are only the ones that the viewer may record. The rest needs the right to
     * edit people or to record something about them.
     */
    public record PersonDetails(String name, List<RoleAssignment> roles, Set<String> mayGive, Set<String> mayRecord, Set<String> departments, Set<String> projects,
                                Map<String, Object> attributes) {}
    /**
     * What the administration screens need. A part is null when this person may not use it. The document names are the
     * choices for a policy.
     * Assignable roles are the ones this person may give out, and recordable facts the ones they may record. The attributes
     * are the facts that they can use on some screen.
     */
    public record Administration(String name, Map<String, Department> departments, Map<String, Project> projects, Map<String, String> roles,
                                 Map<String, PersonDetails> people, Map<String, AttributeDefinition> attributes,
                                 Map<String, Resource> documents, List<String> documentTypes, List<String> sensitivities,
                                 List<PolicyView> policies, Map<String, String> documentNames, List<String> assignableRoles, List<String> recordableFacts,
                                 List<PendingView> requests, List<ExceptionView> exceptions) {}
    /**
     * Everything an employee's page or Edit company opens with. The profile is null for the visitor and for someone who
     * no longer exists. The administration is null for someone who can change nothing.
     */
    public record Workspace(List<Person> people, Profile profile, List<String> permissions, List<Document> documents, Administration company) {}
    public record Problem(String message, Explanation explanation) {}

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

    /**
     * The whole company at a glance, for the opening screen. That screen is for the visitor, who controls the simulation
     * and stands outside the company, so it needs no permission. It counts the documents and never names them.
     */
    @GetMapping("/{simulation}/chart")
    Chart chart(@PathVariable UUID simulation) {
        var company = store.load(simulation);
        return new Chart(company.name(), company.departments(), company.projects(), new TreeMap<>(company.employees()).entrySet().stream()
                .map(e -> new ChartPerson(e.getKey(), e.getValue().name(), e.getValue().departments(), e.getValue().projects(), e.getValue().roles().stream()
                        .map(r -> new ChartRole(company.roles().get(r.role()), r.type(), r.scope().orElse(null), Company.isHead(r))).toList())).toList(),
                company.resources().size(), (int) company.rules().stream().filter(Rule::enabled).count());
    }

    /** The choices for View As. Open to everyone, so a visitor can always switch back. */
    @GetMapping("/{simulation}/people")
    List<Person> people(@PathVariable UUID simulation) {
        store.touch(simulation);
        return people(store.load(simulation));
    }

    private static List<Person> people(Company company) {
        return new TreeMap<>(company.employees()).entrySet().stream().map(e -> new Person(e.getKey(), e.getValue().name())).toList();
    }

    /** One page needs all of this. Loading the company once is faster than once per part, and the parts always belong together. */
    @GetMapping("/{simulation}/workspace")
    Workspace workspace(@PathVariable UUID simulation, @RequestHeader(VIEW_AS) String actor) {
        store.touch(simulation);
        var company = store.load(simulation);
        boolean visitor = actor.equals(Company.VISITOR);
        if (!visitor && !company.employees().containsKey(actor)) return new Workspace(people(company), null, List.of(), List.of(), null);
        var permissions = permissions(company, actor);
        return new Workspace(people(company), visitor ? null : profile(company, actor), permissions, visitor ? List.of() : documents(company, actor),
                // Neither of these changes anything on its own, so they need none of this.
                Set.of("inspect_access", Company.BYPASS_RULES).containsAll(permissions) && !asked(company, actor) ? null : administration(company, actor));
    }

    /** Whether this person waits for an answer. They can always take the request back, whatever rights they lost since. */
    private static boolean asked(Company company, String actor) { return company.pending().stream().anyMatch(r -> r.requestedBy().equals(actor)); }

    /** What this person can administer. The interface shows only these controls. */
    @GetMapping("/{simulation}/permissions")
    List<String> permissions(@PathVariable UUID simulation, @RequestHeader(VIEW_AS) String actor) { return permissions(store.load(simulation), actor); }

    private static List<String> permissions(Company company, String actor) {
        return Company.ADMINISTRATIVE_ACTIONS.stream().sorted()
                .filter(action -> company.mayAdminister(actor, action, LocalDate.now())).toList();
    }

    /** What the company records about this person. Everyone can see their own. */
    @GetMapping("/{simulation}/profile")
    Profile profile(@PathVariable UUID simulation, @RequestHeader(VIEW_AS) String actor) { return profile(store.load(simulation), actor); }

    private static Profile profile(Company company, String actor) {
        var person = company.employees().get(actor);
        if (person == null) throw new IllegalArgumentException("Unknown id " + actor);
        return new Profile(person.name(),
                person.departments().stream().map(id -> company.departments().get(id).name()).sorted().toList(),
                person.projects().stream().map(id -> company.projects().get(id).name()).sorted().toList(),
                person.roles().stream().map(role -> new RoleView(company.roles().get(role.role()), switch (role.type()) {
                    case COMPANY -> null;
                    case DEPARTMENT -> company.departments().get(role.scope().orElseThrow()).name();
                    case PROJECT -> company.projects().get(role.scope().orElseThrow()).name();
                })).toList(),
                new TreeMap<>(company.attributes()).entrySet().stream()
                        .map(e -> new AttributeView(e.getValue().label(), person.custom().get(e.getKey()))).toList());
    }

    /** The documents this person can see and what they can do with each. Hidden ones are not mentioned or counted. */
    @GetMapping("/{simulation}/documents")
    List<Document> documents(@PathVariable UUID simulation, @RequestHeader(VIEW_AS) String actor) { return documents(store.load(simulation), actor); }

    private static List<Document> documents(Company company, String actor) {
        works(company, actor, actor);
        var documents = new ArrayList<Document>();
        new TreeMap<>(company.resources()).forEach((id, resource) -> {
            if (!company.canSee(actor, id, LocalDate.now())) return;
            documents.add(new Document(id, resource.name(), resource.type(), resource.sensitivity(), company.uses(actor, id, LocalDate.now()),
                    company.request(actor, new Reading(actor, id)).map(r -> view(company, actor, r, LocalDate.now())).orElse(null)));
        });
        return documents;
    }

    /** Explains one decision. People can ask about themselves. Asking about others needs permission. */
    @PostMapping("/{simulation}/decisions")
    Explanation decide(@PathVariable UUID simulation, @RequestHeader(VIEW_AS) String actor, @RequestBody Question question) {
        var company = store.load(simulation);
        needs(question.employee(), "employee");
        needs(question.action(), "action");
        works(company, question.employee(), actor);
        if (!question.employee().equals(actor)) CompanyService.require(company, actor, "inspect_access");
        // A hidden document gets the same answer as one that does not exist, or asking would reveal it.
        else if (question.resource() != null && !company.canSee(actor, question.resource(), LocalDate.now())
                && !company.mayAdminister(actor, "inspect_access", LocalDate.now()))
            throw new IllegalArgumentException("Unknown id " + question.resource());
        var request = new Request(question.employee(), question.action(), Optional.ofNullable(question.resource()),
                Optional.ofNullable(question.project()), Optional.ofNullable(question.role()),
                Optional.<Ask>ofNullable(question.place()).or(() -> Optional.ofNullable(question.assignment())),
                Optional.ofNullable(question.fact()), LocalDate.now());
        var result = company.decide(request, question.mode() == null ? Mode.EXPLAIN : question.mode());
        return Explanation.of(company, request, result, actor, LocalDate.now());
    }

    /** The links from a person to each document they can see. Everyone can see their own. Seeing someone else's needs permission. */
    @GetMapping("/{simulation}/map/{employee}")
    AccessMap map(@PathVariable UUID simulation, @RequestHeader(VIEW_AS) String actor, @PathVariable String employee) {
        var company = store.load(simulation);
        if (!employee.equals(actor)) CompanyService.require(company, actor, "inspect_access");
        return AccessMap.of(company, employee, actor, LocalDate.now());
    }

    /** Only what this person needs for the changes they may make. Names of hidden documents are never included. */
    @GetMapping("/{simulation}/administration")
    Administration administration(@PathVariable UUID simulation, @RequestHeader(VIEW_AS) String actor) { return administration(store.load(simulation), actor); }

    private static Administration administration(Company company, String actor) {
        var today = LocalDate.now();
        var allowed = Company.ADMINISTRATIVE_ACTIONS.stream().filter(a -> company.mayAdminister(actor, a, today)).toList();
        // Someone with no rights at all gets the usual refusal and explanation, or only their own requests.
        if (allowed.isEmpty() && !asked(company, actor)) CompanyService.require(company, actor, "inspect_access");
        boolean roles = allowed.contains("assign_roles"), people = allowed.contains("edit_people") || allowed.contains(Company.EDIT_ATTRIBUTES);
        boolean facts = allowed.contains(Company.DEFINE_FACTS);
        var recordable = company.recordableFacts(actor, today);
        var details = new TreeMap<String, PersonDetails>();
        company.employees().forEach((id, e) -> {
            var custom = new TreeMap<>(e.custom());
            custom.keySet().retainAll(recordable);
            details.put(id, new PersonDetails(e.name(), roles ? e.roles() : null, roles ? e.mayGive() : null, facts ? e.mayRecord() : null,
                    people ? e.departments() : null, people ? e.projects() : null, people ? custom : null));
        });
        var documents = new TreeMap<>(company.resources());
        documents.keySet().removeIf(id -> !allowed.contains("inspect_access") && !company.canSee(actor, id, today));
        var requests = company.pending().stream().map(r -> view(company, actor, r, today)).filter(r -> r.canApprove() || r.canTakeBack())
                .sorted(Comparator.comparing(PendingView::steppingIn).thenComparing(PendingView::text).thenComparing(PendingView::employee)).toList();
        // Someone who only answers requests needs none of the lists that fill the forms.
        var exceptions = exceptions(company, actor, today).stream().filter(e -> company.oversees(actor, e.document(), today)).toList();
        if (Set.of(Company.APPROVE_MEMBERS, Company.APPROVE_ROLES, Company.APPROVE_ACCESS, Company.BYPASS_RULES, "inspect_access").containsAll(allowed)) return new Administration(company.name(), Map.of(), Map.of(), Map.of(), Map.of(),
                null, null, List.of(), List.of(), null, null, List.of(), List.of(), requests, exceptions);
        boolean policies = allowed.contains("edit_policies");
        var attributes = new TreeMap<>(company.attributes());
        if (!policies && !facts) attributes.keySet().retainAll(recordable);
        var names = new TreeMap<String, String>();
        documents.forEach((id, document) -> names.put(id, document.name()));
        return new Administration(company.name(), company.departments(), company.projects(), company.roles(), details,
                people || policies || facts ? attributes : null, allowed.contains("edit_documents") ? documents : null,
                Company.DOCUMENT_TYPES, Company.SENSITIVITIES, !policies ? null
                        : company.rules().stream().map(r -> PolicyView.of(r, PolicyText.of(r, company, documents.keySet()))).toList(),
                policies ? names : null,
                company.assignableRoles(actor, today), recordable, requests, exceptions);
    }

    private static List<ExceptionView> exceptions(Company company, String actor, LocalDate date) {
        var found = new ArrayList<ExceptionView>();
        new TreeMap<>(company.employees()).forEach((id, person) -> new TreeMap<>(person.exceptions()).forEach((document, rules) ->
                found.add(new ExceptionView(id, person.name(), document, company.resources().get(document).name(), company.ruleNames(rules, actor, date)))));
        return found;
    }

    private static PendingView view(Company company, String actor, Pending request, LocalDate date) {
        // The name could have changed since, and the rules and approvers could say what the document is.
        if (request.ask() instanceof Reading(var employee, var document) && !company.canSee(actor, document, date) && !company.mayAdminister(actor, "inspect_access", date))
            return new PendingView(employee, null, null, null, document, List.of(), company.nameOf(employee) + " reading a document that is hidden from you now",
                    company.nameOf(request.requestedBy()), List.of(), false, false, request.requestedBy().equals(actor), false, true);
        var approvers = company.approvers(request.ask(), date);
        boolean canApprove = company.mayApprove(actor, request.ask(), date);
        var role = request.ask() instanceof RoleAssignment r ? r : null;
        var place = request.ask() instanceof Place p ? p : null;
        var reading = request.ask() instanceof Reading r ? r : null;
        return new PendingView(request.employee(), role == null ? null : role.role(), role != null ? role.type() : place != null ? place.type() : null,
                role != null ? role.scope().orElse(null) : place != null ? place.id() : null, reading == null ? null : reading.document(),
                reading == null ? List.of() : company.ruleNames(company.obstacles(reading, date), actor, date), company.describe(request), company.employees().get(request.requestedBy()).name(),
                approvers.stream().map(id -> company.employees().get(id).name()).toList(), canApprove,
                canApprove && !company.steppingInFor(actor, request.ask(), date).isEmpty(), request.requestedBy().equals(actor),
                reading != null && company.allowed(reading.employee(), "read", reading.document(), date).isPresent(), false);
    }

    /** Everyone's roles, rights and access. */
    @GetMapping("/{simulation}/access")
    AccessReport access(@PathVariable UUID simulation, @RequestHeader(VIEW_AS) String actor) {
        var company = store.load(simulation);
        CompanyService.require(company, actor, "inspect_access");
        return AccessReport.of(company, LocalDate.now());
    }

    /** Every change since the company was started or reset, the latest first. */
    @GetMapping("/{simulation}/history")
    List<EventView> history(@PathVariable UUID simulation, @RequestHeader(VIEW_AS) String actor) {
        var company = store.load(simulation);
        CompanyService.require(company, actor, "inspect_access");
        var seen = new HashSet<List<Object>>();
        var assignable = company.assignableRoles(actor, LocalDate.now());
        return store.history(simulation).stream().map(event -> {
            var entry = event.entry();
            var role = entry.role().orElse(null);
            var person = entry.person().map(company.employees()::get).orElse(null);
            boolean given = entry.kind() == History.Kind.ROLE_GIVEN, right = entry.kind() == History.Kind.RIGHT_GIVEN;
            boolean inEffect = person != null && (given && person.roles().contains(role) || right && person.mayGive().contains(role.role()))
                    && seen.add(List.of(entry.kind(), entry.person().get(), role));
            return new EventView(event.at(), event.source().actor().equals(Company.VISITOR) ? "You" : event.source().actorName(), event.source().askedByName().orElse(null), event.source().steppedInFor(),
                    entry.kind(), entry.text(), entry.person().orElse(null), role == null ? null : role.role(), role == null ? null : role.type(),
                    role == null ? null : role.scope().orElse(null), inEffect, inEffect && assignable.contains(role.role()));
        }).toList();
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
        service.confirm(simulation, actor, body.change().toChange(), body.nonce(), body.token());
    }

    private static RoleAssignment assignment(String employee, String role, ScopeType type, String scope) {
        needs(employee, "employee");
        needs(role, "role");
        needs(type, "scopeType");
        return new RoleAssignment(role, type, Optional.ofNullable(scope));
    }

    private static Ask ask(String employee, String role, ScopeType type, String scope, String document) {
        if (document != null) {
            needs(employee, "employee");
            if (role != null || type != null || scope != null) throw new IllegalArgumentException("A request is about a document, a role or a place");
            return new Reading(employee, document);
        }
        if (role != null) return assignment(employee, role, type, scope);
        needs(employee, "employee");
        needs(type, "scopeType");
        needs(scope, "scope");
        return new Place(type, scope);
    }

    private static List<String> ids(List<String> values, String field) {
        needs(values, field);
        for (var value : values) needs(value, field);
        return values;
    }

    /** The visitor is not an employee, so there is nothing to say about what they can open. Asking about others is checked first elsewhere. */
    private static void works(Company company, String employee, String actor) {
        if (employee.equals(actor) && !company.employees().containsKey(employee)) throw new IllegalArgumentException("Unknown id " + employee);
    }

    private static void needs(Object value, String field) {
        if (value == null) throw new IllegalArgumentException("Missing " + field);
    }

    @ExceptionHandler
    @ResponseStatus(HttpStatus.FORBIDDEN)
    Problem denied(CompanyService.AccessDenied e) { return new Problem(e.getMessage(), e.explanation()); }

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
