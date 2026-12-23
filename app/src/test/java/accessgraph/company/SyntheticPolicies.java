package accessgraph.company;

import java.util.ArrayList;
import java.util.List;
import accessgraph.AuthorizationEngine.Decision;
import accessgraph.AuthorizationEngine.Kind;
import accessgraph.Expression;
import accessgraph.Expression.*;
import accessgraph.company.Company.*;
import static accessgraph.Expression.Operator.EQUAL;
import static accessgraph.Expression.Operator.IN;

/**
 * Policies for measurements, shaped like the ones in the sample company. One in ten is a required rule. Half of all
 * policies are about another action. The others apply to Sally reading the API design, and only the chosen one lets her.
 */
final class SyntheticPolicies {
    private SyntheticPolicies() {}

    /** Which grant matches. Refused is like first, with a required rule that Sally does not meet. */
    enum Case {
        FIRST, MIDDLE, LAST, NONE, REFUSED;

        Decision expected() { return this == NONE || this == REFUSED ? Decision.DENY : Decision.PERMIT; }
    }

    static Company company(int count, Case which) {
        var sample = SampleCompany.create();
        return new Company(sample.name(), sample.departments(), sample.projects(), sample.roles(), sample.attributes(), sample.employees(), sample.resources(), rules(count, which));
    }

    static Request request() { return SampleCompany.request("sally", "read", "api"); }

    static List<Rule> rules(int count, Case which) {
        int required = count / 10, grants = count - required;
        int matching = switch (which) {
            case FIRST, REFUSED -> 0;
            case MIDDLE -> grants / 2;
            case LAST -> grants - 1;
            case NONE -> -1;
        };
        var rules = new ArrayList<Rule>();
        for (int i = 0; i < required; i++) rules.add(new Rule("required-" + i, "Required " + i, Kind.REQUIREMENT, true, action(i % 2 == 0 ? "read" : "approve"),
                new Compare(new Attribute("user.custom.training_completed"), EQUAL, new Literal(which != Case.REFUSED || i > 0))));
        for (int i = 0; i < grants; i++) rules.add(new Rule("grant-" + i, "Grant " + i, Kind.GRANT, true, action(i == matching || i % 2 == 0 ? "read" : "approve"),
                // Nobody in the company has the other scope, so the policy is worked through and does not match.
                SampleCompany.role("manager", "department", EQUAL, new Literal(i == matching ? "engineering" : "sales"))));
        return rules;
    }

    private static Expression action(String name) { return new Compare(new Attribute("request.action"), IN, new Literal(List.of(name))); }
}
