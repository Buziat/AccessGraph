package accessgraph;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/** Applies ordered, already compiled rules to one immutable request snapshot. */
public final class AuthorizationEngine {
    private AuthorizationEngine() {}

    public enum Mode { STANDARD, EXPLAIN }
    public enum Kind { REQUIREMENT, GRANT }
    public enum Truth { TRUE, FALSE, UNKNOWN }
    public enum Decision { PERMIT, DENY }
    /** Waived means that the requirement was not met and an exception lets this one request past it. */
    public enum Outcome { PASSED, FAILED, UNKNOWN_TARGET, UNKNOWN_CONDITION, NOT_APPLICABLE, SKIPPED, WAIVED }

    /** The id tells two policies with the same name apart. */
    public record Policy<T>(String id, String name, Kind kind, Function<T, Truth> applies,
                            Function<T, Truth> condition, boolean waived) {
        /** A policy whose name is its id. */
        public Policy(String name, Kind kind, Function<T, Truth> applies, Function<T, Truth> condition) {
            this(name, name, kind, applies, condition, false);
        }

        public Policy {
            Objects.requireNonNull(id);
            if (Objects.requireNonNull(name).isBlank()) throw new IllegalArgumentException("Empty name");
            Objects.requireNonNull(kind);
            Objects.requireNonNull(applies);
            Objects.requireNonNull(condition);
            if (waived && kind != Kind.REQUIREMENT) throw new IllegalArgumentException("Only a requirement can be waived");
        }

        Outcome check(T request) {
            var outcome = evaluate(request);
            return waived && blocks(outcome) ? Outcome.WAIVED : outcome;
        }

        private Outcome evaluate(T request) {
            return switch (applies.apply(request)) {
                case FALSE -> Outcome.NOT_APPLICABLE;
                case UNKNOWN -> Outcome.UNKNOWN_TARGET;
                case TRUE -> switch (condition.apply(request)) {
                    case TRUE -> Outcome.PASSED;
                    case FALSE -> Outcome.FAILED;
                    case UNKNOWN -> Outcome.UNKNOWN_CONDITION;
                };
            };
        }
    }

    public record Check(String id, String name, Kind kind, Outcome outcome) {}
    public record Result(Decision decision, List<Check> trace) {
        public Result { trace = List.copyOf(trace); }
    }

    /** Whether a requirement with this outcome refuses the request. Missing information refuses it too. */
    public static boolean blocks(Outcome outcome) {
        return outcome == Outcome.FAILED || outcome == Outcome.UNKNOWN_TARGET || outcome == Outcome.UNKNOWN_CONDITION;
    }

    public static <T> Result evaluate(T request, List<Policy<T>> policies, Mode mode) {
        Objects.requireNonNull(request);
        Objects.requireNonNull(mode);
        var rules = List.copyOf(policies);
        var trace = new ArrayList<Check>(rules.size());
        boolean blocked = false;
        for (var rule : rules) {
            if (rule.kind() != Kind.REQUIREMENT) continue;
            var outcome = rule.check(request);
            trace.add(new Check(rule.id(), rule.name(), rule.kind(), outcome));
            if (blocks(outcome)) blocked = true;
        }

        boolean matched = false;
        for (var rule : rules) {
            if (rule.kind() != Kind.GRANT) continue;
            boolean skip = mode == Mode.STANDARD && (blocked || matched);
            var outcome = skip ? Outcome.SKIPPED : rule.check(request);
            trace.add(new Check(rule.id(), rule.name(), rule.kind(), outcome));
            if (outcome == Outcome.PASSED) matched = true;
        }
        return new Result(!blocked && matched ? Decision.PERMIT : Decision.DENY, trace);
    }
}
