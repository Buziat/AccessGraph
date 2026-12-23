package accessgraph;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import accessgraph.AuthorizationEngine.Truth;
import static accessgraph.AuthorizationEngine.Truth.*;

/**
 * A policy condition stored as a tree of data instead of Java code.
 *
 * <p>Missing information makes a comparison UNKNOWN. An unknown part affects its group only when it
 * could change the group's result: FALSE decides an AND, TRUE decides an OR, and NOT UNKNOWN is UNKNOWN.
 */
public sealed interface Expression {
    record And(List<Expression> children) implements Expression {
        public And { children = nonEmpty(children); }
    }
    record Or(List<Expression> children) implements Expression {
        public Or { children = nonEmpty(children); }
    }
    record Not(Expression child) implements Expression {
        public Not { Objects.requireNonNull(child); }
    }
    /** Compares two single values, or with IN tests whether the right-hand list contains the left value. */
    record Compare(Operand left, Operator operator, Operand right) implements Expression {
        public Compare {
            Objects.requireNonNull(left);
            Objects.requireNonNull(operator);
            Objects.requireNonNull(right);
        }
    }
    /**
     * True when at least one item meets the whole condition. An empty list is FALSE.
     * The condition refers to the item being checked through {@link Item} and {@link ItemField}.
     */
    record AnyItem(Operand list, Expression condition) implements Expression {
        public AnyItem {
            Objects.requireNonNull(list);
            Objects.requireNonNull(condition);
        }
    }
    /** True when every item meets the whole condition. An empty list is UNKNOWN. */
    record EveryItem(Operand list, Expression condition) implements Expression {
        public EveryItem {
            Objects.requireNonNull(list);
            Objects.requireNonNull(condition);
        }
    }
    /** True when the list has at least one item. An empty list is FALSE. */
    record HasItems(Operand list) implements Expression {
        public HasItems { Objects.requireNonNull(list); }
    }

    enum Operator { EQUAL, NOT_EQUAL, LESS, LESS_OR_EQUAL, GREATER, GREATER_OR_EQUAL, IN }

    sealed interface Operand {}
    record Attribute(String name) implements Operand {
        public Attribute {
            if (name.isBlank()) throw new IllegalArgumentException("Empty attribute name");
        }
    }
    record Literal(Object value) implements Operand {
        public Literal { value = Facts.normalize(value); }
    }

    /** The item being checked by the nearest enclosing AnyItem or EveryItem. */
    record Item() implements Operand {}
    /** One field of that item, such as the role in a role assignment. */
    record ItemField(String name) implements Operand {
        public ItemField {
            if (name.isBlank()) throw new IllegalArgumentException("Empty field name");
        }
    }

    /** Why a node has its value. GROUP marks a node whose value comes from the findings below it. */
    enum Reason { GROUP, COMPARED, MISSING, EMPTY_LIST, TYPE_MISMATCH }
    /** The item is null outside a list check. */
    record Finding(int depth, Expression node, Object item, Truth value, Reason reason) {}

    /** Computes the result, skipping parts that cannot change it. */
    default Truth evaluate(Facts facts) {
        return Evaluation.run(this, facts, null);
    }

    /** Evaluates every node. Returns findings parent first, so the first entry is the overall result. */
    default List<Finding> explain(Facts facts) {
        var findings = new ArrayList<Finding>();
        Evaluation.run(this, facts, findings);
        return List.copyOf(findings);
    }

    private static List<Expression> nonEmpty(List<Expression> children) {
        if (children.isEmpty()) throw new IllegalArgumentException("A group needs at least one condition");
        return List.copyOf(children);
    }
}

/** Walks an expression with an explicit stack, so deep nesting cannot overflow the call stack. */
final class Evaluation {
    private Evaluation() {}

    private record Leaf(Truth value, Expression.Reason reason) {}

    private static final class Frame {
        final Expression node;
        final Object item;
        final List<Expression> children;
        /** For a list check, the one child condition runs once per item. Otherwise null. */
        final List<?> items;
        final int index;
        int next;
        Truth value;

        Frame(Expression node, Object item, List<Expression> children, List<?> items, int index) {
            this.node = node;
            this.item = item;
            this.children = children;
            this.items = items;
            this.index = index;
            this.value = any() ? FALSE : TRUE;
        }

        boolean any() { return node instanceof Expression.Or || node instanceof Expression.AnyItem; }

        boolean finished() { return next == (items == null ? children.size() : items.size()); }

        void include(Truth child) {
            value = node instanceof Expression.Not ? not(child) : any() ? or(value, child) : and(value, child);
        }

        boolean decided() {
            return !(node instanceof Expression.Not) && value == (any() ? TRUE : FALSE);
        }
    }

    /** Pass a list to visit every node and collect findings, or null to stop as soon as a group is decided. */
    static Truth run(Expression root, Facts facts, List<Expression.Finding> findings) {
        Objects.requireNonNull(facts);
        var stack = new ArrayDeque<Frame>();
        var node = root;
        Object item = null;
        while (true) {
            Truth result = null;
            int index = findings == null ? 0 : findings.size();
            var frame = open(node, item, facts, index);
            if (frame != null) {
                stack.push(frame);
                // Reserve the parent's place. Its value is known once its children finish.
                if (findings != null) findings.add(null);
            } else {
                var leaf = leaf(node, item, facts);
                result = leaf.value();
                if (findings != null)
                    findings.add(new Expression.Finding(stack.size(), node, item, result, leaf.reason()));
            }

            node = null;
            while (node == null) {
                if (stack.isEmpty()) return result;
                frame = stack.peek();
                if (result != null) frame.include(result);
                if (!frame.finished() && (findings != null || !frame.decided())) {
                    node = frame.items == null ? frame.children.get(frame.next) : frame.children.getFirst();
                    item = frame.items == null ? frame.item : frame.items.get(frame.next);
                    frame.next++;
                } else {
                    stack.pop();
                    result = frame.value;
                    if (findings != null) findings.set(frame.index, new Expression.Finding(
                            stack.size(), frame.node, frame.item, result, Expression.Reason.GROUP));
                }
            }
        }
    }

