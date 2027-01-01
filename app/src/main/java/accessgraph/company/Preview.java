package accessgraph.company;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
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

    /** Uses the first company's names, and the second's for whatever the first does not have. */
    private record Names(Company first, Company second) {
        String fact(String id) { return (first.attributes().containsKey(id) ? first : second).attributes().get(id).label(); }
        String place(Place place) { return (first.has(place) ? first : second).nameOf(place); }
        String document(String id) { return (first.resources().containsKey(id) ? first : second).resources().get(id).name(); }
    }

    /** Asks the real engine about every person and document, before and after. Nothing is estimated. */
    static Preview of(Change change, Company before, Company after, String actor, LocalDate date, UUID nonce) {
        boolean partial = !before.mayAdminister(actor, "inspect_access", date);
        var documents = union(before.resources().keySet(), after.resources().keySet());
        // Uses what the person sees now. Showing what they would see afterwards would reveal it before they confirm.
        // A document that does not exist yet is the one they are adding.
        if (partial) documents.removeIf(id -> before.resources().containsKey(id) && !before.canSee(actor, id, date));

        // What someone loses has its new name too, when the same change renames it.
        var names = new Names(after, before);
        var effects = new ArrayList<Effect>();
        for (var employee : union(before.employees().keySet(), after.employees().keySet())) {
            var name = (after.employees().containsKey(employee) ? after : before).employees().get(employee).name();
            if (!partial) compare(effects, employee, name, null, null,
                    rights(before, employee, date, names), rights(after, employee, date, names));
            for (var document : documents)
                compare(effects, employee, name, document,
                        (after.resources().containsKey(document) ? after : before).resources().get(document).name(),
                        same(access(before, employee, document, date)), same(access(after, employee, document, date)));
        }
        // The token covers only what is shown. Otherwise someone could test guesses about hidden effects against it.
        var waiting = after.pending().stream().filter(r -> !before.pending().contains(r))
                .map(r -> new Waiting(after.describe(r), after.approvers(r.ask(), date).stream()
                        .map(id -> after.employees().get(id).name()).toList()))
                .sorted(Comparator.comparing(Waiting::request)).toList();
        // Shows the logic of a policy that is new or different, so that it can be compared with the words.
        var rule = after.rules().stream().filter(r -> before.rules().stream().noneMatch(old -> old.id().equals(r.id()) && old.unedited(r))).findFirst();
        var policy = rule.map(r -> PolicyText.of(r, after, documents)).orElse(null);
        // Why someone is refused can reveal their record, so a partial preview leaves it out.
        var blocked = partial ? List.<Blocked>of() : rule.map(r -> blocked(r, after, date)).orElse(List.of());
        var bypassed = switch (change) {
            case Change.RequestAccess ask -> after.ruleNames(after.obstacles(new Reading(actor, ask.wanted()), date), actor, date);
            case Change.Approve(var employee, Reading reading) -> after.ruleNames(after.employees().get(employee).exceptions().get(reading.document()), actor, date);
            default -> List.<String>of();
        };
        var removal = change.removes().map(target -> new Removal(
                (int) before.employees().values().stream().filter(p -> change instanceof Change.RemoveFact(var fact) && p.custom().containsKey(fact)).count(),
                before.rulesNaming(target.type(), target.id()).stream().map(r -> before.nameFor(r, actor, date)).toList()))
                .filter(r -> r.records() > 0 || !r.policies().isEmpty()).orElse(null);
        var edits = History.edits(change, before, after, r -> after.nameFor(r, actor, date));
        // Someone with a partial preview may not know that anyone was waiting.
        var settled = partial ? List.<String>of() : History.settled(before, after, change.answered(before), date).stream().map(after::describe).toList();
        // The policy as it was, because nothing else above says what an edit to it writes over.
        var old = change instanceof Change.SavePolicy(var saved) ? before.rules().stream().filter(r -> r.id().equals(saved.id())).findFirst()
                .map(r -> List.of(PolicyText.of(r, before, documents), r.enabled())) : Optional.empty();
        var token = digest(change, effects, edits, waiting, settled, Optional.ofNullable(policy), blocked, bypassed, Optional.ofNullable(removal), old, Optional.ofNullable(nonce));
        return new Preview(List.copyOf(effects), edits, waiting, settled, policy, blocked, bypassed, removal, partial, nonce, token);
    }

    private static List<Blocked> blocked(Rule rule, Company company, LocalDate date) {
        if (!rule.enabled() || rule.kind() != Kind.GRANT) return List.of();
        // On its own, the policy allows exactly what it was written to allow. An exception would allow more.
        var people = new TreeMap<String, Employee>();
        company.employees().forEach((id, person) -> people.put(id, person.withExceptions(Map.of())));
        var alone = new Company(company.name(), company.departments(), company.projects(), company.roles(), company.attributes(),
                people, company.resources(), List.of(rule));
        // By id, because two rules can share a name.
        var refused = new LinkedHashMap<String, Set<String>>();
        for (var employee : company.employees().keySet()) for (var document : company.resources().keySet()) {
            var has = access(company, employee, document, date);
            for (var action : Company.DOCUMENT_ACTIONS) if (!has.contains(action)) alone.allowed(employee, action, document, date)
                    .ifPresent(request -> company.decide(request, Mode.EXPLAIN).trace().stream()
                            .filter(c -> c.kind() == Kind.REQUIREMENT && AuthorizationEngine.blocks(c.outcome()))
                            .forEach(c -> refused.computeIfAbsent(c.id(), id -> new TreeSet<>()).add(employee)));
        }
        return company.rules().stream().filter(r -> refused.containsKey(r.id())).map(r -> new Blocked(r.name(),
                refused.get(r.id()).stream().map(id -> company.employees().get(id).name()).sorted().toList()))
                .sorted(Comparator.comparing(Blocked::policy)).toList();
    }

    private static TreeSet<String> union(Set<String> before, Set<String> after) {
        var ids = new TreeSet<>(before);
        ids.addAll(after);
        return ids;
    }

    /** Compares the keys, which never change, and shows the values. Otherwise a renamed or a second thing with the same name would confuse it. */
    private static void compare(List<Effect> effects, String employee, String name, String document, String documentName,
                                Map<String, String> before, Map<String, String> after) {
        var gained = after.entrySet().stream().filter(a -> !before.containsKey(a.getKey())).map(Map.Entry::getValue).toList();
        var lost = before.entrySet().stream().filter(a -> !after.containsKey(a.getKey())).map(Map.Entry::getValue).toList();
        if (!gained.isEmpty() || !lost.isEmpty())
            effects.add(new Effect(employee, name, document, documentName, gained, lost));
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

    /** A fingerprint, not a secret. Permission is checked separately when the change is confirmed. The lengths keep the parts apart. */
    static String digest(Object... parts) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            for (var part : parts) {
                var bytes = part.toString().getBytes(StandardCharsets.UTF_8);
                digest.update((bytes.length + ":").getBytes(StandardCharsets.UTF_8));
                digest.update(bytes);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
