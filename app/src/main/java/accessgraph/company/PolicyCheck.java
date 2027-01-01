package accessgraph.company;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import accessgraph.Expression;
import accessgraph.Expression.*;
import accessgraph.company.AttributeDefinition.Type;
import accessgraph.company.Company.Rule;
import accessgraph.company.Company.ScopeType;
import static java.util.Map.entry;

/**
 * Checks a policy against the facts it can use, and finds the custom attributes it depends on.
 *
 * <p>This matters most for a mandatory requirement. If its target contains a typo, the requirement
 * never applies, and access it should have blocked is allowed without any error.
 */
final class PolicyCheck {
    /** A practical limit, not a rule about policies. JSON parsers also limit how deep a document can go. */
    static final int MAX_DEPTH = 200;
    static final String CUSTOM = "user.custom.";

    /** What a value looks like. A list has an item. A record has fields and no type. */
    private record Shape(Type type, List<String> options, Shape item, Map<String, Shape> fields) {
        static Shape of(Type type) { return new Shape(type, List.of(), null, Map.of()); }
        static Shape oneOf(String... options) { return new Shape(Type.ENUMERATION, List.of(options), null, Map.of()); }
        static Shape listOf(Shape item) { return new Shape(Type.LIST, List.of(), item, Map.of()); }
        static Shape record(Map<String, Shape> fields) { return new Shape(null, List.of(), null, fields); }
        static Shape of(AttributeDefinition definition) {
            var single = new Shape(definition.itemType().orElse(definition.type()), definition.options(), null, Map.of());
            return definition.type() == Type.LIST ? listOf(single) : single;
        }

        boolean isSingle() { return type != null && type != Type.LIST; }
        /** An enumeration holds text, so the two can be compared. */
        Type comparable() { return type == Type.ENUMERATION ? Type.STRING : type; }
    }

    private static final Shape TEXT = Shape.of(Type.STRING);
    /** Every fact that Company.facts supplies, apart from custom attributes. */
    private static final Map<String, Shape> FACTS = Map.ofEntries(
            entry("user.id", TEXT),
            entry("user.departments", Shape.listOf(TEXT)),
            entry("user.projects", Shape.listOf(TEXT)),
            entry("user.roles", Shape.listOf(Shape.record(Map.of("role", TEXT, "scope", TEXT,
                    "scope_type", Shape.oneOf("company", "department", "project"))))),
            entry("resource.id", TEXT),
            // Administrative actions concern the company itself.
            entry("resource.type", Shape.oneOf(Stream.concat(Company.DOCUMENT_TYPES.stream(), Stream.of("company"))
                    .toArray(String[]::new))),
            entry("resource.sensitivity", Shape.oneOf(Company.SENSITIVITIES.toArray(String[]::new))),
            entry("resource.owner_type", Shape.oneOf("employee", "department", "project")),
            entry("resource.owner", TEXT),
            entry("resource.owner_departments", Shape.listOf(TEXT)),
            entry("resource.projects", Shape.listOf(TEXT)),
            entry("resource.departments", Shape.listOf(TEXT)),
            entry("resource.department_paths", Shape.listOf(TEXT)),
            entry("request.action", Shape.oneOf(Stream.concat(Company.DOCUMENT_ACTIONS.stream(),
                    Company.ADMINISTRATIVE_ACTIONS.stream()).sorted().toArray(String[]::new))),
            entry("request.project", TEXT),
            // The people who may give out the role being assigned.
            entry("request.role_givers", Shape.listOf(TEXT)),
            // The fact being recorded, and the people chosen to record it.
            entry("request.fact", TEXT),
            entry("request.recorders", Shape.listOf(TEXT)),
            // For approvals, the nearest people in charge and everyone in charge above them.
            entry("request.in_charge", Shape.listOf(TEXT)),
            entry("request.higher_up", Shape.listOf(TEXT)),
            entry("request.date", Shape.of(Type.DATE)));

