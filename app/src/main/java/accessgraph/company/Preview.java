package accessgraph.company;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * Who would gain or lose access. The token identifies this change with exactly these effects. Confirming
 * sends it back, so a confirmation cannot apply to effects that nobody was shown.
 *
 * <p>A preview is partial for someone who may not inspect access. It is then marked as partial every time,
 * whether or not anything was left out, because marking only some of them would reveal that something is hidden.
 */
public record Preview(List<Effect> effects, boolean partial, String token) {
    /** The document is null when the effect concerns administering the company. Each role someone may give out is listed by name. */
    public record Effect(String employee, String name, String document, String documentName,
                         List<String> gained, List<String> lost) {}

    /** Asks the real engine about every person and document, before and after. Nothing is estimated. */
    static Preview of(Change change, Company before, Company after, String actor, LocalDate date) {
        boolean partial = !before.mayAdminister(actor, "inspect_access", date);
        var documents = union(before.resources().keySet(), after.resources().keySet());
        // Uses what the person sees now. Showing what they would see afterwards would reveal it before they confirm.
        // A document that does not exist yet is the one they are adding.
        if (partial) documents.removeIf(id -> before.resources().containsKey(id) && !before.canSee(actor, id, date));

        var effects = new ArrayList<Effect>();
        for (var employee : union(before.employees().keySet(), after.employees().keySet())) {
            var name = (after.employees().containsKey(employee) ? after : before).employees().get(employee).name();
            if (!partial) compare(effects, employee, name, null, null,
                    administration(before, employee, date), administration(after, employee, date));
            for (var document : documents)
                compare(effects, employee, name, document,
                        (after.resources().containsKey(document) ? after : before).resources().get(document).name(),
                        access(before, employee, document, date), access(after, employee, document, date));
        }
        // The token covers only what is shown. Otherwise someone could test guesses about hidden effects against it.
        return new Preview(List.copyOf(effects), partial, token(change, effects));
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

    private static List<String> access(Company company, String employee, String document, LocalDate date) {
        var access = new ArrayList<String>();
        if (!company.employees().containsKey(employee) || !company.resources().containsKey(document)) return access;
        if (company.canSee(employee, document, date)) access.add(Company.DISCOVER);
        for (var use : Company.DOCUMENT_USES) if (company.allowed(employee, use, document, date).isPresent()) access.add(use);
        return access;
    }

    private static List<String> administration(Company company, String employee, LocalDate date) {
        if (!company.employees().containsKey(employee)) return List.of();
        // "May assign roles" would hide the difference between giving out one harmless role and giving out all of them.
        return Stream.concat(
                Company.ADMINISTRATIVE_ACTIONS.stream().sorted().filter(a -> !a.equals(Company.ASSIGN_ROLES) && company.mayAdminister(employee, a, date)),
                company.assignableRoles(employee, date).stream().map(role -> "assign_role:" + company.roles().get(role).name())).toList();
    }

    /** A fingerprint, not a secret. Permission is checked separately when the change is confirmed. */
    private static String token(Change change, List<Effect> effects) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest((change + "\n" + effects).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
