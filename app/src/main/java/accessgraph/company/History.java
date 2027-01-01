package accessgraph.company;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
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

    /** The answered request is the one that this change approves, declines or takes back, if there is one. */
    static List<Entry> between(Company before, Company after, Optional<Pending> answered, boolean ownRequest, LocalDate date) {
        var entries = new ArrayList<Entry>();
        company(entries, before, after);
        for (var id : ids(before.departments(), after.departments())) place(entries, new Place(ScopeType.DEPARTMENT, id), before, after);
        for (var id : ids(before.projects(), after.projects())) place(entries, new Place(ScopeType.PROJECT, id), before, after);
        for (var id : ids(before.attributes(), after.attributes())) fact(entries, id, before, after);
        for (var id : ids(before.employees(), after.employees())) person(entries, id, before, after);
        requests(entries, before, after, answered, ownRequest, date);
        for (var id : ids(before.resources(), after.resources())) document(entries, id, before, after);
        for (var rule : after.rules()) {
            var old = find(before, rule.id());
            if (old.isEmpty()) other(entries, "Added the policy “" + rule.name() + "”");
            else policy(entries, old.get(), rule, old.get().name(), rule.name());
        }
        for (var rule : before.rules()) if (find(after, rule.id()).isEmpty()) other(entries, "Removed the policy “" + rule.name() + "”");
        return entries;
    }

    /**
     * Only what an edit itself writes over, with the old and the new value, and nothing that follows from it. Whoever may
     * make the edit may see all of this. An addition or a removal writes over nothing. The names of policies are the
     * ones that this person may know.
     */
    static List<String> edits(Change change, Company before, Company after, Function<Rule, String> names) {
        var entries = new ArrayList<Entry>();
        switch (change) {
            case Change.RenameCompany rename -> company(entries, before, after);
            case Change.SavePlace(var type, var id, var name, var parent, var head) when id.isPresent() -> place(entries, new Place(type, id.get()), before, after);
            case Change.SaveFact save when save.fact().isPresent() -> {
                fact(entries, save.fact().get(), before, after);
                for (var id : after.employees().keySet().stream().sorted().toList()) person(entries, id, before, after);
            }
            case Change.SavePerson save when save.person().isPresent() -> person(entries, save.person().get(), before, after);
            case Change.SetGiving set -> person(entries, set.employee(), before, after);
            case Change.SaveDocument save when save.document().isPresent() -> document(entries, save.document().get(), before, after);
            case Change.SavePolicy save -> find(before, save.rule().id()).ifPresent(old -> policy(entries, old, save.rule(), names.apply(old), names.apply(save.rule())));
            default -> { }
        }
        return entries.stream().map(Entry::text).toList();
    }

    /** The requests that ended because the person can read the document now, and not because of an answer. */
    static List<Pending> settled(Company before, Company after, Optional<Pending> answered, LocalDate date) {
        return before.pending().stream().filter(r -> !after.pending().contains(r) && !answered.equals(Optional.of(r)) && r.ask() instanceof Reading reading
                        && after.employees().containsKey(r.employee()) && after.resources().containsKey(reading.document()) && after.canRead(reading, date))
                .sorted(Comparator.comparing(after::describe)).toList();
    }

    private static Optional<Rule> find(Company company, String rule) { return company.rules().stream().filter(r -> r.id().equals(rule)).findFirst(); }

    private static void policy(List<Entry> entries, Rule old, Rule now, String oldName, String name) {
        if (now.unedited(old)) return;
        if (now.unedited(old.switched(now.enabled()))) other(entries, (now.enabled() ? "Turned on" : "Turned off") + " the policy “" + name + "”");
        else other(entries, "Changed the policy “" + oldName + "”" + (name.equals(oldName) ? "" : ", now called “" + name + "”"));
    }

    private static void company(List<Entry> entries, Company before, Company after) {
        if (!before.name().equals(after.name())) other(entries, "Renamed the company from " + before.name() + " to " + after.name());
    }

    private static Optional<String> parent(Place place, Company company) {
        return place.type() == ScopeType.DEPARTMENT ? company.departments().get(place.id()).parent() : company.projects().get(place.id()).department();
    }

    private static String parentName(Optional<String> parent, Company company) { return parent.map(id -> company.departments().get(id).name()).orElse("the top level"); }

    private static void place(List<Entry> entries, Place place, Company before, Company after) {
        var kind = place.type() == ScopeType.DEPARTMENT ? "the department " : "the project ";
        if (!after.has(place)) {
            other(entries, "Removed " + kind + before.nameOf(place));
            return;
        }
        var now = parent(place, after);
        if (!before.has(place)) other(entries, "Added " + kind + after.nameOf(place) + now.map(p -> " under " + after.departments().get(p).name()).orElse(""));
        else {
            if (!before.nameOf(place).equals(after.nameOf(place))) other(entries, "Renamed " + kind + before.nameOf(place) + " to " + after.nameOf(place));
            var old = parent(place, before);
            if (!old.equals(now)) other(entries, "Moved " + after.nameOf(place) + " from " + parentName(old, before) + " to " + parentName(now, after));
        }
    }

    private static void fact(List<Entry> entries, String id, Company before, Company after) {
        var old = before.attributes().get(id);
        var now = after.attributes().get(id);
        if (old == null) other(entries, "Added the fact “" + now.label() + "”" + (now.options().isEmpty() ? "" : ", one of " + choices(now)));
        else if (now == null) {
            long records = before.employees().values().stream().filter(p -> p.custom().containsKey(id)).count();
            other(entries, "Removed the fact “" + old.label() + "” and " + records + (records == 1 ? " record" : " records") + " of it");
        } else {
            if (!old.label().equals(now.label())) other(entries, "Renamed the fact “" + old.label() + "” to “" + now.label() + "”");
            if (!old.options().equals(now.options())) other(entries, "Changed the choices for “" + now.label() + "” from " + choices(old) + " to " + choices(now));
        }
    }

    /** In quotes, because a choice can contain a comma. */
    private static String choices(AttributeDefinition fact) { return "“" + String.join("”, “", fact.options()) + "”"; }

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

    private static void requests(List<Entry> entries, Company before, Company after, Optional<Pending> answered, boolean ownRequest, LocalDate date) {
        for (var r : after.pending()) if (!before.pending().contains(r)) other(entries, "Asked for " + after.describe(r));
        var settled = settled(before, after, answered, date);
        for (var r : settled) other(entries, "Closed the request for " + after.describe(r) + ", because " + after.employees().get(r.employee()).name() + " can read it now");
        for (var r : before.pending()) {
            var person = after.employees().get(r.employee());
            if (after.pending().contains(r) || person == null || settled.contains(r)) continue;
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

    private static void document(List<Entry> entries, String id, Company before, Company after) {
        var old = before.resources().get(id);
        var now = after.resources().get(id);
        if (old == null) other(entries, "Added the document " + now.name());
        else if (now == null) other(entries, "Removed the document " + old.name());
        else if (!old.equals(now)) {
            var changes = new ArrayList<String>();
            if (!old.name().equals(now.name())) changes.add("name to " + now.name());
            if (!old.type().equals(now.type())) changes.add("type from " + old.type() + " to " + now.type());
            if (!old.sensitivity().equals(now.sensitivity())) changes.add("sensitivity from " + old.sensitivity() + " to " + now.sensitivity());
            if (old.ownerType() != now.ownerType() || !old.owner().equals(now.owner())) changes.add("owner from " + owner(old, before) + " to " + owner(now, after));
            for (var project : new TreeSet<>(now.projects())) if (!old.projects().contains(project)) changes.add("added to " + after.projects().get(project).name());
            for (var project : new TreeSet<>(old.projects())) if (!now.projects().contains(project)) changes.add("taken out of " + before.projects().get(project).name());
            other(entries, "Changed the document " + old.name() + ": " + String.join(", ", changes));
        }
    }

    private static String owner(Resource document, Company company) {
        return switch (document.ownerType()) {
            case EMPLOYEE -> company.employees().get(document.owner()).name();
            case DEPARTMENT -> company.departments().get(document.owner()).name();
            case PROJECT -> company.projects().get(document.owner()).name();
        };
    }

    private static void other(List<Entry> entries, String text) { entries.add(new Entry(Kind.OTHER, text, Optional.empty(), Optional.empty())); }

    private static String value(Object value) { return value == null ? "no record" : value instanceof Boolean b ? b ? "yes" : "no" : value.toString(); }

    private static Set<String> ids(Map<String, ?> before, Map<String, ?> after) {
        var ids = new TreeSet<>(before.keySet());
        ids.addAll(after.keySet());
        return ids;
    }
}