    static Set<String> facts() { return FACTS.keySet(); }

    /**
     * What a policy can name by its id, and the facts that hold such an id. An owner and a role's scope can be either
     * kind of place, so those count as both.
     */
    enum Named {
        DEPARTMENT("user.departments", "resource.departments", "resource.owner_departments", "resource.department_paths", "resource.owner", "item.scope"),
        PROJECT("user.projects", "resource.projects", "request.project", "resource.owner", "item.scope"),
        DOCUMENT("resource.id"),
        FACT("request.fact");

        private final Set<String> facts;

        Named(String... facts) { this.facts = Set.of(facts); }

        static Named of(ScopeType type) { return type == ScopeType.DEPARTMENT ? DEPARTMENT : PROJECT; }

        String word() { return name().toLowerCase(); }
    }

    /** Whether any part of the policy names this. A policy names a fact about people also by using it. */
    static boolean names(Rule rule, Named type, String id) {
        return names(rule.applies(), type, id, null) || names(rule.condition(), type, id, null);
    }

    /** The list is the one whose items this part looks at, if there is one. */
    private static boolean names(Expression node, Named type, String id, Operand list) {
        return switch (node) {
            case And and -> and.children().stream().anyMatch(child -> names(child, type, id, list));
            case Or or -> or.children().stream().anyMatch(child -> names(child, type, id, list));
            case Not not -> names(not.child(), type, id, list);
            case AnyItem any -> uses(any.list(), type, id) || names(any.condition(), type, id, any.list());
            case EveryItem every -> uses(every.list(), type, id) || names(every.condition(), type, id, every.list());
            case HasItems has -> uses(has.list(), type, id);
            case Compare c -> {
                var left = c.left() instanceof Item ? list : c.left();
                var right = c.right() instanceof Item ? list : c.right();
                yield uses(left, type, id) || uses(right, type, id) || compares(left, right, type, id) || compares(right, left, type, id);
            }
        };
    }

    private static boolean uses(Operand operand, Named type, String id) {
        return type == Named.FACT && operand instanceof Attribute(var name) && name.equals(CUSTOM + id);
    }

    private static boolean compares(Operand fact, Operand value, Named type, String id) {
        var name = switch (fact) {
            case Attribute attribute -> attribute.name();
            case ItemField field -> "item." + field.name();
            case null, default -> "";
        };
        return type.facts.contains(name) && value instanceof Literal(var written) && (written.equals(id) || written instanceof List<?> ids && ids.contains(id));
    }

    private final Map<String, AttributeDefinition> attributes;
    private final Set<String> dependencies = new HashSet<>();

    private PolicyCheck(Map<String, AttributeDefinition> attributes) { this.attributes = attributes; }

    /** Returns the keys of the custom attributes used anywhere in the policy. Throws if any part is invalid. */
    static Set<String> check(Rule rule, Map<String, AttributeDefinition> attributes) {
        var check = new PolicyCheck(attributes);
        check.visit(rule.applies(), null, rule.id() + ".applies", 1);
        check.visit(rule.condition(), null, rule.id() + ".condition", 1);
        return check.dependencies;
    }

    private void visit(Expression node, Shape item, String path, int depth) {
        if (depth > MAX_DEPTH) throw PolicyJson.error(path, "nested more than " + MAX_DEPTH + " levels deep");
        switch (node) {
            case And and -> visitAll(and.children(), item, path, depth);
            case Or or -> visitAll(or.children(), item, path, depth);
            case Not not -> visit(not.child(), item, path + ".condition", depth + 1);
            case Compare c -> compare(c, item, path);
            case AnyItem any -> visit(any.condition(), list(any.list(), item, path), path + ".condition", depth + 1);
            case EveryItem every -> visit(every.condition(), list(every.list(), item, path), path + ".condition", depth + 1);
            case HasItems has -> list(has.list(), item, path);
        }
    }

