package accessgraph.app;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import accessgraph.AuthorizationEngine.Decision;
import accessgraph.AuthorizationEngine.Kind;
import accessgraph.AuthorizationEngine.Mode;
import accessgraph.AuthorizationEngine.Result;
import accessgraph.company.Company;
import accessgraph.company.Company.*;
import accessgraph.company.CompanyService;
import accessgraph.company.CompanyStore;
import accessgraph.company.PolicyJson;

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
    public record Document(String id, String name, String type, String sensitivity, List<String> actions) {}
    public record Question(String employee, String action, String resource, String project, Mode mode) {}
    public record PolicyBody(String name, Kind kind, Boolean enabled, JsonNode applies, JsonNode condition) {}
    public record PolicyView(String id, String name, Kind kind, boolean enabled, Object applies, Object condition) {}
    public record ParentBody(String parent) {}
    public record CompanyView(Map<String, Department> departments, Map<String, String> projects, Map<String, String> roles,
                              Map<String, Employee> employees, Map<String, Resource> resources, List<PolicyView> policies) {}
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
                .filter(action -> permits(company, actor, action, Optional.empty())).toList();
    }

    /** The documents this person can do something with, and what they can do. Others are not mentioned. */
    @GetMapping("/{simulation}/documents")
    List<Document> documents(@PathVariable UUID simulation, @RequestHeader(VIEW_AS) String actor) {
        var company = store.load(simulation);
        var documents = new ArrayList<Document>();
        new TreeMap<>(company.resources()).forEach((id, resource) -> {
            var actions = Company.DOCUMENT_ACTIONS.stream().sorted()
                    .filter(action -> permits(company, actor, action, Optional.of(id))).toList();
            if (!actions.isEmpty())
                documents.add(new Document(id, resource.name(), resource.type(), resource.sensitivity(), actions));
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
        return company.decide(new Request(question.employee(), question.action(), Optional.ofNullable(question.resource()),
                Optional.ofNullable(question.project()), LocalDate.now()), question.mode() == null ? Mode.EXPLAIN : question.mode());
    }

    @GetMapping("/{simulation}/company")
    CompanyView company(@PathVariable UUID simulation, @RequestHeader(VIEW_AS) String actor) {
        var company = store.load(simulation);
        CompanyService.require(company, actor, "inspect_access");
        return new CompanyView(company.departments(), company.projects(), company.roles(), company.employees(),
                company.resources(), company.rules().stream().map(r -> new PolicyView(r.id(), r.name(), r.kind(),
                        r.enabled(), PolicyJson.toMap(r.applies()), PolicyJson.toMap(r.condition()))).toList());
    }

    @PutMapping("/{simulation}/policies/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void savePolicy(@PathVariable UUID simulation, @RequestHeader(VIEW_AS) String actor, @PathVariable String id,
                    @RequestBody PolicyBody body) {
        needs(body.name(), "name");
        needs(body.kind(), "kind");
        needs(body.enabled(), "enabled");
        needs(body.applies(), "applies");
        needs(body.condition(), "condition");
        service.savePolicy(simulation, actor, new Rule(id, body.name(), body.kind(), body.enabled(),
                PolicyJson.read(body.applies(), id + ".applies"), PolicyJson.read(body.condition(), id + ".condition")));
    }

    @PutMapping("/{simulation}/departments/{id}/parent")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void moveDepartment(@PathVariable UUID simulation, @RequestHeader(VIEW_AS) String actor, @PathVariable String id,
                        @RequestBody ParentBody body) {
        service.moveDepartment(simulation, actor, id, Optional.ofNullable(body.parent()));
    }

    @PostMapping("/{simulation}/people/{id}/roles")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void assignRole(@PathVariable UUID simulation, @RequestHeader(VIEW_AS) String actor, @PathVariable String id,
                    @RequestParam String role, @RequestParam String type, @RequestParam Optional<String> scope) {
        service.assignRole(simulation, actor, id, assignment(role, type, scope));
    }

    @DeleteMapping("/{simulation}/people/{id}/roles")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void removeRole(@PathVariable UUID simulation, @RequestHeader(VIEW_AS) String actor, @PathVariable String id,
                    @RequestParam String role, @RequestParam String type, @RequestParam Optional<String> scope) {
        service.removeRole(simulation, actor, id, assignment(role, type, scope));
    }

    private static boolean permits(Company company, String actor, String action, Optional<String> resource) {
        // Approving on behalf of a project counts if any of the document's projects allows it.
        var projects = new ArrayList<Optional<String>>(List.of(Optional.empty()));
        resource.ifPresent(id -> company.resources().get(id).projects().forEach(p -> projects.add(Optional.of(p))));
        return projects.stream().anyMatch(project -> company.decide(
                new Request(actor, action, resource, project, LocalDate.now()), Mode.STANDARD).decision() == Decision.PERMIT);
    }

    private static RoleAssignment assignment(String role, String type, Optional<String> scope) {
        for (var known : ScopeType.values())
            if (known.name().equalsIgnoreCase(type)) return new RoleAssignment(role, known, scope);
        throw new IllegalArgumentException("Unknown role type " + type);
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
