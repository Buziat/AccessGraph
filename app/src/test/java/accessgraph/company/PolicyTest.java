package accessgraph.company;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import accessgraph.AuthorizationEngine.Kind;
import accessgraph.Expression;
import accessgraph.Expression.*;
import accessgraph.company.AttributeDefinition.Type;
import accessgraph.company.Company.Rule;
import static accessgraph.Expression.Operator.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Reading, writing and checking policies. Needs no database. */
class PolicyTest {
    private static final Map<String, AttributeDefinition> ATTRIBUTES = Map.of(
            "trained", AttributeDefinition.of("Trained", Type.BOOLEAN),
            "limit", AttributeDefinition.of("Limit", Type.NUMBER),
            "hired", AttributeDefinition.of("Hired", Type.DATE),
            "level", new AttributeDefinition("Level", Type.ENUMERATION, Optional.empty(), List.of("basic", "advanced")),
            "expiry_dates", new AttributeDefinition("Expiry dates", Type.LIST, Optional.of(Type.DATE), List.of()));

    private static Expression compare(String attribute, Operator operator, Object value) {
        return new Compare(new Attribute(attribute), operator, new Literal(value));
    }

    private static Set<String> check(Expression applies, Expression condition) {
        return PolicyCheck.check(new Rule("p", "P", Kind.GRANT, true, applies, condition), ATTRIBUTES);
    }

    private static void rejects(String reason, Expression condition) {
        var valid = compare("user.custom.trained", EQUAL, true);
        // A mistake in the target is as serious as one in the condition.
        for (var error : List.of(assertThrows(IllegalArgumentException.class, () -> check(valid, condition)),
                assertThrows(IllegalArgumentException.class, () -> check(condition, valid))))
            assertTrue(error.getMessage().contains(reason), error.getMessage());
    }

    private static void rejectsJson(String reason, String json) {
        var error = assertThrows(IllegalArgumentException.class, () -> PolicyJson.read(json));
        assertTrue(error.getMessage().contains(reason), error.getMessage());
    }

    @Test
    void everyKindOfConditionSurvivesJson() {
        for (var rule : SampleCompany.defaultRules()) {
            assertEquals(rule.applies(), PolicyJson.read(PolicyJson.write(rule.applies())));
            assertEquals(rule.condition(), PolicyJson.read(PolicyJson.write(rule.condition())));
        }
        var date = LocalDate.of(2027, 1, 5);
        var everything = new Or(List.of(new Not(new HasItems(new Attribute("user.projects"))),
                new EveryItem(new Attribute("user.custom.expiry_dates"), new Compare(new Item(), GREATER, new Literal(date))),
                new AnyItem(new Attribute("user.roles"), new Compare(new ItemField("role"), IN, new Literal(List.of("lead", "manager")))),
                compare("user.custom.hired", IN, List.of(date)), compare("user.custom.limit", LESS_OR_EQUAL, 5000),
                // Text that looks like a date must stay text.
                compare("user.id", NOT_EQUAL, "2027-01-05")));
        assertEquals(everything, PolicyJson.read(PolicyJson.write(everything)));
        assertEquals(Set.of("expiry_dates", "hired", "limit"), check(everything, everything));
    }

    @Test
    void readingIsStrict() {
        rejectsJson("not valid JSON", "{");
        rejectsJson("needs text for type", "{}");
        rejectsJson("unknown condition type xor", "{\"type\":\"xor\"}");
        rejectsJson("at least one condition", "{\"type\":\"and\",\"conditions\":[]}");
        rejectsJson("expected the fields", "{\"type\":\"has_items\",\"list\":{\"attribute\":\"user.roles\"},\"negate\":true}");
        rejectsJson("policy.conditions[0].condition: needs text for type",
                "{\"type\":\"or\",\"conditions\":[{\"type\":\"not\",\"condition\":{}}]}");
        rejectsJson("unknown operator like", "{\"type\":\"compare\",\"left\":{\"item\":true},\"operator\":\"like\",\"right\":{\"item\":true}}");
        rejectsJson("real date", "{\"type\":\"has_items\",\"list\":{\"value\":[{\"date\":\"2027-02-30\"}]}}");
        rejectsJson("unsupported value", "{\"type\":\"has_items\",\"list\":{\"value\":null}}");
    }

    @Test
    void mistakesAreRejected() {
        rejects("restrcted is not one of", compare("resource.sensitivity", EQUAL, "restrcted"));
        rejects("delete is not one of", compare("request.action", IN, List.of("read", "delete")));
        rejects("expert is not one of", compare("user.custom.level", EQUAL, "expert"));
        rejects("unknown attribute user.department", compare("user.department", EQUAL, "backend"));
        rejects("unknown custom attribute training", compare("user.custom.training", EQUAL, true));
        rejects("cannot compare", compare("user.custom.trained", EQUAL, "true"));
        rejects("cannot compare", compare("user.custom.hired", LESS, "2027-01-05"));
        rejects("have no order", compare("user.custom.level", GREATER, "basic"));
        rejects("Use a list check", compare("user.departments", EQUAL, "backend"));
        rejects("IN needs a list", compare("user.id", IN, "sally"));
        rejects("at least one", compare("user.id", IN, List.of()));
        rejects("same type", compare("user.id", IN, List.of("sally", 1)));
        rejects("expected a list", new HasItems(new Attribute("user.id")));
        rejects("no list item here", new Compare(new Item(), EQUAL, new Literal("x")));
        rejects("with the field rank", new AnyItem(new Attribute("user.roles"),
                new Compare(new ItemField("rank"), EQUAL, new Literal("x"))));
        rejects("with the field role", new AnyItem(new Attribute("user.projects"),
                new Compare(new ItemField("role"), EQUAL, new Literal("x"))));
        // A bad branch is found even when evaluation would never reach it.
        rejects("unknown attribute", new Or(List.of(compare("user.custom.trained", EQUAL, true), compare("nope", EQUAL, 1))));
    }

    @Test
    void dependenciesCoverBothPartsAndBothSides() {
        var reversed = new Compare(new Literal(5000), GREATER, new Attribute("user.custom.limit"));
        var twice = new And(List.of(compare("user.custom.trained", EQUAL, true), new Not(compare("user.custom.trained", EQUAL, false))));
        assertEquals(Set.of("limit", "trained"), check(reversed, twice));
        assertEquals(Set.of(), check(compare("user.id", EQUAL, "sally"), compare("resource.type", EQUAL, "plan")));
    }

    @Test
    void depthHasAPracticalLimit() {
        Expression tree = compare("user.id", EQUAL, "sally");
        for (int depth = 1; depth < PolicyCheck.MAX_DEPTH; depth++) tree = new And(List.of(tree));
        check(tree, tree);
        assertEquals(PolicyJson.write(tree), PolicyJson.write(PolicyJson.read(PolicyJson.write(tree))));
        rejects("levels deep", new And(List.of(tree)));
        rejectsJson("nested too deeply", "{\"type\":\"not\",\"condition\":".repeat(5000) + "{}" + "}".repeat(5000));
    }
}
