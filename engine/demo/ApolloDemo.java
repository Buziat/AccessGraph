package accessgraph;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.StringJoiner;
import static accessgraph.AuthorizationEngine.*;
import static accessgraph.AuthorizationEngine.Truth.*;
import static accessgraph.AuthorizationEngine.Kind.*;

/** Export real Java traces for the fixed request "Sally reads Apollo Documentation". */
public final class ApolloDemo {
    record Facts(Truth training, Truth engineering, Truth apollo) {}

    private static final java.util.List<Policy<Facts>> RULES = java.util.List.of(
        new Policy<>("Training completed", REQUIREMENT, r -> TRUE, Facts::training),
        new Policy<>("Engineering membership", GRANT, r -> TRUE, Facts::engineering),
        new Policy<>("Apollo membership", GRANT, r -> TRUE, Facts::apollo)
    );

    public static void main(String[] args) throws IOException {
        var rows = new StringJoiner(",\n", "{", "}");
        int count = 0;
        for (var training : Truth.values()) for (var engineering : new Truth[]{TRUE, FALSE})
        for (var apollo : new Truth[]{TRUE, FALSE}) for (var mode : Mode.values()) {
            var facts = new Facts(training, engineering, apollo);
            var result = evaluate(facts, RULES, mode);
            var key = String.join("-", training.name(), engineering.name(), apollo.name(), mode.name());
            var outcomes = new StringJoiner(",", "[", "]");
            outcomes.add(quote(result.decision().name()));
            for (var check : result.trace()) outcomes.add(quote(check.outcome().name()));
            rows.add(quote(key) + ":" + outcomes);
            count++;
        }
        var html = Files.readString(Path.of(args[0])).replace("/*TRACES*/", rows.toString());
        Files.writeString(Path.of(args[1]), html);
        System.out.println("Exported " + count + " Java traces to " + args[1]);
    }

    // Only fixed enum identifiers and their hyphen-separated combinations reach this method.
    private static String quote(String value) {
        return "\"" + value + "\"";
    }
}
