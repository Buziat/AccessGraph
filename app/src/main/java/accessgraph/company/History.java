package accessgraph.company;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import accessgraph.company.Company.*;

/**
 * Describes what a change did by comparing the company before and after. It does not look at the kind of change,
 * so no change can reach the company and stay out of the history.
 */
public final class History {
    private History() {}

    /** Roles and the right to give them out can be found and undone later, so those entries keep the details. */
    public enum Kind { ROLE_GIVEN, ROLE_TAKEN, RIGHT_GIVEN, RIGHT_TAKEN, OTHER }

    /** The person is the one it happened to. For a right, the role has no scope, because the right has none. */
    public record Entry(Kind kind, String text, Optional<String> person, Optional<RoleAssignment> role) {}

    /** Who did it, who had asked for it, and whose answer it normally was. */
    public record Source(String actor, String actorName, Optional<String> askedBy, Optional<String> askedByName, List<String> steppedInFor) {}

    public record Event(Instant at, Source source, Entry entry) {}

    static List<Entry> between(Company before, Company after, boolean ownRequest) {
        var entries = new ArrayList<Entry>();
        if (!before.name().equals(after.name())) other(entries, "Renamed the company from " + before.name() + " to " + after.name());
        for (var id : ids(before.departments(), after.departments())) place(entries, new Place(ScopeType.DEPARTMENT, id), before, after, c -> c.departments().get(id).parent());
        for (var id : ids(before.projects(), after.projects())) place(entries, new Place(ScopeType.PROJECT, id), before, after, c -> c.projects().get(id).department());
        for (var id : ids(before.attributes(), after.attributes())) fact(entries, id, before, after);
        for (var id : ids(before.employees(), after.employees())) person(entries, id, before, after);
        requests(entries, before, after, ownRequest);
        for (var id : ids(before.resources(), after.resources())) document(entries, before.resources().get(id), after.resources().get(id));
        for (var rule : after.rules()) {
            var old = before.rules().stream().filter(r -> r.id().equals(rule.id())).findFirst();
            if (old.isPresent() && old.get().equals(rule)) continue;
            boolean onlySwitched = old.isPresent() && old.get().equals(new Rule(rule.id(), rule.name(), rule.kind(), !rule.enabled(), rule.applies(), rule.condition()));
            other(entries, (old.isEmpty() ? "Added" : onlySwitched ? rule.enabled() ? "Turned on" : "Turned off" : "Changed") + " the policy “" + rule.name() + "”");
        }
        for (var rule : before.rules()) if (after.rules().stream().noneMatch(r -> r.id().equals(rule.id()))) other(entries, "Removed the policy “" + rule.name() + "”");
        return entries;
    }

    private static void place(List<Entry> entries, Place place, Company before, Company after, Function<Company, Optional<String>> parent) {
        var kind = place.type() == ScopeType.DEPARTMENT ? "the department " : "the project ";
        if (!after.has(place)) {
            other(entries, "Removed " + kind + before.nameOf(place));
            return;
        }
        var under = parent.apply(after).map(p -> " under " + after.departments().get(p).name());
        if (!before.has(place)) other(entries, "Added " + kind + after.nameOf(place) + under.orElse(""));
        else {
            if (!before.nameOf(place).equals(after.nameOf(place))) other(entries, "Renamed " + kind + before.nameOf(place) + " to " + after.nameOf(place));
            if (!parent.apply(before).equals(parent.apply(after))) other(entries, "Moved " + after.nameOf(place) + under.orElse(" to the top level"));
        }
    }

    private static void fact(List<Entry> entries, String id, Company before, Company after) {
        var old = before.attributes().get(id);
        var now = after.attributes().get(id);
        if (old == null) other(entries, "Added the fact “" + now.label() + "”" + (now.options().isEmpty() ? "" : ", one of " + String.join(", ", now.options())));
        else if (now == null) {
            long records = before.employees().values().stream().filter(p -> p.custom().containsKey(id)).count();
            other(entries, "Removed the fact “" + old.label() + "” and " + records + (records == 1 ? " record" : " records") + " of it");
        } else {
            if (!old.label().equals(now.label())) other(entries, "Renamed the fact “" + old.label() + "” to “" + now.label() + "”");
            if (!old.options().equals(now.options())) other(entries, "Changed the choices for “" + now.label() + "” to " + String.join(", ", now.options()));
        }
    }

