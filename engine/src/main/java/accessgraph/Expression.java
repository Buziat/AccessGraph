package accessgraph;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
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
    /** Compares two single values. */
    record Compare(Operand left, Operator operator, Operand right) implements Expression {
        public Compare { requireAll(left, operator, right); }
    }
    /** True when at least one item passes the comparison. An empty list is FALSE. */
    record AnyItem(Operand list, Operator operator, Operand right) implements Expression {
        public AnyItem { requireAll(list, operator, right); }
    }
    /** True when every item passes the comparison. An empty list is UNKNOWN. */
    record EveryItem(Operand list, Operator operator, Operand right) implements Expression {
        public EveryItem { requireAll(list, operator, right); }
    }
    /** True when the list has at least one item. An empty list is FALSE. */
    record HasItems(Operand list) implements Expression {
        public HasItems { Objects.requireNonNull(list); }
    }

    enum Operator { EQUAL, NOT_EQUAL, LESS, LESS_OR_EQUAL, GREATER, GREATER_OR_EQUAL }

    sealed interface Operand {}
    record Attribute(String name) implements Operand {
        public Attribute {
            if (name.isBlank()) throw new IllegalArgumentException("Empty attribute name");
        }
    }
    record Literal(Object value) implements Operand {
        public Literal { value = Facts.normalize(value); }
    }

    /** Why a node has its value. GROUP marks AND, OR and NOT. */
    enum Reason { GROUP, COMPARED, MISSING, EMPTY_LIST, TYPE_MISMATCH }
    record Finding(int depth, Expression node, Truth value, Reason reason) {}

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

    private static void requireAll(Operand left, Operator operator, Operand right) {
        Objects.requireNonNull(left);
        Objects.requireNonNull(operator);
        Objects.requireNonNull(right);
    }
}

/** Walks an expression with an explicit stack, so deep nesting cannot overflow the call stack. */
final class Evaluation {
    private Evaluation() {}

    private record Leaf(Truth value, Expression.Reason reason) {}

    private static final class Frame {
        final Expression node;
        final List<Expression> children;
        final int index;
        int next;
        Truth value;

        Frame(Expression node, List<Expression> children, int index) {
            this.node = node;
            this.children = children;
            this.index = index;
            this.value = node instanceof Expression.Or ? FALSE : TRUE;
        }

        void include(Truth child) {
            value = switch (node) {
                case Expression.Or or -> or(value, child);
                case Expression.Not not -> not(child);
                default -> and(value, child);
            };
        }

        boolean decided() {
            return node instanceof Expression.And && value == FALSE
                    || node instanceof Expression.Or && value == TRUE;
        }
    }

    /** Pass a list to visit every node and collect findings, or null to stop as soon as a group is decided. */
    static Truth run(Expression root, Facts facts, List<Expression.Finding> findings) {
        Objects.requireNonNull(facts);
        var stack = new ArrayDeque<Frame>();
        var node = root;
        while (true) {
            Truth result;
            int index = findings == null ? 0 : findings.size();
            var children = switch (node) {
                case Expression.And and -> and.children();
                case Expression.Or or -> or.children();
                case Expression.Not not -> List.of(not.child());
                default -> List.<Expression>of();
            };
            if (children.isEmpty()) {
                var leaf = leaf(node, facts);
                result = leaf.value();
                if (findings != null)
                    findings.add(new Expression.Finding(stack.size(), node, result, leaf.reason()));
            } else {
                stack.push(new Frame(node, children, index));
                // Reserve the parent's place. Its value is known once its children finish.
                if (findings != null) findings.add(null);
                result = null;
            }

            node = null;
            while (node == null) {
                if (stack.isEmpty()) return result;
                var frame = stack.peek();
                if (result != null) frame.include(result);
                if (frame.next < frame.children.size() && (findings != null || !frame.decided())) {
                    node = frame.children.get(frame.next++);
                } else {
                    stack.pop();
                    result = frame.value;
                    if (findings != null) findings.set(frame.index, new Expression.Finding(
                            stack.size(), frame.node, result, Expression.Reason.GROUP));
                }
            }
        }
    }

    private static Leaf leaf(Expression node, Facts facts) {
        return switch (node) {
            case Expression.Compare c -> {
                var left = resolve(c.left(), facts);
                var right = resolve(c.right(), facts);
                yield left == null || right == null
                        ? new Leaf(UNKNOWN, Expression.Reason.MISSING) : compare(left, c.operator(), right);
            }
            case Expression.AnyItem a -> items(a.list(), a.operator(), a.right(), facts, TRUE);
            case Expression.EveryItem e -> items(e.list(), e.operator(), e.right(), facts, FALSE);
            case Expression.HasItems h -> {
                var list = resolve(h.list(), facts);
                if (list == null) yield new Leaf(UNKNOWN, Expression.Reason.MISSING);
                if (!(list instanceof List<?> items)) yield new Leaf(UNKNOWN, Expression.Reason.TYPE_MISMATCH);
                yield items.isEmpty() ? new Leaf(FALSE, Expression.Reason.EMPTY_LIST)
                        : new Leaf(TRUE, Expression.Reason.COMPARED);
            }
            default -> throw new IllegalStateException("Not a comparison");
        };
    }

    /** One item with the deciding value settles the check. TRUE decides "any" and FALSE decides "every". */
    private static Leaf items(Expression.Operand listOperand, Expression.Operator operator,
                              Expression.Operand rightOperand, Facts facts, Truth deciding) {
        var list = resolve(listOperand, facts);
        var right = resolve(rightOperand, facts);
        if (list != null && !(list instanceof List<?>)) return new Leaf(UNKNOWN, Expression.Reason.TYPE_MISMATCH);
        if (list instanceof List<?> none && none.isEmpty())
            return new Leaf(deciding == TRUE ? FALSE : UNKNOWN, Expression.Reason.EMPTY_LIST);
        if (list == null || right == null) return new Leaf(UNKNOWN, Expression.Reason.MISSING);
        var result = new Leaf(not(deciding), Expression.Reason.COMPARED);
        for (var item : (List<?>) list) {
            var match = compare(item, operator, right);
            if (match.value() == deciding) return match;
            if (match.value() == UNKNOWN) result = match;
        }
        return result;
    }

    private static Object resolve(Expression.Operand operand, Facts facts) {
        return switch (operand) {
            case Expression.Literal literal -> literal.value();
            case Expression.Attribute attribute -> facts.get(attribute.name()).orElse(null);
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