    /** Returns null for a node with nothing below it to evaluate, including a check on an unusable list. */
    private static Frame open(Expression node, Object item, Facts facts, int index) {
        return switch (node) {
            case Expression.And and -> new Frame(node, item, and.children(), null, index);
            case Expression.Or or -> new Frame(node, item, or.children(), null, index);
            case Expression.Not not -> new Frame(node, item, List.of(not.child()), null, index);
            case Expression.AnyItem any when hasItems(any.list(), item, facts).value() == TRUE ->
                    new Frame(node, item, List.of(any.condition()), (List<?>) resolve(any.list(), item, facts), index);
            case Expression.EveryItem every when hasItems(every.list(), item, facts).value() == TRUE ->
                    new Frame(node, item, List.of(every.condition()), (List<?>) resolve(every.list(), item, facts), index);
            default -> null;
        };
    }

    private static Leaf leaf(Expression node, Object item, Facts facts) {
        return switch (node) {
            case Expression.Compare c -> {
                var left = resolve(c.left(), item, facts);
                var right = resolve(c.right(), item, facts);
                if (left == null || right == null) yield new Leaf(UNKNOWN, Expression.Reason.MISSING);
                if (c.operator() != Expression.Operator.IN) yield compare(left, c.operator(), right);
                if (!(right instanceof List<?> options)) yield new Leaf(UNKNOWN, Expression.Reason.TYPE_MISMATCH);
                var found = new Leaf(FALSE, Expression.Reason.COMPARED);
                for (var option : options) {
                    var match = compare(left, Expression.Operator.EQUAL, option);
                    if (match.value() == TRUE) yield match;
                    if (match.value() == UNKNOWN) found = match;
                }
                yield found;
            }
            case Expression.HasItems h -> hasItems(h.list(), item, facts);
            // open() has already handled any list that has items.
            case Expression.AnyItem any -> hasItems(any.list(), item, facts);
            case Expression.EveryItem every -> {
                var state = hasItems(every.list(), item, facts);
                yield state.value() == FALSE ? new Leaf(UNKNOWN, state.reason()) : state;
            }
            default -> throw new IllegalStateException("Groups are never leaves");
        };
    }

    private static Leaf hasItems(Expression.Operand operand, Object item, Facts facts) {
        var list = resolve(operand, item, facts);
        if (list == null) return new Leaf(UNKNOWN, Expression.Reason.MISSING);
        if (!(list instanceof List<?> items)) return new Leaf(UNKNOWN, Expression.Reason.TYPE_MISMATCH);
        return items.isEmpty() ? new Leaf(FALSE, Expression.Reason.EMPTY_LIST)
                : new Leaf(TRUE, Expression.Reason.COMPARED);
    }

    /** Returns null when the information is missing, including an item reference outside a list check. */
    private static Object resolve(Expression.Operand operand, Object item, Facts facts) {
        return switch (operand) {
            case Expression.Literal literal -> literal.value();
            case Expression.Attribute attribute -> facts.get(attribute.name()).orElse(null);
            case Expression.Item whole -> item;
            case Expression.ItemField field -> item instanceof Map<?, ?> fields ? fields.get(field.name()) : null;
        };
    }
    /** Only numbers and dates have an order. Ordering text would rank "Advanced" below "Beginner". */
    private static Leaf compare(Object left, Expression.Operator operator, Object right) {
        int order;
        if (left instanceof BigDecimal a && right instanceof BigDecimal b) order = a.compareTo(b);
        else if (left instanceof LocalDate a && right instanceof LocalDate b) order = a.compareTo(b);
        else {
            boolean equality = operator == Expression.Operator.EQUAL || operator == Expression.Operator.NOT_EQUAL;
            boolean sameType = left instanceof String && right instanceof String
                    || left instanceof Boolean && right instanceof Boolean;
            if (!equality || !sameType) return new Leaf(UNKNOWN, Expression.Reason.TYPE_MISMATCH);
            order = left.equals(right) ? 0 : 1;
        }
        boolean matches = switch (operator) {
            case EQUAL -> order == 0;
            case NOT_EQUAL -> order != 0;
            case LESS -> order < 0;
            case LESS_OR_EQUAL -> order <= 0;
            case GREATER -> order > 0;
            case GREATER_OR_EQUAL -> order >= 0;
            case IN -> throw new IllegalStateException("IN compares against a list");
        };
        return new Leaf(matches ? TRUE : FALSE, Expression.Reason.COMPARED);
    }

    private static Truth and(Truth a, Truth b) {
        if (a == FALSE || b == FALSE) return FALSE;
        return a == UNKNOWN || b == UNKNOWN ? UNKNOWN : TRUE;
    }

    private static Truth or(Truth a, Truth b) {
        if (a == TRUE || b == TRUE) return TRUE;
        return a == UNKNOWN || b == UNKNOWN ? UNKNOWN : FALSE;
    }

    private static Truth not(Truth a) {
        return switch (a) {
            case TRUE -> FALSE;
            case FALSE -> TRUE;
            case UNKNOWN -> UNKNOWN;
        };
    }
}
