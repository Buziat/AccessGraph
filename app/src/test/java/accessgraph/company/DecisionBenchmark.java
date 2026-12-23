package accessgraph.company;

import java.util.List;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;
import accessgraph.AuthorizationEngine;
import accessgraph.AuthorizationEngine.Policy;
import accessgraph.AuthorizationEngine.Result;
import accessgraph.Facts;

/** Measures the engine alone, with the facts and policies already in memory. See docs/measurements.md. */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Fork(2)
@Warmup(iterations = 3, time = 300, timeUnit = TimeUnit.MILLISECONDS)
@Measurement(iterations = 5, time = 200, timeUnit = TimeUnit.MILLISECONDS)
public class DecisionBenchmark {
    @Param({"10", "100", "1000"}) public int policies;
    @Param({"FIRST", "MIDDLE", "LAST", "NONE", "REFUSED"}) public String matching;
    @Param({"STANDARD", "EXPLAIN"}) public String mode;

    private Facts facts;
    private List<Policy<Facts>> compiled;
    private AuthorizationEngine.Mode chosen;

    @Setup
    public void prepare() {
        var which = SyntheticPolicies.Case.valueOf(matching);
        var company = SyntheticPolicies.company(policies, which);
        chosen = AuthorizationEngine.Mode.valueOf(mode);
        facts = company.facts(SyntheticPolicies.request());
        compiled = company.rules().stream().map(r -> new Policy<Facts>(r.name(), r.kind(), r.applies()::evaluate, r.condition()::evaluate)).toList();
        if (decide().decision() != which.expected()) throw new IllegalStateException("Wrong decision");
    }

    @Benchmark
    public Result decide() { return AuthorizationEngine.evaluate(facts, compiled, chosen); }
}
