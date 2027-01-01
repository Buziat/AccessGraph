package accessgraph.company;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import accessgraph.AuthorizationEngine.Decision;
import accessgraph.AuthorizationEngine.Kind;
import accessgraph.AuthorizationEngine.Outcome;
import accessgraph.AuthorizationEngine.Result;
import accessgraph.AuthorizationEngine.Truth;
import accessgraph.Expression;
import accessgraph.Expression.*;
import accessgraph.Facts;
import accessgraph.company.Company.*;

/** A decision for people to read. Where a policy could not be checked, it also says what was missing. */
public record Explanation(Decision decision, List<Step> trace) {
    public record Step(String name, Kind kind, Outcome outcome, List<String> missing) {}

    /**
     * The result is the engine's own. This only adds to it, and hides the names of policies this viewer may not know. A
     * policy's name can contain a document that is hidden from them. Such a policy is left out if it does not apply, and
     * otherwise loses its name. No ids are included, because those would tell two hidden policies apart.
     */
    public static Explanation of(Company company, Request request, Result result, String viewer, LocalDate date) {
        Map<String, String> unknown = company.unknownNames(viewer, date);
        return new Explanation(result.decision(), result.trace().stream()
                .filter(c -> c.outcome() != Outcome.NOT_APPLICABLE || !unknown.containsKey(c.id()))
                .map(c -> new Step(unknown.getOrDefault(c.id(), c.name()), c.kind(), c.outcome(), switch (c.outcome()) {
                    case UNKNOWN_TARGET, UNKNOWN_CONDITION -> missing(company, request, c.id());
                    default -> List.of();
                })).toList());
    }

    private static List<String> missing(Company company, Request request, String policy) {
        var facts = company.facts(request);
        var found = new LinkedHashSet<String>();
        for (var rule : company.rules()) if (rule.id().equals(policy)) {
            var target = rule.applies().evaluate(facts);
            if (target != Truth.FALSE) for (var name : missing(target == Truth.UNKNOWN ? rule.applies() : rule.condition(), facts))
                found.add(describe(company, request, name));
        }
        return found.isEmpty() ? List.of("Something this policy compares has no value here.") : List.copyOf(found);
    }

    /** The absent facts that leave the result open. One inside a group that was decided anyway made no difference. */
    static List<String> missing(Expression expression, Facts facts) {
        var names = new LinkedHashSet<String>();
        int decided = Integer.MAX_VALUE;
        // A finding comes before everything below it.
        for (var finding : expression.explain(facts)) {
            if (finding.depth() > decided) continue;
            decided = finding.value() == Truth.UNKNOWN ? Integer.MAX_VALUE : finding.depth();
            if (finding.value() != Truth.UNKNOWN || finding.reason() != Reason.MISSING) continue;
            for (var operand : operands(finding.node()))
                if (operand instanceof Attribute(var name) && facts.get(name).isEmpty()) names.add(name);
        }
        return new ArrayList<>(names);
    }

    private static List<Operand> operands(Expression node) {
        return switch (node) {
            case Compare c -> List.of(c.left(), c.right());
            case AnyItem any -> List.of(any.list());
            case EveryItem every -> List.of(every.list());
            case HasItems has -> List.of(has.list());
            case And and -> List.of();
            case Or or -> List.of();
            case Not not -> List.of();
        };
    }

    private static String describe(Company company, Request request, String fact) {
        if (fact.startsWith(PolicyCheck.CUSTOM))
            return company.employees().get(request.employee()).name() + " has no record of “"
                    + company.attributes().get(fact.substring(PolicyCheck.CUSTOM.length())).label() + "”.";
        if (fact.equals("request.project") && request.resource().isPresent()) {
            var document = company.resources().get(request.resource().get());
            return document.projects().isEmpty() ? document.name() + " is not part of any project, so nobody can act for one."
                    : "Nobody said which project this is for.";
        }
        return "Not known: " + PolicyText.FACTS.getOrDefault(fact, fact) + ".";
    }
}
