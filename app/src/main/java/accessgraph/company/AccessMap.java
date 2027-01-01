package accessgraph.company;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import accessgraph.AuthorizationEngine;
import accessgraph.AuthorizationEngine.Decision;
import accessgraph.AuthorizationEngine.Kind;
import accessgraph.AuthorizationEngine.Mode;
import accessgraph.AuthorizationEngine.Outcome;
import accessgraph.AuthorizationEngine.Truth;
import accessgraph.Facts;
import accessgraph.company.Company.*;

/**
 * How one person reaches each document they can see. A connection is something they hold, such as a membership or a role,
 * and a route says which policy turns it into access. Hidden is how many documents the person cannot see, or null when
 * the viewer may not know that there are any.
 *
 * <p>Nothing here interprets a policy. To learn which connection a policy depends on, this asks it again about the same
 * person with only some of their connections.
 */
public record AccessMap(String employee, String name, List<Connection> connections, List<Document> documents, Integer hidden) {
    public enum Type { DEPARTMENT, PROJECT, ROLE, EXCEPTION }
    public record Connection(String id, Type type, String name) {}
    public record Document(String id, String name, String type, String sensitivity, List<Access> access, List<Route> routes) {}

    /**
     * Via is the id of a connection, or null when the policy needs none. With lists the names of others that it needs as well.
     * Without permission, the rules are the required ones that refuse. With it, they are the ones that an exception goes past.
     * The relation says how the connection's place and the document belong together, if they do.
     */
    public record Route(String action, String policy, String via, List<String> with, String relation, boolean allowed, List<Refusal> rules) {}
    public record Refusal(String name, Kind kind, Outcome outcome) {}

    /** A connection and what it stands for in the person's record. */
    private record Link(Connection shown, Ask ask) {}

    private static final Connection EXCEPTION = new Connection("exception", Type.EXCEPTION, "Approved exceptions");

    /** The viewer sees the names of policies as they may know them. The caller checks that they may see this map. */
    public static AccessMap of(Company company, String employee, String viewer, LocalDate date) {
        var person = company.employees().get(employee);
        if (person == null) throw new IllegalArgumentException("Unknown id " + employee);
        var links = links(company, person);
        var unknown = company.unknownNames(viewer, date);
        var documents = new TreeMap<>(company.resources()).entrySet().stream().filter(e -> company.canSee(employee, e.getKey(), date))
                .map(e -> new Document(e.getKey(), e.getValue().name(), e.getValue().type(), e.getValue().sensitivity(),
                        company.uses(employee, e.getKey(), date), routes(company, employee, e.getKey(), links, unknown, date))).toList();
        var connections = new ArrayList<>(links.stream().map(Link::shown).toList());
        if (!person.exceptions().isEmpty()) connections.add(EXCEPTION);
        return new AccessMap(employee, person.name(), connections, documents,
                company.mayAdminister(viewer, "inspect_access", date) ? company.resources().size() - documents.size() : null);
    }

    private static List<Link> links(Company company, Employee person) {
        var links = new ArrayList<Link>();
        person.departments().stream().sorted().map(id -> new Place(ScopeType.DEPARTMENT, id))
                .forEach(p -> links.add(new Link(new Connection("department:" + p.id(), Type.DEPARTMENT, company.nameOf(p)), p)));
        person.projects().stream().sorted().map(id -> new Place(ScopeType.PROJECT, id))
                .forEach(p -> links.add(new Link(new Connection("project:" + p.id(), Type.PROJECT, company.nameOf(p)), p)));
        person.roles().stream().distinct().forEach(r -> links.add(new Link(new Connection(
                "role:" + r.role() + ":" + r.type().name().toLowerCase() + r.scope().map(id -> ":" + id).orElse(""), Type.ROLE, company.nameOf(r)), r)));
        return links;
    }