    private void visitAll(List<Expression> children, Shape item, String path, int depth) {
        for (int i = 0; i < children.size(); i++) visit(children.get(i), item, path + ".conditions[" + i + "]", depth + 1);
    }

    private void compare(Compare c, Shape item, String path) {
        var left = shape(c.left(), item, path + ".left");
        var right = shape(c.right(), item, path + ".right");
        if (c.operator() == Operator.IN) {
            if (right.type() != Type.LIST) throw PolicyJson.error(path + ".right", "IN needs a list");
            right = right.item();
        }
        if (!left.isSingle()) throw PolicyJson.error(path + ".left", "expected a single value. Use a list check for a list");
        if (!right.isSingle()) throw PolicyJson.error(path + ".right", "expected a single value. Use a list check for a list");
        if (left.comparable() != right.comparable())
            throw PolicyJson.error(path, "cannot compare " + left.type() + " with " + right.type());
        boolean ordered = left.type() == Type.NUMBER || left.type() == Type.DATE;
        switch (c.operator()) {
            case LESS, LESS_OR_EQUAL, GREATER, GREATER_OR_EQUAL -> {
                if (!ordered) throw PolicyJson.error(path, left.type() + " values have no order");
            }
            case EQUAL, NOT_EQUAL, IN -> { }
        }
        options(left, c.right(), path + ".right");
        options(right, c.left(), path + ".left");
    }

    /** Catches a misspelled option, which would otherwise never match. */
    private static void options(Shape shape, Operand other, String path) {
        if (shape.type() != Type.ENUMERATION || !(other instanceof Literal literal)) return;
        for (var value : literal.value() instanceof List<?> list ? list : List.of(literal.value())) {
            if (!shape.options().contains(value))
                throw PolicyJson.error(path, value + " is not one of " + String.join(", ", shape.options()));
        }
    }

    private Shape list(Operand operand, Shape item, String path) {
        var shape = shape(operand, item, path + ".list");
        if (shape.type() != Type.LIST) throw PolicyJson.error(path + ".list", "expected a list");
        return shape.item();
    }

    private Shape shape(Operand operand, Shape item, String path) {
        return switch (operand) {
            case Attribute attribute when attribute.name().startsWith(CUSTOM) -> {
                var key = attribute.name().substring(CUSTOM.length());
                var definition = attributes.get(key);
                if (definition == null) throw PolicyJson.error(path, "unknown custom attribute " + key);
                dependencies.add(key);
                yield Shape.of(definition);
            }
            case Attribute attribute -> {
                var shape = FACTS.get(attribute.name());
                if (shape == null) throw PolicyJson.error(path, "unknown attribute " + attribute.name());
                yield shape;
            }
            case Item whole -> {
                if (item == null) throw PolicyJson.error(path, "there is no list item here");
                yield item;
            }
            case ItemField field -> {
                var shape = item == null ? null : item.fields().get(field.name());
                if (shape == null) throw PolicyJson.error(path, "there is no list item with the field " + field.name());
                yield shape;
            }
            case Literal literal -> literal(literal.value(), path);
        };
    }

    private static Shape literal(Object value, String path) {
        return switch (value) {
            case Boolean b -> Shape.of(Type.BOOLEAN);
            case String s -> TEXT;
            case BigDecimal n -> Shape.of(Type.NUMBER);
            case LocalDate d -> Shape.of(Type.DATE);
            case List<?> items -> {
                if (items.isEmpty()) throw PolicyJson.error(path, "a list of values needs at least one");
                var shapes = items.stream().map(i -> literal(i, path)).distinct().toList();
                if (shapes.size() != 1 || !shapes.getFirst().isSingle())
                    throw PolicyJson.error(path, "all values in a list must have the same type");
                yield Shape.listOf(shapes.getFirst());
            }
            default -> throw PolicyJson.error(path, "unsupported value");
        };
    }
}
