package accessgraph.company;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import accessgraph.AuthorizationEngine.Kind;
import accessgraph.Expression;
import accessgraph.Expression.*;
import accessgraph.company.Company.*;
import static java.util.Map.entry;

/**
 * The logic of a policy in a form people can read. It is made from the stored expressions, which are what the engine
 * runs, and never from the sentence someone filled in. A wrong translation of the sentence would therefore show.
 */
public record PolicyText(String name, Kind kind, String applies, String condition) {
    static final Map<String, String> FACTS = Map.ofEntries(
            entry("user.id", "the person"), entry("user.departments", "the person’s departments and those above them"),
            entry("user.projects", "the person’s projects"), entry("user.roles", "the person’s roles"),
            entry("resource.id", "the document"), entry("resource.type", "the document’s type"),
            entry("resource.sensitivity", "the document’s sensitivity"), entry("resource.owner_type", "the kind of owner"),
            entry("resource.owner", "the document’s owner"),
            entry("resource.owner_departments", "the owning department and those above it"),
            entry("resource.projects", "the document’s projects"),
            entry("resource.departments", "the departments that own the document or run its projects"),
            entry("resource.department_paths", "the departments that own the document or run its projects, and those above them"),
            entry("request.action", "the action"), entry("request.project", "the project acted for"),
            entry("request.role_givers", "the people who may give out this role"),
            entry("request.fact", "the fact being recorded"), entry("request.recorders", "the people chosen to record this fact"),
            entry("request.in_charge", "the nearest people in charge"), entry("request.higher_up", "the people in charge further up"),
            entry("request.date", "today’s date"));
    private static final Map<String, String> FIELDS = Map.of("role", "the role", "scope_type", "the role’s scope type", "scope", "the role’s scope");

    /**
     * Visible lists the documents this viewer may know about. A policy about any other one also loses its name, which
     * could give the document away. A hidden document and a missing one look the same.
     */
    public static PolicyText of(Rule rule, Company company, Set<String> visible) {
        var renderer = new Renderer(company, visible);
        var applies = String.join("\n", renderer.lines(rule.applies()));
        var condition = String.join("\n", renderer.lines(rule.condition()));
        boolean hidden = renderer.hides && !visible.containsAll(company.resources().keySet());
        return new PolicyText(hidden ? "A policy about a document that is hidden from you or does not exist" : rule.name(), rule.kind(), applies, condition);
    }

    /**
     * The exact logic behind the words, which can read the same for two policies that differ. It is the structure without
     * its values, and then the values in order. Each document that is not one of the visible ones is empty, and so says
     * nothing about which one it is or whether it exists.
     */
    static List<Object> exact(Rule rule, Company company, Set<String> visible) {
        var renderer = new Renderer(company, visible);
        renderer.lines(rule.applies());
        renderer.lines(rule.condition());
        return List.of(rule.kind(), structure(rule.applies()), structure(rule.condition()), renderer.values);
    }

    private static Expression structure(Expression node) {
        return switch (node) {
            case And and -> new And(and.children().stream().map(PolicyText::structure).toList());
            case Or or -> new Or(or.children().stream().map(PolicyText::structure).toList());
            case Not not -> new Not(structure(not.child()));
            case Compare c -> new Compare(structure(c.left()), c.operator(), structure(c.right()));
            case AnyItem any -> new AnyItem(structure(any.list()), structure(any.condition()));
            case EveryItem every -> new EveryItem(structure(every.list()), structure(every.condition()));
            case HasItems has -> new HasItems(structure(has.list()));
        };
    }

    private static Operand structure(Operand operand) {
        return switch (operand) {
            case Literal(List<?> values) -> new Literal(values.stream().map(v -> "").toList());
            case Literal value -> new Literal("");
            case Attribute fact -> fact;
            case Item item -> item;
            case ItemField field -> field;
        };
    }

    private static final class Renderer {
        private final Company company;
        private final Set<String> visible;
        private final List<Optional<Object>> values = new ArrayList<>();
        private boolean hides;
        /** The list whose items are being looked at. Comparing something with an item compares it with this. */
        private Operand list;

        Renderer(Company company, Set<String> visible) {
            this.company = company;
            this.visible = visible;
        }

        private List<String> lines(Expression node) {
            return switch (node) {
                case And and -> joined(and.children(), "AND ");
                case Or or -> joined(or.children(), "OR ");
                case Not(Compare c) when c.operator() == Operator.EQUAL || isSingle(c) -> List.of(compare(c, true));
                case Not not -> {
                    var child = lines(not.child());
                    yield child.size() == 1 ? List.of("NOT " + child.getFirst()) : wrapped("NOT ", child);
                }
                case AnyItem any -> items("at least one of ", any.list(), any.condition());
                case EveryItem every -> items("every one of ", every.list(), every.condition());
                // A written list always has items, which is how a policy says that it holds for everyone.
                case HasItems has -> List.of(has.list() instanceof Literal ? "always" : operand(has.list(), null) + " are not empty");
                case Compare c -> List.of(compare(c, false));
            };
        }

