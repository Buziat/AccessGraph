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
    public enum Outcome { PASSED, FAILED, UNKNOWN_TARGET, UNKNOWN_CONDITION, NOT_APPLICABLE, SKIPPED }

    public record Policy<T>(String name, Kind kind, Function<T, Truth> applies,
                            Function<T, Truth> condition) {
        public Policy {
            if (Objects.requireNonNull(name).isBlank()) throw new IllegalArgumentException("Empty name");
            Objects.requireNonNull(kind);
            Objects.requireNonNull(applies);
            Objects.requireNonNull(condition);
        }

        Outcome check(T request) {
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

    public record Check(String name, Kind kind, Outcome outcome) {}
    public record Result(Decision decision, List<Check> trace) {
        public Result { trace = List.copyOf(trace); }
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
            trace.add(new Check(rule.name(), rule.kind(), outcome));
            if (outcome != Outcome.PASSED && outcome != Outcome.NOT_APPLICABLE) blocked = true;
        }

        boolean matched = false;
        for (var rule : rules) {
            if (rule.kind() != Kind.GRANT) continue;
            boolean skip = mode == Mode.STANDARD && (blocked || matched);
            var outcome = skip ? Outcome.SKIPPED : rule.check(request);
            trace.add(new Check(rule.name(), rule.kind(), outcome));
            if (outcome == Outcome.PASSED) matched = true;
        }
        return new Result(!blocked && matched ? Decision.PERMIT : Decision.DENY, trace);
    }
}
