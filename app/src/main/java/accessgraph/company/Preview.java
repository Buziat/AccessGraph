package accessgraph.company;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.TreeSet;

/**
 * Who would gain or lose access. The token identifies this change with exactly these effects. Confirming
 * sends it back, so a confirmation cannot apply to effects that nobody was shown.
 */
public record Preview(List<Effect> effects, String token) {
    /** The document is null when the effect concerns administering the company. */
    public record Effect(String employee, String name, String document, String documentName,
                         List<String> gained, List<String> lost) {}

    /** Asks the real engine about every person and document, before and after. Nothing is estimated. */
    static Preview of(Change change, Company before, Company after, LocalDate date) {
        var effects = new ArrayList<Effect>();
        for (var employee : new TreeSet<>(before.employees().keySet())) {
            var name = before.employees().get(employee).name();
            compare(effects, employee, name, null, null,
                    administration(before, employee, date), administration(after, employee, date));
            for (var document : new TreeSet<>(before.resources().keySet()))
                compare(effects, employee, name, document, before.resources().get(document).name(),
                        access(before, employee, document, date), access(after, employee, document, date));
        }
        return new Preview(List.copyOf(effects), token(change, effects));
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
        if (company.canSee(employee, document, date)) access.add(Company.DISCOVER);
        for (var use : Company.DOCUMENT_USES) if (company.allowed(employee, use, document, date).isPresent()) access.add(use);
        return access;
    }

    private static List<String> administration(Company company, String employee, LocalDate date) {
        return Company.ADMINISTRATIVE_ACTIONS.stream().sorted().filter(a -> company.mayAdminister(employee, a, date)).toList();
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
