package accessgraph.company;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import accessgraph.Expression;
import accessgraph.Expression.*;

/**
 * Converts a policy condition to and from JSON. Reading is strict. An unexpected field is an error,
 * because ignoring a misspelled one could change what a policy means.
 */
public final class PolicyJson {
    /** Reads numbers as they are written, like AttributeJson. */
    private static final JsonMapper JSON = JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

    private PolicyJson() {}

    public static String write(Expression expression) {
        return JSON.writeValueAsString(toMap(expression));
    }

    public static Expression read(String json) {
        JsonNode node;
        try {
            node = JSON.readTree(json);
        } catch (JacksonException e) {
            throw new IllegalArgumentException("The policy is not valid JSON or is nested too deeply", e);
        }
        return expression(node, "policy");
    }

    /** Reads what someone sent. The path names this part of the policy in error messages. */
    public static Expression read(JsonNode node, String path) {
        checkValues(node, path);
        return expression(node, path);
    }

    /** Refuses numbers and text that cannot be saved as they are. */
    private static void checkValues(JsonNode node, String path) {
        if (node.isNumber()) AttributeJson.number(AttributeJson.decimal(node, path), path);
        if (node.isString() && node.stringValue().codePoints().anyMatch(c -> Character.getType(c) == Character.CONTROL || Character.getType(c) == Character.SURROGATE))
            throw error(path, "text cannot contain control characters");
        for (var child : node) checkValues(child, path);
    }

    public static Map<String, Object> toMap(Expression node) {
        return switch (node) {
            case And and -> Map.of("type", "and", "conditions", and.children().stream().map(PolicyJson::toMap).toList());
            case Or or -> Map.of("type", "or", "conditions", or.children().stream().map(PolicyJson::toMap).toList());
            case Not not -> Map.of("type", "not", "condition", toMap(not.child()));
            case Compare c -> Map.of("type", "compare", "left", toMap(c.left()),
                    "operator", c.operator().name().toLowerCase(), "right", toMap(c.right()));
            case AnyItem any -> Map.of("type", "any_item", "list", toMap(any.list()), "condition", toMap(any.condition()));
            case EveryItem every -> Map.of("type", "every_item", "list", toMap(every.list()), "condition", toMap(every.condition()));
            case HasItems has -> Map.of("type", "has_items", "list", toMap(has.list()));
        };
    }

    private static Map<String, Object> toMap(Operand operand) {
        return switch (operand) {
            case Attribute attribute -> Map.of("attribute", attribute.name());
            case ItemField field -> Map.of("item_field", field.name());
            case Item item -> Map.of("item", true);
            case Literal literal -> Map.of("value", literal.value() instanceof List<?> items
                    ? items.stream().map(PolicyJson::toValue).toList() : toValue(literal.value()));
        };
    }

    /** JSON has no date type, so a date is marked. Otherwise it would come back as text. */
    private static Object toValue(Object value) {
        return value instanceof LocalDate date ? Map.of("date", date.toString()) : value;
    }

    private static Expression expression(JsonNode node, String path) {
        var type = text(node, "type", path);
        return switch (type) {
            case "and" -> new And(conditions(node, path));
            case "or" -> new Or(conditions(node, path));
            case "not" -> {
                fields(node, path, "type", "condition");
                yield new Not(expression(node.get("condition"), path + ".condition"));
            }
            case "compare" -> {
                fields(node, path, "type", "left", "operator", "right");
                yield new Compare(operand(node.get("left"), path + ".left"), operator(node, path),
                        operand(node.get("right"), path + ".right"));
            }
            case "any_item" -> {
                fields(node, path, "type", "list", "condition");
                yield new AnyItem(operand(node.get("list"), path + ".list"),
                        expression(node.get("condition"), path + ".condition"));
            }
            case "every_item" -> {
                fields(node, path, "type", "list", "condition");
                yield new EveryItem(operand(node.get("list"), path + ".list"),
                        expression(node.get("condition"), path + ".condition"));
            }
            case "has_items" -> {
                fields(node, path, "type", "list");
                yield new HasItems(operand(node.get("list"), path + ".list"));
            }
            default -> throw error(path, "unknown condition type " + type);
        };
    }

    private static List<Expression> conditions(JsonNode node, String path) {
        fields(node, path, "type", "conditions");
        var list = node.get("conditions");
        if (!list.isArray() || list.isEmpty()) throw error(path, "a group needs at least one condition");
        var conditions = new ArrayList<Expression>();
        for (var child : list) conditions.add(expression(child, path + ".conditions[" + conditions.size() + "]"));
        return conditions;
    }

    private static Operator operator(JsonNode node, String path) {
        var name = text(node, "operator", path);
        for (var operator : Operator.values()) if (operator.name().toLowerCase().equals(name)) return operator;
        throw error(path, "unknown operator " + name);
    }

    private static Operand operand(JsonNode node, String path) {
        if (!node.isObject() || node.size() != 1) throw error(path, "expected one attribute, item or value");
        if (node.has("attribute")) return new Attribute(text(node, "attribute", path));
        if (node.has("item_field")) return new ItemField(text(node, "item_field", path));
        if (node.has("item") && node.get("item").isBoolean() && node.get("item").booleanValue()) return new Item();
        if (!node.has("value")) throw error(path, "expected one attribute, item or value");
        var value = node.get("value");
        if (!value.isArray()) return new Literal(value(value, path));
        var items = new ArrayList<Object>();
        for (var item : value) items.add(value(item, path));
        return new Literal(items);
    }

    private static Object value(JsonNode node, String path) {
        if (node.isBoolean()) return node.booleanValue();
        if (node.isString()) return node.stringValue();
        if (node.isNumber()) return AttributeJson.plain(node.decimalValue());
        if (node.isObject()) {
            fields(node, path, "date");
            try {
                return LocalDate.parse(text(node, "date", path));
            } catch (DateTimeException e) {
                throw error(path, "expected a real date such as 2027-01-05");
            }
        }
        throw error(path, "unsupported value " + node);
    }

    private static String text(JsonNode node, String field, String path) {
        var value = node.get(field);
        if (value == null || !value.isString() || value.stringValue().isBlank()) throw error(path, "needs text for " + field);
        return value.stringValue();
    }

    private static void fields(JsonNode node, String path, String... expected) {
        var actual = Set.copyOf(node.propertyNames());
        if (!actual.equals(Set.of(expected)))
            throw error(path, "expected the fields " + String.join(", ", expected) + " and found " + String.join(", ", actual));
    }

    static IllegalArgumentException error(String path, String message) {
        return new IllegalArgumentException(path + ": " + message);
    }
}
