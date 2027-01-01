package accessgraph.company;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import accessgraph.AuthorizationEngine;
import accessgraph.AuthorizationEngine.Kind;
import accessgraph.AuthorizationEngine.Mode;
import accessgraph.company.Company.*;

/**
 * Who would gain or lose access. The policy is null unless the change adds or alters one. The token identifies this
 * change with exactly what is shown. Blocked explains why a policy that gives access gives some people none.
 * Bypassed names the required rules that an exception goes past, or would if a request for it were approved.
 * The edits are what the change writes over, and the settled requests the ones that are no longer needed. The removal is null unless
 * something else goes away too. Confirming sends the token back, so a confirmation cannot apply to something nobody was shown.
 * The token is a fingerprint, not a secret. Permission is checked separately when the change is confirmed.
 * The nonce is there only when something is added, and confirming sends it back as well. See CompanyService.
 *
 * <p>A preview is partial for someone who may not inspect access. It is then marked as partial every time,
 * whether or not anything was left out, because marking only some of them would reveal that something is hidden.
 */
public record Preview(List<Effect> effects, List<String> edits, List<Waiting> waiting, List<String> settled, PolicyText policy, List<Blocked> blocked,
                      List<String> bypassed, Removal removal, boolean partial, UUID nonce, String token) {
    /** The document is null when the effect concerns administering the company. Roles and places are listed by name. */
    public record Effect(String employee, String name, String document, String documentName,
                         List<String> gained, List<String> lost) {}

    /** This part happens only once one of these people approves. Empty means an administrator must. */
    public record Waiting(String request, List<String> approvers) {}

    /** These people fit the new policy, and this required rule still refuses them at least part of what it gives. */
    public record Blocked(String policy, List<String> people) {}

    /** What goes away together with something that is removed: this many people's records of a fact, and these policies, which are switched off. */
    public record Removal(int records, List<String> policies) {}

    /**
     * Only this server knows it, and only until it restarts. Whoever approves an exception sees the names of the rules it goes
     * past, and not always their logic. With this in the token, they cannot test guesses about the logic against it.
     */
    private static final UUID SECRET = UUID.randomUUID();

    /** Uses the first company's names, and the second's for whatever the first does not have. */
    private record Names(Company first, Company second) {
        String fact(String id) { return (first.attributes().containsKey(id) ? first : second).attributes().get(id).label(); }
        String place(Place place) { return (first.has(place) ? first : second).nameOf(place); }
        String document(String id) { return (first.resources().containsKey(id) ? first : second).resources().get(id).name(); }
    }

    /** Asks the real engine about every person and document, before and after. Nothing is estimated. */
    static Preview of(Change change, Company before, Company after, String actor, LocalDate date, UUID nonce, String newId) {
        boolean partial = !before.mayAdminister(actor, "inspect_access", date);
        var documents = union(before.resources().keySet(), after.resources().keySet());
        // Uses what the person sees now. Showing what they would see afterwards would reveal it before they confirm.
        // A document that does not exist yet is the one they are adding.
        if (partial) documents.removeIf(id -> before.resources().containsKey(id) && !before.canSee(actor, id, date));

        // What someone loses has its new name too, when the same change renames it.
        var names = new Names(after, before);
        var effects = new ArrayList<Effect>();
        var exact = new HashSet<Object>();
        for (var employee : union(before.employees().keySet(), after.employees().keySet())) {
            var name = (after.employees().containsKey(employee) ? after : before).employees().get(employee).name();
            if (!partial) compare(effects, exact, newId, shown(employee, newId), name, null, null,
                    rights(before, employee, date, names), rights(after, employee, date, names));
            for (var document : documents)
                compare(effects, exact, newId, shown(employee, newId), name, shown(document, newId),
                        (after.resources().containsKey(document) ? after : before).resources().get(document).name(),
                        same(access(before, employee, document, date)), same(access(after, employee, document, date)));
        }
        // The token covers only what is shown. Otherwise someone could test guesses about hidden effects against it.
        var asked = after.pending().stream().filter(r -> !before.pending().contains(r)).toList();
        var waiting = asked.stream().map(r -> new Waiting(after.describe(r), after.approvers(r.ask(), date).stream()
                        .map(id -> after.employees().get(id).name()).toList()))
                .sorted(Comparator.comparing(Waiting::request)).toList();
        // Shows the logic of a policy that is new or different, so that it can be compared with the words.
        var rule = after.rules().stream().filter(r -> before.rules().stream().noneMatch(old -> old.id().equals(r.id()) && old.unedited(r))).findFirst();
        var policy = rule.map(r -> PolicyText.of(r, after, documents)).orElse(null);
        // Why someone is refused can reveal their record, so a partial preview leaves it out.
        var refused = partial ? Map.<String, Set<String>>of() : rule.map(r -> refused(r, after, date)).orElse(Map.of());
        var blocked = after.rules().stream().filter(r -> refused.containsKey(r.id())).map(r -> new Blocked(r.name(),
                refused.get(r.id()).stream().map(id -> after.employees().get(id).name()).sorted().toList()))
                .sorted(Comparator.comparing(Blocked::policy)).toList();
        // Like the effects, names depend on what the person sees now. The change itself could let them see more.
        Function<Rule, String> known = r -> PolicyText.of(r, after, documents).name();
        var waived = switch (change) {
            case Change.RequestAccess ask -> after.obstacles(new Reading(actor, ask.wanted()), date);
            case Change.Approve(var employee, Reading reading) -> after.employees().get(employee).exceptions().get(reading.document());
            default -> Set.<String>of();
        };
        var past = after.rules().stream().filter(r -> waived.contains(r.id())).toList();
        var bypassed = past.stream().map(known).toList();
        var gone = change.removes().map(target -> before.rulesNaming(target.type(), target.id())).orElse(List.of());
        var removal = change.removes().map(target -> new Removal(
                (int) before.employees().values().stream().filter(p -> change instanceof Change.RemoveFact(var fact) && p.custom().containsKey(fact)).count(),
                gone.stream().map(r -> before.nameFor(r, actor, date)).toList()))
                .filter(r -> r.records() > 0 || !r.policies().isEmpty()).orElse(null);
        var edits = History.edits(change, before, after, known);
        // Someone with a partial preview may not know that anyone was waiting.
        var ended = partial ? List.<Pending>of() : History.settled(before, after, change.answered(before), date);
        var settled = ended.stream().map(after::describe).toList();
        // Two different things can look the same in words, so this also covers the ids and values behind them.
        var behind = new ArrayList<Object>(List.of(replaced(change, before), Set.copyOf(ended), gone.stream().map(Rule::id).toList()));
        behind.add(exact);
        behind.add(asked.stream().map(r -> List.of(shown(r.employee(), newId), r.ask(), r.requestedBy(), after.approvers(r.ask(), date))).collect(Collectors.toSet()));
        behind.add(refused);
        // An approval goes past exactly these rules, and not past others with the same names. A request alone gives nothing yet.
        if (change instanceof Change.Approve) behind.add(past.stream().map(r -> Fingerprint.of(SECRET, r.id(), logic(r, after, documents, partial))).toList());
        rule.ifPresent(r -> behind.add(logic(r, after, documents, partial)));
        if (change instanceof Change.SavePolicy(var saved)) before.rules().stream().filter(r -> r.id().equals(saved.id())).findFirst()
                .ifPresent(r -> behind.add(List.of(PolicyText.of(r, before, documents), r.enabled(), logic(r, before, documents, partial))));
        // The order depends on ids, and a new thing has another one here than when it is saved.
        var unordered = effects.stream().map(e -> new Effect(e.employee(), e.name(), e.document(), e.documentName(),
                e.gained().stream().sorted().toList(), e.lost().stream().sorted().toList())).collect(Collectors.toSet());
        var token = Fingerprint.of(change, unordered, edits, waiting, settled, policy, blocked, bypassed, removal, nonce, behind);
        return new Preview(List.copyOf(effects), edits, waiting, settled, policy, blocked, bypassed, removal, partial, nonce, token);
    }

    /** The id of a new person or document is not shown. While it is previewed, the id is not even the one it will get. */
    private static String shown(String id, String newId) { return id.equals(newId) ? Change.NEW : id; }

    /** What an edit writes over, and only the parts that it writes itself. Whoever may make the edit may see all of this. */
    private static List<Object> replaced(Change change, Company before) {
        return switch (change) {
            case Change.RenameCompany rename -> List.of(before.name());
            case Change.SavePlace(var type, var id, var name, var parent, var head) when id.isPresent() ->
                    List.of(type == ScopeType.DEPARTMENT ? before.departments().get(id.get()) : before.projects().get(id.get()));
            case Change.SaveFact save when save.fact().isPresent() -> List.of(before.attributes().get(save.fact().get()),
                    before.employees().entrySet().stream().filter(e -> e.getValue().mayRecord().contains(save.fact().get())).map(Map.Entry::getKey).collect(Collectors.toSet()));
            case Change.SavePerson save when save.person().isPresent() -> {
                var old = before.employees().get(save.person().get());
                var records = new TreeMap<>(old.custom());
                records.keySet().retainAll(save.recordedFacts(before));
                yield List.of(old.name(), old.departments(), old.projects(), records);
            }
            case Change.SetGiving set -> List.of(before.employees().get(set.employee()).mayGive());
            case Change.SaveDocument save when save.document().isPresent() -> List.of(before.resources().get(save.document().get()));
            default -> List.of();
        };
    }

    /**
     * The exact logic of a policy. With a partial preview, a document that this person may not know about stays out of it.
     * The token would otherwise let them test which document it is.
     */
    private static List<Object> logic(Rule rule, Company company, Set<String> documents, boolean partial) {
        return partial ? PolicyText.exact(rule, company, documents) : List.of(rule.kind(), rule.applies(), rule.condition());
    }

    /** The required rules, by id, that refuse some of the people this policy fits. Two rules can share a name. */
    private static Map<String, Set<String>> refused(Rule rule, Company company, LocalDate date) {
        if (!rule.enabled() || rule.kind() != Kind.GRANT) return Map.of();
        // On its own, the policy allows exactly what it was written to allow. An exception would allow more.
        var people = new TreeMap<String, Employee>();
        company.employees().forEach((id, person) -> people.put(id, person.withExceptions(Map.of())));
        var alone = new Company(company.name(), company.departments(), company.projects(), company.roles(), company.attributes(),
                people, company.resources(), List.of(rule));
        var refused = new LinkedHashMap<String, Set<String>>();
        for (var employee : company.employees().keySet()) for (var document : company.resources().keySet()) {
            var has = access(company, employee, document, date);
            for (var action : Company.DOCUMENT_ACTIONS) if (!has.contains(action)) alone.allowed(employee, action, document, date)
                    .ifPresent(request -> company.decide(request, Mode.EXPLAIN).trace().stream()
                            .filter(c -> c.kind() == Kind.REQUIREMENT && AuthorizationEngine.blocks(c.outcome()))
                            .forEach(c -> refused.computeIfAbsent(c.id(), id -> new TreeSet<>()).add(employee)));
        }
        return refused;
    }

    private static TreeSet<String> union(Set<String> before, Set<String> after) {
        var ids = new TreeSet<>(before);
        ids.addAll(after);
        return ids;
    }

    /**
     * Compares the keys, which never change, and shows the values. Otherwise a renamed or a second thing with the same name
     * would confuse it. The keys are kept as well, and there a new thing has the same id in the preview as when it is saved.
     */
    private static void compare(List<Effect> effects, Set<Object> exact, String newId, String employee, String name, String document, String documentName,
                                Map<String, String> before, Map<String, String> after) {
        var gained = after.entrySet().stream().filter(a -> !before.containsKey(a.getKey())).map(Map.Entry::getValue).toList();
        var lost = before.entrySet().stream().filter(a -> !after.containsKey(a.getKey())).map(Map.Entry::getValue).toList();
        if (gained.isEmpty() && lost.isEmpty()) return;
        effects.add(new Effect(employee, name, document, documentName, gained, lost));
        exact.add(Arrays.asList(employee, document, only(after, before, newId), only(before, after, newId)));
    }

    /** The keys that only the first one has. */
    private static Set<String> only(Map<String, String> first, Map<String, String> second, String newId) {
        return first.keySet().stream().filter(k -> !second.containsKey(k)).map(k -> newId == null ? k : k.replace(newId, Change.NEW)).collect(Collectors.toSet());
    }

    static List<String> access(Company company, String employee, String document, LocalDate date) {
        var access = new ArrayList<String>();
        if (!company.employees().containsKey(employee) || !company.resources().containsKey(document)) return access;
        if (company.canSee(employee, document, date)) access.add(Company.DISCOVER);
        for (var use : Company.DOCUMENT_USES) if (company.allowed(employee, use, document, date).isPresent()) access.add(use);
        return access;
    }

    private static Map<String, String> same(List<String> actions) {
        var map = new LinkedHashMap<String, String>();
        actions.forEach(a -> map.put(a, a));
        return map;
    }

    static List<String> administration(Company company, String employee, LocalDate date) { return List.copyOf(rights(company, employee, date, new Names(company, company)).values()); }

    /** What this person may administer, each under a key made from ids. */
    private static Map<String, String> rights(Company company, String employee, LocalDate date, Names names) {
        if (!company.employees().containsKey(employee)) return Map.of();
        // "May assign roles" would hide the difference between giving out one harmless role and giving out all of them.
        // The same goes for recording facts and for approving members. Whoever approves those also approves roles there, so roles are not repeated.
        var rights = same(Company.ADMINISTRATIVE_ACTIONS.stream().sorted()
                .filter(a -> !Set.of(Company.ASSIGN_ROLES, Company.EDIT_ATTRIBUTES, Company.APPROVE_MEMBERS, Company.APPROVE_ROLES, Company.APPROVE_ACCESS).contains(a))
                .filter(a -> company.mayAdminister(employee, a, date)).toList());
        for (var role : company.assignableRoles(employee, date)) rights.put("assign_role:" + role, "assign_role:" + company.roles().get(role));
        for (var fact : company.recordableFacts(employee, date)) rights.put("record_fact:" + fact, "record_fact:" + names.fact(fact));
        var places = company.approvablePlaces(employee, date);
        for (var place : places) rights.put("approve_members:" + place, "approve_members:" + names.place(place));
        // Whoever approves members of a place normally answers for its documents too. Lists only the ones that differ.
        company.resources().entrySet().stream().sorted(Map.Entry.comparingByKey())
                .filter(e -> places.stream().noneMatch(p -> p.id().equals(e.getValue().owner()) && p.type().name().equals(e.getValue().ownerType().name())))
                .filter(e -> company.oversees(employee, e.getKey(), date)).forEach(e -> rights.put("approve_access:" + e.getKey(), "approve_access:" + names.document(e.getKey())));
        return rights;
    }
}
