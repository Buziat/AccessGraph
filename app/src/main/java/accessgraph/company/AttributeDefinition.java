package accessgraph.company;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/** A custom employee attribute. Lists declare the type of their items. Enumerations declare their options. */
public record AttributeDefinition(String label, Type type, Optional<Type> itemType, List<String> options) {
    public enum Type { BOOLEAN, STRING, NUMBER, DATE, ENUMERATION, LIST }

    public AttributeDefinition {
        options = List.copyOf(options);
        if (itemType.isPresent() != (type == Type.LIST) || itemType.equals(Optional.of(Type.LIST)))
            throw new IllegalArgumentException("A list needs one single-value item type, and only a list has one");
        if ((itemType.orElse(type) == Type.ENUMERATION) == options.isEmpty())
            throw new IllegalArgumentException("An enumeration needs options, and only an enumeration has them");
    }

    public static AttributeDefinition of(String label, Type type) {
        return new AttributeDefinition(label, type, Optional.empty(), List.of());
    }

    public boolean accepts(Object value) {
        return type == Type.LIST
                ? value instanceof List<?> items && items.stream().allMatch(item -> accepts(itemType.orElseThrow(), item))
                : accepts(type, value);
    }

    private boolean accepts(Type expected, Object value) {
        return switch (expected) {
            case BOOLEAN -> value instanceof Boolean;
            case STRING -> value instanceof String;
            case NUMBER -> value instanceof BigDecimal;
            case DATE -> value instanceof LocalDate;
            case ENUMERATION -> value instanceof String option && options.contains(option);
            case LIST -> false;
        };
    }
}
