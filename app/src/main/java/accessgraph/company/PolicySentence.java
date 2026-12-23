package accessgraph.company;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import accessgraph.AuthorizationEngine.Kind;
import accessgraph.Expression;
import accessgraph.Expression.*;
import accessgraph.company.Company.*;
import static accessgraph.Expression.Operator.*;

/**
 * A policy written by filling in the blanks of "[Only] who can do what with which documents".
 * It becomes an ordinary policy, and the words become its name.
 */
public record PolicySentence(boolean only, Who who, List<String> actions, Documents documents) {
    public enum WhoType { EVERYONE, ROLE, DEPARTMENT, PROJECT, DOCUMENT_DEPARTMENT, DOCUMENT_PROJECT, ATTRIBUTE }
    public enum DocumentsType { ALL, TYPE, SENSITIVITY, DOCUMENT }

    /**
     * The id names the role, department, project or attribute. For a role, where says which assignments count: the ones
     * for the document's project, the ones for the department that owns it or one above, or the ones for the whole company.
     */
    public record Who(WhoType type, String id, ScopeType where) {}
    public record Documents(DocumentsType type, String value) {}

    private static final Map<String, String> VERBS = Map.of(Company.DISCOVER, "see", "read", "read", "approve", "approve");

    public PolicySentence {
        if (who == null || who.type() == null || documents == null || documents.type() == null || actions == null)
            throw new IllegalArgumentException("Fill in every blank");
        boolean needsId = switch (who.type()) {
            case ROLE, DEPARTMENT, PROJECT, ATTRIBUTE -> true;
            case EVERYONE, DOCUMENT_DEPARTMENT, DOCUMENT_PROJECT -> false;
        };
        if (needsId && who.id() == null || documents.type() != DocumentsType.ALL && documents.value() == null)
            throw new IllegalArgumentException("Fill in every blank");
        if (actions.isEmpty()) throw new IllegalArgumentException("Choose at least one action");
        for (var action : actions) if (action == null || !VERBS.containsKey(action)) throw new IllegalArgumentException("Unknown action " + action);
        if (only && who.type() == WhoType.EVERYONE) throw new IllegalArgumentException("“Only everyone” limits nobody");
        if (who.type() == WhoType.ROLE && who.where() == null) throw new IllegalArgumentException("Say where the role applies");
        // Whoever can use a document can see it. Limiting only sight would change nothing for them.
        var all = only && actions.contains(Company.DISCOVER);
        var chosen = actions;
        actions = List.of(Company.DISCOVER, "read", "approve").stream().filter(a -> all || chosen.contains(a)).toList();
    }

    Rule toRule(String id, Company company) {
        var applies = new ArrayList<Expression>(List.of(isAction(actions)));
        switch (documents.type()) {
            case ALL -> { }
            case TYPE -> applies.add(equal("resource.type", documents.value()));
            case SENSITIVITY -> applies.add(equal("resource.sensitivity", documents.value()));
            case DOCUMENT -> applies.add(equal("resource.id", documents.value()));
        }
        return new Rule(id, words(company), only ? Kind.REQUIREMENT : Kind.GRANT, true,
                applies.size() == 1 ? applies.getFirst() : new And(applies), condition());
    }

    private Expression condition() {
        return switch (who.type()) {
            case EVERYONE -> new HasItems(new Literal(List.of(true)));
            case ROLE -> switch (who.where()) {
                case COMPANY -> new AnyItem(new Attribute("user.roles"), new And(List.of(
                        new Compare(new ItemField("role"), EQUAL, new Literal(who.id())),
                        new Compare(new ItemField("scope_type"), EQUAL, new Literal("company")))));
                case DEPARTMENT -> SampleCompany.role(who.id(), "department", IN, new Attribute("resource.owner_departments"));
                case PROJECT -> projectRole();
            };
            case DEPARTMENT -> new Compare(new Literal(who.id()), IN, new Attribute("user.departments"));
            case PROJECT -> new Compare(new Literal(who.id()), IN, new Attribute("user.projects"));
            case DOCUMENT_DEPARTMENT -> new And(List.of(equal("resource.owner_type", "department"),
                    new Compare(new Attribute("resource.owner"), IN, new Attribute("user.departments"))));
            case DOCUMENT_PROJECT -> new AnyItem(new Attribute("user.projects"), new Compare(new Item(), IN, new Attribute("resource.projects")));
            case ATTRIBUTE -> new Compare(new Attribute(PolicyCheck.CUSTOM + who.id()), EQUAL, new Literal(true));
        };
    }

    /** Someone approves on behalf of one project. A lead of Banana must not approve a shared document for Hermes. */
    private Expression projectRole() {
        var any = SampleCompany.role(who.id(), "project", IN, new Attribute("resource.projects"));
        var same = SampleCompany.role(who.id(), "project", EQUAL, new Attribute("request.project"));
        if (!actions.contains("approve")) return any;
        if (actions.size() == 1) return same;
        var approves = isAction(List.of("approve"));
        return new Or(List.of(new And(List.of(approves, same)), new And(List.of(new Not(approves), any))));
    }

    private static Expression isAction(List<String> actions) {
        return new Compare(new Attribute("request.action"), IN, new Literal(actions));
    }

    private static Expression equal(String attribute, String value) {
        return new Compare(new Attribute(attribute), EQUAL, new Literal(value));
    }

    /** Also checks that everything named exists. The engine would accept a misspelled id, and it would never match. */
    String words(Company company) {
        var people = switch (who.type()) {
            case EVERYONE -> "everyone";
            case ROLE -> "people with the role " + name(company.roles().get(who.id()), who.id()) + switch (who.where()) {
                case COMPANY -> " across the company";
                case DEPARTMENT -> " in the department that owns the document, or one above it,";
                case PROJECT -> " in the document’s project";
            };
            case DEPARTMENT -> "members of " + name(Optional.ofNullable(company.departments().get(who.id())).map(Department::name).orElse(null), who.id()) + ", or of a department below it,";
            case PROJECT -> "members of " + name(Optional.ofNullable(company.projects().get(who.id())).map(Project::name).orElse(null), who.id());
            case DOCUMENT_DEPARTMENT -> "members of the department that owns the document";
            case DOCUMENT_PROJECT -> "members of the document’s project";
            case ATTRIBUTE -> {
                var attribute = company.attributes().get(who.id());
                name(attribute == null ? null : attribute.label(), who.id());
                if (attribute.type() != AttributeDefinition.Type.BOOLEAN) throw new IllegalArgumentException(attribute.label() + " is not a yes-or-no record");
                yield "people with “" + attribute.label() + "” on record";
            }
        };
        var which = switch (documents.type()) {
            case ALL -> "all documents";
            case TYPE, SENSITIVITY -> {
                var known = documents.type() == DocumentsType.TYPE ? Company.DOCUMENT_TYPES : Company.SENSITIVITIES;
                if (!known.contains(documents.value())) throw new IllegalArgumentException("Unknown kind of document " + documents.value());
                yield documents.value() + " documents";
            }
            case DOCUMENT -> "the document " + name(Optional.ofNullable(company.resources().get(documents.value())).map(Resource::name).orElse(null), documents.value());
        };
        var verbs = actions.stream().map(VERBS::get).collect(Collectors.toCollection(ArrayList::new));
        var last = verbs.removeLast();
        var text = (only ? "only " : "") + people + " can " + (verbs.isEmpty() ? "" : String.join(", ", verbs) + (only ? " or " : " and ")) + last + " " + which;
        return Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    private static String name(String found, String id) {
        if (found == null) throw new IllegalArgumentException("Unknown id " + id);
        return found;
    }
}