    private static List<Route> routes(Company company, String employee, String document, List<Link> links, Map<String, String> unknown, LocalDate date) {
        var person = company.employees().get(employee);
        var resource = company.resources().get(document);
        // No policy is asked about an administrator, so the role alone leads everywhere.
        for (var link : links) if (link.ask() instanceof RoleAssignment role && role.role().equals(Company.ADMINISTRATOR) && role.type() == ScopeType.COMPANY)
            return Stream.concat(Stream.of(Company.DISCOVER), Company.DOCUMENT_USES.stream())
                    .map(action -> new Route(action, Company.ADMINISTRATOR_RULE, link.shown().id(), List.of(), null, true, List.of())).toList();
        // The same policy can hold for several of the document's projects. One line is enough, and it shows access if any of them gives it.
        var routes = new LinkedHashMap<List<String>, Route>();
        for (var action : Stream.concat(Stream.of(Company.DISCOVER), Company.DOCUMENT_USES.stream()).toList())
            for (var project : Stream.concat(Stream.of(Optional.<String>empty()), resource.projects().stream().sorted().map(Optional::of)).toList()) {
                var request = new Request(employee, action, Optional.of(document), project, date);
                var result = company.decide(request, Mode.EXPLAIN);
                boolean allowed = result.decision() == Decision.PERMIT;
                var rules = result.trace().stream().filter(c -> c.kind() == Kind.REQUIREMENT && (AuthorizationEngine.blocks(c.outcome()) || c.outcome() == Outcome.WAIVED))
                        .map(c -> new Refusal(unknown.getOrDefault(c.id(), c.name()), c.kind(), c.outcome())).toList();
                // Every policy is asked about the same few versions of the person.
                var facts = new HashMap<List<Link>, Facts>();
                for (var rule : company.rules()) if (rule.enabled() && rule.kind() == Kind.GRANT) {
                    Predicate<List<Link>> matches = some -> matches(rule, facts.computeIfAbsent(List.copyOf(some),
                            held -> company.facts(request, only(person, held))));
                    if (!matches.test(links)) continue;
                    var name = unknown.getOrDefault(rule.id(), rule.name());
                    needed(links, matches).forEach((via, with) -> {
                        var id = via.map(l -> l.shown().id()).orElse(null);
                        var route = new Route(action, name, id, with.stream().map(l -> l.shown().name()).toList(),
                                via.flatMap(l -> relation(company, l.ask(), resource)).orElse(null), allowed, rules);
                        routes.merge(List.of(action, rule.id(), String.valueOf(id)), route, (old, next) -> old.allowed() ? old : next);
                    });
                }
                if (action.equals("read") && project.isEmpty() && person.exceptions().containsKey(document))
                    routes.put(List.of(action, EXCEPTION.id()), new Route(action, "Approved exception", EXCEPTION.id(), List.of(), null, allowed, rules));
            }
        return List.copyOf(routes.values());
    }

    /**
     * The connections that make this policy match, each with the others it needs. An empty one means that it matches
     * without any. When single connections are enough, combinations of the others are left out.
     */
    private static Map<Optional<Link>, List<Link>> needed(List<Link> links, Predicate<List<Link>> matches) {
        if (matches.test(List.of())) return Map.of(Optional.empty(), List.of());
        var needed = new LinkedHashMap<Optional<Link>, List<Link>>();
        for (var link : links) if (matches.test(List.of(link))) needed.put(Optional.of(link), List.of());
        if (needed.isEmpty()) for (var link : links) {
            // Drops every other connection that the policy can do without, then checks that this one matters.
            var kept = new ArrayList<>(links);
            for (var other : links) if (other != link) {
                kept.remove(other);
                if (!matches.test(kept)) kept.add(other);
            }
            kept.remove(link);
            if (!matches.test(kept)) needed.put(Optional.of(link), kept);
        }
        return needed;
    }

    /** What is recorded about the person stays, because it is not a connection. */
    private static Employee only(Employee person, List<Link> links) {
        var stripped = new Employee(person.name(), Set.of(), Set.of(), List.of(), person.custom());
        for (var link : links) stripped = stripped.with(link.ask());
        return stripped;
    }

    private static boolean matches(Rule rule, Facts facts) {
        return rule.applies().evaluate(facts) == Truth.TRUE && rule.condition().evaluate(facts) == Truth.TRUE;
    }

    /** Such as "Backend, which owns it, is part of Engineering." It describes the company and does not claim to be the reason. */
    private static Optional<String> relation(Company company, Ask ask, Resource document) {
        var place = switch (ask) {
            case Place p -> p;
            case RoleAssignment role when role.scope().isPresent() -> new Place(role.type(), role.scope().get());
            default -> null;
        };
        if (place == null) return Optional.empty();
        var name = company.nameOf(place);
        if (place.type() == ScopeType.PROJECT) {
            if (document.ownerType() == OwnerType.PROJECT && document.owner().equals(place.id())) return Optional.of(name + " owns it.");
            return document.projects().contains(place.id()) ? Optional.of(name + " uses it.") : Optional.empty();
        }
        // The departments that the document belongs to, and why each one does.
        var related = new LinkedHashMap<String, String>();
        if (document.ownerType() == OwnerType.DEPARTMENT) related.put(document.owner(), "owns it");
        var projects = document.projects().stream().sorted().collect(Collectors.toCollection(ArrayList::new));
        if (document.ownerType() == OwnerType.PROJECT) projects.addFirst(document.owner());
        for (var id : projects) company.projects().get(id).department().ifPresent(d -> related.putIfAbsent(d, "runs " + company.projects().get(id).name()));
        for (var entry : related.entrySet()) {
            var other = company.departments().get(entry.getKey()).name();
            if (entry.getKey().equals(place.id())) return Optional.of(name + " " + entry.getValue() + ".");
            if (company.departmentPath(entry.getKey()).contains(place.id())) return Optional.of(other + ", which " + entry.getValue() + ", is part of " + name + ".");
            if (company.departmentPath(place.id()).contains(entry.getKey())) return Optional.of(name + " is part of " + other + ", which " + entry.getValue() + ".");
        }
        return Optional.empty();
    }
}
