package accessgraph.company;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import accessgraph.AuthorizationEngine;
import accessgraph.AuthorizationEngine.Kind;
import accessgraph.AuthorizationEngine.Mode;
import accessgraph.company.Company.*;

/**
 * Who would gain or lose access. The policy is null unless the change adds or alters one. The token identifies this
 * change with exactly what is shown. Blocked explains why a policy that gives access gives some people none.
 * Bypassed names the required rules that an exception goes past, or would if a request for it were approved.
 * The removal is null unless a fact is removed. Confirming sends the token back, so a confirmation cannot apply to something nobody was shown.
 *
 * <p>A preview is partial for someone who may not inspect access. It is then marked as partial every time,
 * whether or not anything was left out, because marking only some of them would reveal that something is hidden.
 */
public record Preview(List<Effect> effects, List<Waiting> waiting, PolicyText policy, List<Blocked> blocked, List<String> bypassed,
                      Removal removal, boolean partial, String token) {
    /** The document is null when the effect concerns administering the company. Roles and places are listed by name. */
    public record Effect(String employee, String name, String document, String documentName,
                         List<String> gained, List<String> lost) {}

    /** This part happens only once one of these people approves. Empty means an administrator must. */
    public record Waiting(String request, List<String> approvers) {}

    /** These people fit the new policy, and this required rule still refuses them at least part of what it gives. */
    public record Blocked(String policy, List<String> people) {}

    /** What goes away together with a fact: this many people's records, and these policies, which are switched off. */
    public record Removal(int records, List<String> policies) {}

    /** Uses the first company's names, and the second's for whatever the first does not have. */
    private record Names(Company first, Company second) {
        String fact(String id) { return (first.attributes().containsKey(id) ? first : second).attributes().get(id).label(); }
        String place(Place place) { return (first.has(place) ? first : second).nameOf(place); }
        String document(String id) { return (first.resources().containsKey(id) ? first : second).resources().get(id).name(); }
    }

    /** Asks the real engine about every person and document, before and after. Nothing is estimated. */
    static Preview of(Change change, Company before, Company after, String actor, LocalDate date) {
        boolean partial = !before.mayAdminister(actor, "inspect_access", date);
        var documents = union(before.resources().keySet(), after.resources().keySet());
        // Uses what the person sees now. Showing what they would see afterwards would reveal it before they confirm.
        // A document that does not exist yet is the one they are adding.
        if (partial) documents.removeIf(id -> before.resources().containsKey(id) && !before.canSee(actor, id, date));

        // Renaming something changes nobody's rights, so both sides use the new name.
        var names = new Names(after, before);
        var effects = new ArrayList<Effect>();
        for (var employee : union(before.employees().keySet(), after.employees().keySet())) {
            var name = (after.employees().containsKey(employee) ? after : before).employees().get(employee).name();
            if (!partial) compare(effects, employee, name, null, null,
                    administration(before, employee, date, names), administration(after, employee, date, names));
            for (var document : documents)
                compare(effects, employee, name, document,
                        (after.resources().containsKey(document) ? after : before).resources().get(document).name(),
                        access(before, employee, document, date), access(after, employee, document, date));
        }
        // The token covers only what is shown. Otherwise someone could test guesses about hidden effects against it.
        var waiting = after.pending().stream().filter(r -> !before.pending().contains(r))
                .map(r -> new Waiting(after.describe(r), after.approvers(r.ask(), date).stream()
                        .map(id -> after.employees().get(id).name()).toList()))
                .sorted(Comparator.comparing(Waiting::request)).toList();
        // Shows the logic of a policy that is new or different, so that it can be compared with the words.
        var rule = after.rules().stream().filter(r -> !before.rules().contains(r)).findFirst();
        var policy = rule.map(r -> PolicyText.of(r, after, documents)).orElse(null);
        // Why someone is refused can reveal their record, so a partial preview leaves it out.
        var blocked = partial ? List.<Blocked>of() : rule.map(r -> blocked(r, after, date)).orElse(List.of());
        var bypassed = switch (change) {
            case Change.RequestAccess ask -> after.ruleNames(after.obstacles(new Reading(actor, ask.wanted()), date), actor, date);
            case Change.Approve(var employee, Reading reading) -> after.ruleNames(after.employees().get(employee).exceptions().get(reading.document()), actor, date);
            default -> List.<String>of();
        };
        var removal = change instanceof Change.RemoveFact(var fact) ? new Removal(
                (int) before.employees().values().stream().filter(p -> p.custom().containsKey(fact)).count(),
                before.rulesUsing(fact).stream().map(r -> before.nameFor(r, actor, date)).toList()) : null;
        return new Preview(List.copyOf(effects), waiting, policy, blocked, bypassed, removal, partial,
                token(change, List.of(effects, waiting, blocked, bypassed, Optional.ofNullable(removal)), policy));
    }

    private static List<Blocked> blocked(Rule rule, Company company, LocalDate date) {
        if (!rule.enabled() || rule.kind() != Kind.GRANT) return List.of();
        // On its own, the policy allows exactly what it was written to allow. An exception would allow more.
        var people = new TreeMap<String, Employee>();
        company.employees().forEach((id, person) -> people.put(id, person.withExceptions(Map.of())));
        var alone = new Company(company.name(), company.departments(), company.projects(), company.roles(), company.attributes(),
                people, company.resources(), List.of(rule));
        var refused = new TreeMap<String, Set<String>>();
        for (var employee : company.employees().keySet()) for (var document : company.resources().keySet()) {
            var has = access(company, employee, document, date);
            for (var action : Company.DOCUMENT_ACTIONS) if (!has.contains(action)) alone.allowed(employee, action, document, date)
                    .ifPresent(request -> company.decide(request, Mode.EXPLAIN).trace().stream()
                            .filter(c -> c.kind() == Kind.REQUIREMENT && AuthorizationEngine.blocks(c.outcome()))
                            .forEach(c -> refused.computeIfAbsent(c.name(), name -> new TreeSet<>()).add(employee)));
        }
        return refused.entrySet().stream().map(e -> new Blocked(e.getKey(),
                e.getValue().stream().map(id -> company.employees().get(id).name()).sorted().toList())).toList();
    }

    private static TreeSet<String> union(Set<String> before, Set<String> after) {
        var ids = new TreeSet<>(before);
        ids.addAll(after);
        return ids;
    }

    private static void compare(List<Effect> effects, String employee, String name, String document, String documentName,
                                List<String> before, List<String> after) {
        var gained = after.stream().filter(a -> !before.contains(a)).toList();
        var lost = before.stream().filter(a -> !after.contains(a)).toList();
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

    static List<String> administration(Company company, String employee, LocalDate date) {
        return administration(company, employee, date, new Names(company, company));
    }

    private static List<String> administration(Company company, String employee, LocalDate date, Names names) {
        if (!company.employees().containsKey(employee)) return List.of();
        // "May assign roles" would hide the difference between giving out one harmless role and giving out all of them.
        // The same goes for recording facts and for approving members. Whoever approves those also approves roles there, so roles are not repeated.
        var rights = new ArrayList<>(Company.ADMINISTRATIVE_ACTIONS.stream().sorted()
                .filter(a -> !Set.of(Company.ASSIGN_ROLES, Company.EDIT_ATTRIBUTES, Company.APPROVE_MEMBERS, Company.APPROVE_ROLES, Company.APPROVE_ACCESS).contains(a))
                .filter(a -> company.mayAdminister(employee, a, date)).toList());
        for (var role : company.assignableRoles(employee, date)) rights.add("assign_role:" + company.roles().get(role));
        for (var fact : company.recordableFacts(employee, date)) rights.add("record_fact:" + names.fact(fact));
        var places = company.approvablePlaces(employee, date);
        for (var place : places) rights.add("approve_members:" + names.place(place));
        // Whoever approves members of a place normally answers for its documents too. Lists only the ones that differ.
        company.resources().entrySet().stream().sorted(Map.Entry.comparingByKey())
                .filter(e -> places.stream().noneMatch(p -> p.id().equals(e.getValue().owner()) && p.type().name().equals(e.getValue().ownerType().name())))
                .filter(e -> company.oversees(employee, e.getKey(), date)).forEach(e -> rights.add("approve_access:" + names.document(e.getKey())));
        return rights;
    }

    /** A fingerprint, not a secret. Permission is checked separately when the change is confirmed. */
    private static String token(Change change, List<?> shown, PolicyText policy) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest((change + "\n" + shown + "\n" + policy).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