        private List<String> items(String start, Operand items, Expression condition) {
            var outer = list;
            list = items;
            // If anything treats them as documents, so does this.
            var compared = comparedWithItem(condition).toList();
            var document = new Attribute("resource.id");
            var other = compared.contains(document) ? document : compared.isEmpty() ? null : compared.getFirst();
            var lines = wrapped(start + operand(items, other) + " fits ", lines(condition));
            list = outer;
            return lines;
        }

        /** What the items are compared with, which says what the ids in a written list refer to. */
        private static Stream<Operand> comparedWithItem(Expression node) {
            return switch (node) {
                case And and -> and.children().stream().flatMap(Renderer::comparedWithItem);
                case Or or -> or.children().stream().flatMap(Renderer::comparedWithItem);
                case Not not -> comparedWithItem(not.child());
                case Compare(Item item, var operator, Attribute other) -> Stream.of(other);
                case Compare(Attribute other, var operator, Item item) -> Stream.of(other);
                // The items of a list inside this one are other items.
                default -> Stream.of();
            };
        }

        /** Brackets around a group inside a group, so AND and OR can never be read the wrong way. */
        private List<String> joined(List<Expression> children, String word) {
            var all = new ArrayList<String>();
            for (var child : children) {
                var lines = lines(child);
                if (child instanceof And || child instanceof Or) lines = wrapped("", lines);
                all.add((all.isEmpty() ? "" : word) + lines.getFirst());
                all.addAll(lines.subList(1, lines.size()));
            }
            return all;
        }

        private List<String> wrapped(String start, List<String> lines) {
            var all = new ArrayList<>(List.of(start + "("));
            lines.forEach(line -> all.add("    " + line));
            all.add(")");
            return all;
        }

        /** Only EQUAL and a list of one can be negated here. Anything else gets a NOT in front. */
        private String compare(Compare c, boolean negated) {
            var left = operand(c.left(), c.right());
            var right = operand(c.right(), c.left());
            if (c.operator() == Operator.IN && c.left() instanceof Literal) return right + (negated ? " do not include " : " include ") + left;
            return left + switch (c.operator()) {
                case EQUAL -> negated ? " is not " : " is ";
                case NOT_EQUAL -> " is not ";
                case LESS -> " is less than ";
                case LESS_OR_EQUAL -> " is at most ";
                case GREATER -> " is more than ";
                case GREATER_OR_EQUAL -> " is at least ";
                case IN -> !isSingle(c) ? " is one of " : negated ? " is not " : " is ";
            } + right;
        }

        /** Whether the value is a written list of one, which reads like a single value. */
        private static boolean isSingle(Compare c) {
            return c.operator() == Operator.IN && c.right() instanceof Literal(List<?> values) && values.size() == 1;
        }

        /** The other side of a comparison says what an id refers to. */
        private String operand(Operand operand, Operand other) {
            return switch (operand) {
                case Attribute(var name) when name.startsWith(PolicyCheck.CUSTOM) ->
                        "the person’s “" + company.attributes().get(name.substring(PolicyCheck.CUSTOM.length())).label() + "”";
                case Attribute(var name) -> FACTS.getOrDefault(name, name);
                case Item item -> "it";
                case ItemField(var name) -> FIELDS.getOrDefault(name, name);
                case Literal(List<?> values) -> String.join(", ", values.stream().map(v -> value(v, other)).toList());
                case Literal(var value) -> value(value, other);
            };
        }

        private String value(Object value, Operand other) {
            var about = switch (other instanceof Item ? list : other) {
                case Attribute(var name) -> name;
                case ItemField(var name) -> "item." + name;
                case null, default -> "";
            };
            values.add(about.equals("resource.id") && !visible.contains(value) ? Optional.empty() : Optional.of(value));
            if (value instanceof Boolean yes) return yes ? "yes" : "no";
            if (!(value instanceof String id)) return value.toString();
            return switch (about) {
                case "item.role" -> named(company.roles().get(id), id);
                case "user.id", "request.role_givers", "request.recorders", "request.in_charge", "request.higher_up" ->
                        named(Optional.ofNullable(company.employees().get(id)).map(Employee::name).orElse(null), id);
                case "request.fact" -> named(Optional.ofNullable(company.attributes().get(id)).map(a -> "“" + a.label() + "”").orElse(null), id);
                case "user.departments", "resource.owner_departments", "resource.departments", "resource.department_paths" ->
                        named(Optional.ofNullable(company.departments().get(id)).map(Department::name).orElse(null), id);
                case "user.projects", "resource.projects", "request.project" ->
                        named(Optional.ofNullable(company.projects().get(id)).map(Project::name).orElse(null), id);
                case "resource.id" -> {
                    if (visible.contains(id)) yield company.resources().get(id).name();
                    hides = true;
                    yield "a document that is hidden from you or does not exist";
                }
                case "request.action" -> id.equals(Company.DISCOVER) ? "see" : id.replace('_', ' ');
                default -> id;
            };
        }

        /** A policy sent directly to the API can name something that does not exist. It would never match, so say so. */
        private String named(String name, String id) { return name != null ? name : "“" + id + "” (which does not exist)"; }
    }
}
