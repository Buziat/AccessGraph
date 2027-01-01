package accessgraph.company;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import accessgraph.company.AttributeDefinition.Type;

/** Converts custom attribute values to and from JSON. The definition says what a value should be. */
final class AttributeJson {
    /** Reads numbers as they are written. Otherwise 0.000001 would come back with digits that nobody typed. */
    private static final JsonMapper JSON = JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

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

    /** Returns the values after an edit. The edit names only what changes, and null clears a value. */
    static Map<String, Object> update(Map<String, Object> current, JsonNode edit, Map<String, AttributeDefinition> attributes) {
        if (!edit.isObject()) throw new IllegalArgumentException("Attributes need a name for each value");
        var changed = new HashMap<>(current);
        var values = JSON.createObjectNode();
        for (var entry : edit.properties()) {
            if (!entry.getValue().isNull()) values.set(entry.getKey(), entry.getValue());
            else if (attributes.containsKey(entry.getKey())) changed.remove(entry.getKey());
            else throw new IllegalArgumentException("Undefined attribute " + entry.getKey());
        }
        changed.putAll(read(values, attributes));
        return changed;
    }

    /** Keeps numbers to a size that every part of the application stores exactly. */
    static BigDecimal number(BigDecimal value, String label) {
        // Checks the rough size first, because writing out a number such as 1e999999 would take a million digits.
        if (Math.abs((long) value.scale()) <= 100 && value.precision() <= 100) {
            var plain = plain(value);
            if (plain.scale() <= 6 && plain.precision() <= 15) return plain;
        }
        throw new IllegalArgumentException(label + " needs a number with at most 15 digits, 6 of them after the point");
    }

    /** One way to write each number, so that 5 and 5.0 are the same value. */
    static BigDecimal plain(BigDecimal value) {
        var stripped = value.stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0) : stripped;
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
            case NUMBER -> number(decimal(node, definition.label()), definition.label());
            case STRING, ENUMERATION -> node.stringValue();
            case DATE -> date(node.stringValue(), definition);
            case LIST -> {
                var items = new ArrayList<Object>();
                for (var item : node) items.add(read(item, definition.itemType().orElseThrow(), definition));
                yield items;
            }
        };
    }

    /** A number that is too large for the parser arrives as infinity. */
    static BigDecimal decimal(JsonNode node, String label) {
        try {
            return node.decimalValue();
        } catch (JacksonException e) {
            throw new IllegalArgumentException(label + " needs a smaller number");
        }
    }

    private static LocalDate date(String text, AttributeDefinition definition) {
        try {
            return LocalDate.parse(text);
        } catch (java.time.format.DateTimeParseException e) {
            throw new IllegalArgumentException(definition.label() + " needs a real date such as 2027-01-05");
        }
    }
}
