package accessgraph.company;

import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Turns values into a short text that is the same only for equal values. Every value is written with its kind and length,
 * because the usual text of a list does not tell the one choice "Red, Blue" from the two choices "Red" and "Blue".
 */
final class Fingerprint {
    private Fingerprint() {}

    static String of(Object... parts) {
        var text = new StringBuilder();
        for (var part : parts) text.append(written(part));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String written(Object value) {
        return switch (value) {
            case null -> "-";
            case Optional<?> optional -> written(optional.orElse(null));
            // A set has no order of its own, and the one it happens to have changes when the server restarts.
            case Set<?> set -> group("set", set.stream().map(Fingerprint::written).sorted().toList());
            case Map<?, ?> map -> group("map", map.entrySet().stream().map(e -> written(e.getKey()) + written(e.getValue())).sorted().toList());
            case Collection<?> list -> group("list", list.stream().map(Fingerprint::written).toList());
            case Record parts -> group(parts.getClass().getSimpleName(), Arrays.stream(parts.getClass().getRecordComponents()).map(c -> written(read(parts, c))).toList());
            default -> group(value.getClass().getSimpleName(), List.of(value.toString()));
        };
    }

    private static String group(String kind, Collection<String> parts) {
        var text = new StringBuilder(kind).append('(').append(parts.size());
        for (var part : parts) text.append(' ').append(part.length()).append(':').append(part);
        return text.append(')').toString();
    }

    private static Object read(Record record, RecordComponent component) {
        try {
            return component.getAccessor().invoke(record);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
