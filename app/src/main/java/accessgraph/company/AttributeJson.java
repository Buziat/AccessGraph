package accessgraph.company;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import accessgraph.company.AttributeDefinition.Type;

/** Converts custom attribute values to and from JSON. The definition says what a value should be. */
final class AttributeJson {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private AttributeJson() {}

    static String write(Map<String, Object> custom) {
        var json = new HashMap<String, Object>();
        custom.forEach((key, value) -> json.put(key, value instanceof List<?> items
                ? items.stream().map(AttributeJson::toJsonValue).toList() : toJsonValue(value)));
        return JSON.writeValueAsString(json);
    }

    /** JSON has no date type. The attribute's definition turns the text back into a date when reading. */
    private static Object toJsonValue(Object value) {
        return value instanceof LocalDate date ? date.toString() : value;
    }

    static Map<String, Object> read(String json, Map<String, AttributeDefinition> attributes) {
        return read(JSON.readTree(json), attributes);
    }

    /** A value that was never recorded is left out. It is not written as null. */
    static Map<String, Object> read(JsonNode json, Map<String, AttributeDefinition> attributes) {
        if (!json.isObject()) throw new IllegalArgumentException("Attributes need a name for each value");
        var custom = new HashMap<String, Object>();
        for (var entry : json.properties()) {
            var definition = attributes.get(entry.getKey());
            if (definition == null) throw new IllegalArgumentException("Undefined attribute " + entry.getKey());
            custom.put(entry.getKey(), read(entry.getValue(), definition.type(), definition));
        }
        return custom;
    }

    private static Object read(JsonNode node, Type type, AttributeDefinition definition) {
        boolean matches = switch (type) {
            case BOOLEAN -> node.isBoolean();
            case NUMBER -> node.isNumber();
            case STRING, DATE, ENUMERATION -> node.isString();
            case LIST -> node.isArray();
        };
        if (!matches) throw new IllegalArgumentException(definition.label() + " needs a value of type " + type.name().toLowerCase());
        return switch (type) {
            case BOOLEAN -> node.booleanValue();
            case NUMBER -> node.decimalValue();
            case STRING, ENUMERATION -> node.stringValue();
            case DATE -> date(node.stringValue(), definition);
            case LIST -> {
                var items = new ArrayList<Object>();
                for (var item : node) items.add(read(item, definition.itemType().orElseThrow(), definition));
                yield items;
            }
        };
    }

    private static LocalDate date(String text, AttributeDefinition definition) {
        try {
            return LocalDate.parse(text);
        } catch (java.time.format.DateTimeParseException e) {
            throw new IllegalArgumentException(definition.label() + " needs a real date such as 2027-01-05");
        }
    }
}
