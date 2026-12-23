package accessgraph;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Immutable attribute values for one request, keyed by name such as "user.training_completed".
 * An absent key means the information is missing. That differs from false and from an empty list.
 * A list item is a single value or a record of named fields, such as one role assignment.
 */
public record Facts(Map<String, Object> values) {
    public Facts {
        values = values.entrySet().stream()
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, e -> normalize(e.getValue())));
    }

    public Optional<Object> get(String attribute) {
        return Optional.ofNullable(values.get(attribute));
    }

    /** Accepts the supported types only. Whole numbers become BigDecimal so 3 and 3.0 compare as equal. */
    static Object normalize(Object value) {
        return switch (value) {
            case null -> throw new IllegalArgumentException("Omit the attribute to represent missing information");
            case Boolean b -> b;
            case String s -> s;
            case BigDecimal n -> n;
            case Integer n -> BigDecimal.valueOf(n);
            case Long n -> BigDecimal.valueOf(n);
            case LocalDate d -> d;
            case List<?> items -> items.stream().map(Facts::normalizeItem).toList();
            default -> throw new IllegalArgumentException("Unsupported type " + value.getClass().getName());
        };
    }

    private static Object normalizeItem(Object item) {
        if (item instanceof Map<?, ?> fields) {
            return fields.entrySet().stream().collect(Collectors.toUnmodifiableMap(
                    e -> (String) e.getKey(), e -> normalizeSingle(e.getValue())));
        }
        return normalizeSingle(item);
    }

    private static Object normalizeSingle(Object value) {
        if (value instanceof List<?>) throw new IllegalArgumentException("Lists cannot contain lists");
        return normalize(value);
    }
}