    private static void person(List<Entry> entries, String id, Company before, Company after) {
        var now = after.employees().get(id);
        if (now == null) {
            other(entries, "Removed " + before.employees().get(id).name());
            return;
        }
        var old = before.employees().get(id);
        if (old == null) {
            other(entries, "Added " + now.name());
            old = new Employee(now.name(), Set.of(), Set.of(), List.of(), Map.of());
        }
        if (!old.name().equals(now.name())) other(entries, "Renamed " + old.name() + " to " + now.name());
        memberships(entries, now.name(), old.departments(), now.departments(), d -> name(new Place(ScopeType.DEPARTMENT, d), before, after));
        memberships(entries, now.name(), old.projects(), now.projects(), p -> name(new Place(ScopeType.PROJECT, p), before, after));
        for (var key : ids(old.custom(), now.custom())) {
            var from = old.custom().get(key);
            var to = now.custom().get(key);
            // Removing a fact removes every record of it, and has an entry of its own.
            if (after.attributes().containsKey(key) && !Objects.equals(from, to)) other(entries, "Changed “" + after.attributes().get(key).label() + "” for " + now.name() + " from " + value(from) + " to " + value(to));
        }
        for (var key : after.attributes().keySet().stream().sorted().toList()) if (old.mayRecord().contains(key) != now.mayRecord().contains(key))
            other(entries, (now.mayRecord().contains(key) ? "Let " + now.name() + " record" : "Stopped " + now.name() + " from recording") + " “" + after.attributes().get(key).label() + "”");
        for (var role : now.roles()) if (!old.roles().contains(role))
            entries.add(new Entry(Kind.ROLE_GIVEN, "Made " + now.name() + " " + after.nameOf(role), Optional.of(id), Optional.of(role)));
        for (var role : old.roles()) if (!now.roles().contains(role))
            entries.add(new Entry(Kind.ROLE_TAKEN, "Took the role " + before.nameOf(role) + " from " + now.name(), Optional.of(id), Optional.of(role)));
        exceptions(entries, now.name(), old.exceptions(), now.exceptions(), after);
        for (var role : new TreeSet<>(now.mayGive())) if (!old.mayGive().contains(role))
            entries.add(new Entry(Kind.RIGHT_GIVEN, "Let " + now.name() + " give out the role " + after.roles().get(role), Optional.of(id), right(role)));
        for (var role : new TreeSet<>(old.mayGive())) if (!now.mayGive().contains(role))
            entries.add(new Entry(Kind.RIGHT_TAKEN, "Stopped " + now.name() + " from giving out the role " + after.roles().get(role), Optional.of(id), right(role)));
    }

    private static String name(Place place, Company before, Company after) { return (after.has(place) ? after : before).nameOf(place); }

    private static void exceptions(List<Entry> entries, String name, Map<String, Set<String>> before, Map<String, Set<String>> after, Company company) {
        for (var id : ids(before, after)) {
            // Removing the document ends its exceptions, and has an entry of its own.
            if (!company.resources().containsKey(id) || Objects.equals(before.get(id), after.get(id))) continue;
            var document = company.resources().get(id).name();
            if (!after.containsKey(id)) other(entries, "Ended the exception that let " + name + " read " + document);
            else other(entries, (before.containsKey(id) ? "Changed the exception that lets " : "Made an exception that lets ") + name + " read " + document
                    + company.past(after.get(id)));
        }
    }

    static Optional<RoleAssignment> right(String role) { return Optional.of(new RoleAssignment(role, ScopeType.COMPANY, Optional.empty())); }

    private static void memberships(List<Entry> entries, String name, Set<String> before, Set<String> after, java.util.function.UnaryOperator<String> names) {
        for (var id : new TreeSet<>(after)) if (!before.contains(id)) other(entries, "Added " + name + " to " + names.apply(id));
        for (var id : new TreeSet<>(before)) if (!after.contains(id)) other(entries, "Took " + name + " out of " + names.apply(id));
    }

    private static void requests(List<Entry> entries, Company before, Company after, boolean ownRequest) {
        for (var r : after.pending()) if (!before.pending().contains(r)) other(entries, "Asked for " + after.describe(r));
        for (var r : before.pending()) {
            var person = after.employees().get(r.employee());
            if (after.pending().contains(r) || person == null) continue;
            // An exception can be there already while its holder asks again, so look for one that changed.
            if (r.ask() instanceof Reading reading) {
                if (!after.resources().containsKey(reading.document())
                        || !person.exceptions().equals(before.employees().get(r.employee()).exceptions())) continue;
            } else if (person.has(r.ask())) continue;
            // Removing the person who asked also removes their requests.
            // So does removing the department or project.
            boolean gone = r.ask() instanceof Place place && !after.has(place)
                    || r.ask() instanceof RoleAssignment role && role.type() != ScopeType.COMPANY && !after.has(new Place(role.type(), role.scope().orElseThrow()));
            var ended = gone || !after.employees().containsKey(r.requestedBy()) ? "Dropped" : ownRequest ? "Took back" : "Declined";
            other(entries, ended + " the request for " + before.describe(r));
        }
    }

    private static void document(List<Entry> entries, Resource old, Resource now) {
        if (old == null) other(entries, "Added the document " + now.name());
        else if (now == null) other(entries, "Removed the document " + old.name());
        else if (!old.equals(now)) {
            var changes = new ArrayList<String>();
            if (!old.name().equals(now.name())) changes.add("name to " + now.name());
            if (!old.type().equals(now.type())) changes.add("type from " + old.type() + " to " + now.type());
            if (!old.sensitivity().equals(now.sensitivity())) changes.add("sensitivity from " + old.sensitivity() + " to " + now.sensitivity());
            if (old.ownerType() != now.ownerType() || !old.owner().equals(now.owner())) changes.add("owner");
            if (!old.projects().equals(now.projects())) changes.add("projects");
            other(entries, "Changed the document " + old.name() + ": " + String.join(", ", changes));
        }
    }

    private static void other(List<Entry> entries, String text) { entries.add(new Entry(Kind.OTHER, text, Optional.empty(), Optional.empty())); }

    private static String value(Object value) { return value == null ? "no record" : value instanceof Boolean b ? b ? "yes" : "no" : value.toString(); }

    private static Set<String> ids(Map<String, ?> before, Map<String, ?> after) {
        var ids = new TreeSet<>(before.keySet());
        ids.addAll(after.keySet());
        return ids;
    }
}
