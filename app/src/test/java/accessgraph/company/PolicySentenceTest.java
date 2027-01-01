package accessgraph.company;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import accessgraph.AuthorizationEngine.Decision;
import accessgraph.AuthorizationEngine.Kind;
import accessgraph.AuthorizationEngine.Mode;
import accessgraph.Expression.*;
import accessgraph.company.AttributeDefinition.Type;
import accessgraph.company.Company.*;
import accessgraph.company.PolicySentence.*;
import static accessgraph.company.SampleCompany.TODAY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Step 22. A filled-in sentence must mean what it says. */
class PolicySentenceTest {
    private static final List<List<String>> ACTIONS = List.of(List.of("discover"), List.of("read"), List.of("approve"),
            List.of("discover", "read"), List.of("discover", "approve"), List.of("read", "approve"), List.of("discover", "read", "approve"));

    /** Adds the cases the sample lacks: a document of two projects, one of a person, and the same role in different places. */
    private static Company company() {
        var base = SampleCompany.create();
        var documents = new HashMap<>(base.resources());
        documents.put("shared", new Resource("Shared Plan", "plan", "restricted", OwnerType.PROJECT, "banana", Set.of("banana", "hermes")));
        documents.put("notes", new Resource("Notes", "report", "public", OwnerType.EMPLOYEE, "hana", Set.of("kiwi")));
        var facts = new HashMap<>(base.attributes());
        facts.put("clearance", new AttributeDefinition("Clearance", Type.ENUMERATION, Optional.empty(), List.of("low", "middle", "high")));
        facts.put("level", AttributeDefinition.of("Level", Type.NUMBER));
        facts.put("expires", AttributeDefinition.of("Expires", Type.DATE));
        var people = new HashMap<>(base.employees());
        var records = List.<Map<String, Object>>of(Map.of("clearance", "low", "level", new BigDecimal("3"), "expires", TODAY),
                Map.of("clearance", "middle", "level", new BigDecimal("3.5"), "expires", TODAY.plusDays(1)),
                Map.of("clearance", "high", "level", new BigDecimal("-1"), "expires", TODAY.minusDays(1), "training_completed", true));
        var ids = List.of("sally", "omar", "hana");
        for (int i = 0; i < 3; i++) {
            var p = people.get(ids.get(i));
            people.put(ids.get(i), new Employee(p.name(), p.departments(), p.projects(), p.roles(), records.get(i)));
        }
        people.put("lee", new Employee("Lee", Set.of("software", "sales"), Set.of("kiwi"), List.of(
                new RoleAssignment("lead", ScopeType.COMPANY, Optional.empty()), new RoleAssignment("manager", ScopeType.PROJECT, Optional.of("hermes")),
                new RoleAssignment("lead", ScopeType.DEPARTMENT, Optional.of("software"))), Map.of("training_completed", false)));
        return new Company(base.name(), base.departments(), base.projects(), base.roles(), facts, people, documents, base.rules());
    }

    private static Company with(Company base, List<Rule> rules) {
        return new Company(base.name(), base.departments(), base.projects(), base.roles(), base.attributes(), base.employees(), base.resources(), rules);
    }

    private static List<Who> everyWho(Company company) {
        var all = new ArrayList<Who>();
        for (var type : List.of(WhoType.EVERYONE, WhoType.DOCUMENT_DEPARTMENT, WhoType.DOCUMENT_PROJECT)) all.add(new Who(type, null, null));
        for (var role : company.roles().keySet()) for (var where : ScopeType.values()) all.add(new Who(WhoType.ROLE, role, where));
        for (var id : company.departments().keySet()) all.add(new Who(WhoType.DEPARTMENT, id, null));
        for (var id : company.projects().keySet()) all.add(new Who(WhoType.PROJECT, id, null));
        all.add(new Who(WhoType.ATTRIBUTE, "training_completed", null));
        all.add(new Who(WhoType.ATTRIBUTE, "expires", null));
        for (var least : List.of("3", "3.25")) all.add(new Who(WhoType.ATTRIBUTE, "level", null, List.of(least)));
        for (var choices : List.of(List.of("low"), List.of("high", "low"), List.of("low", "middle", "high"))) all.add(new Who(WhoType.ATTRIBUTE, "clearance", null, choices));
        return all;
    }

    private static List<Documents> everyDocuments(Company company) {
        var all = new ArrayList<>(List.of(new Documents(DocumentsType.ALL, null)));
        for (var type : Company.DOCUMENT_TYPES) all.add(new Documents(DocumentsType.TYPE, type));
        for (var level : Company.SENSITIVITIES) all.add(new Documents(DocumentsType.SENSITIVITY, level));
        for (var id : company.resources().keySet()) all.add(new Documents(DocumentsType.DOCUMENT, id));
        return all;
    }

    private static Stream<PolicySentence> everySentence(Company company) {
        return everyWho(company).stream().flatMap(who -> everyDocuments(company).stream().flatMap(documents -> ACTIONS.stream()
                .flatMap(actions -> Stream.of(false, true).filter(only -> !only || who.type() != WhoType.EVERYONE)
                        .map(only -> new PolicySentence(only, who, actions, documents)))));
    }

    private static boolean within(Company company, String department, String above) {
        for (var at = Optional.of(department); at.isPresent(); at = company.departments().get(at.get()).parent())
            if (at.get().equals(above)) return true;
        return false;
    }

    /** The meaning of the words, worked out from the records and not from the facts or expressions the engine uses. */
    private static boolean fits(Company company, Who who, Request request) {
        var person = company.employees().get(request.employee());
        var document = company.resources().get(request.resource().orElseThrow());
        boolean department = document.ownerType() == OwnerType.DEPARTMENT;
        return switch (who.type()) {
            case EVERYONE -> true;
            case ROLE -> person.roles().stream().filter(r -> r.role().equals(who.id()) && r.type() == who.where()).anyMatch(r -> switch (who.where()) {
                case COMPANY -> true;
                case DEPARTMENT -> department && within(company, document.owner(), r.scope().orElseThrow());
                case PROJECT -> request.action().equals("approve") ? r.scope().equals(request.project()) : document.projects().contains(r.scope().orElseThrow());
            });
            case DEPARTMENT -> person.departments().stream().anyMatch(d -> within(company, d, who.id()));
            case PROJECT -> person.projects().contains(who.id());
            case DOCUMENT_DEPARTMENT -> department && person.departments().stream().anyMatch(d -> within(company, d, document.owner()));
            case DOCUMENT_PROJECT -> person.projects().stream().anyMatch(document.projects()::contains);
            case ATTRIBUTE -> switch (person.custom().get(who.id())) {
                case null -> false;
                case Boolean yes -> yes;
                case BigDecimal number -> number.doubleValue() >= Double.parseDouble(who.values().getFirst());
                case LocalDate day -> !day.isBefore(TODAY);
                case Object choice -> who.values().contains(choice);
            };
        };
    }

    private static boolean covers(Company company, PolicySentence sentence, Request request) {
        var id = request.resource().orElseThrow();
        var value = sentence.documents().value();
        return sentence.actions().contains(request.action()) && switch (sentence.documents().type()) {
            case ALL -> true;
            case TYPE -> company.resources().get(id).type().equals(value);
            case SENSITIVITY -> company.resources().get(id).sensitivity().equals(value);
            case DOCUMENT -> id.equals(value);
        };
    }

    @Test
    void everySentenceMeansWhatItSays() {
        var company = company();
        var requests = new ArrayList<Request>();
        // No policy limits an administrator.
        for (var person : company.employees().keySet()) if (!company.isAdministrator(person)) for (var document : company.resources().entrySet()) for (var action : Company.DOCUMENT_ACTIONS)
            Stream.concat(Stream.of(Optional.<String>empty()), document.getValue().projects().stream().map(Optional::of))
                    .forEach(project -> requests.add(new Request(person, action, Optional.of(document.getKey()), project, TODAY)));
        var open = new Rule("open", "Open", Kind.GRANT, true, new HasItems(new Literal(List.of(true))), new HasItems(new Literal(List.of(true))));

        var results = everySentence(company).parallel().map(sentence -> {
            var rule = sentence.toRule("new", company);
            // On its own, "can" gives exactly this much. Where everything is allowed, "only" leaves exactly this much.
            var alone = with(company, sentence.only() ? List.of(open, rule) : List.of(rule));
            int permitted = 0;
            for (var request : requests) {
                boolean covers = covers(company, sentence, request), fits = fits(company, sentence.who(), request);
                boolean expected = sentence.only() ? !covers || fits : covers && fits;
                boolean actual = alone.decide(request, Mode.STANDARD).decision() == Decision.PERMIT;
                assertEquals(expected, actual, () -> rule.name() + " " + request);
                if (actual) permitted++;
            }
            assertEquals(rule.applies(), PolicyJson.read(PolicyJson.write(rule.applies())));
            assertEquals(rule.condition(), PolicyJson.read(PolicyJson.write(rule.condition())));
            var text = PolicyText.of(rule, company, company.resources().keySet());
            assertTrue(!(text + rule.name()).matches("(?s).*(null|does not exist|user\\.|resource\\.|request\\.).*"), text::toString);
            return permitted;
        }).toList();
        assertEquals((3 + 24 + 6 + 3 + 7) * (1 + 5 + 3 + 10) * 7 * 2 - 19 * 7, results.size());
        assertTrue(results.stream().distinct().count() > 50);
    }

    /** Whoever can use a document can see it, so a limit on sight has to cover use as well. */
    @Test
    void onlyHidesForReal() {
        var company = company();
        var sentence = new PolicySentence(true, new Who(WhoType.PROJECT, "kiwi", null), List.of("discover"), new Documents(DocumentsType.DOCUMENT, "manual"));
        assertEquals("Only members of Kiwi can see, read or approve the document Engineering Manual", sentence.words(company.names()));
        assertTrue(company.canSee("sally", "manual", TODAY));
        var limited = company.savePolicy(sentence.toRule("new", company));
        assertTrue(!limited.canSee("sally", "manual", TODAY));
        assertTrue(limited.canSee("omar", "manual", TODAY));
    }

    @Test
    void theLogicIsReadable() {
        var company = company();
        var all = company.resources().keySet();
        var lead = new PolicySentence(false, new Who(WhoType.ROLE, "lead", ScopeType.PROJECT), List.of("approve", "read"), new Documents(DocumentsType.TYPE, "plan"));
        assertEquals("People with the role Lead in the document’s project can read and approve plan documents", lead.words(company.names()));
        var text = PolicyText.of(lead.toRule("new", company), company, all);
        assertEquals("""
                the action is one of read, approve
                AND the document’s type is plan""", text.applies());
        assertEquals("""
                (
                    the action is approve
                    AND at least one of the person’s roles fits (
                        the role is Lead
                        AND the role’s scope type is project
                        AND the role’s scope is the project acted for
                    )
                )
                OR (
                    the action is not approve
                    AND at least one of the person’s roles fits (
                        the role is Lead
                        AND the role’s scope type is project
                        AND the role’s scope is one of the document’s projects
                    )
                )""", text.condition());

        // It follows the stored logic, whatever the name claims.
        var lying = new Rule("x", "Only leads read budgets", Kind.GRANT, true, new Compare(new Attribute("resource.id"), Operator.EQUAL, new Literal("api")),
                new Compare(new Literal("backend"), Operator.IN, new Attribute("user.departments")));
        assertEquals("the document is API Design", PolicyText.of(lying, company, all).applies());
        assertEquals("the person’s departments and those above them include Backend", PolicyText.of(lying, company, all).condition());
        // Neither the logic nor the name may give away a hidden document, or tell it from a missing one.
        var hidden = PolicyText.of(lying, company, Set.of("handbook"));
        assertTrue(!hidden.toString().contains("API") && !hidden.toString().contains("budgets"), hidden::toString);
        var missing = new Rule("x", "Anything", Kind.GRANT, true, new Compare(new Attribute("resource.id"), Operator.EQUAL, new Literal("nope")), lying.condition());
        assertEquals(hidden, PolicyText.of(missing, company, Set.of("handbook")));

        assertEquals(PolicyCheck.facts(), PolicyText.FACTS.keySet());
        for (var rule : SampleCompany.defaultRules()) {
            var shown = PolicyText.of(rule, company, all).toString();
            assertTrue(!shown.matches("(?s).*(does not exist|user\\.|resource\\.|request\\.).*"), shown);
        }
    }

    /** The "not" belongs to the comparison. It must not get lost, or end up inside a name that contains "is". */
    @Test
    void aNegatedConditionSaysSo() {
        var base = company();
        var facts = new HashMap<>(base.attributes());
        facts.put("badge", AttributeDefinition.of("Badge is valid", Type.BOOLEAN));
        var company = new Company(base.name(), base.departments(), base.projects(), base.roles(), facts, base.employees(), base.resources(), base.rules());
        var badge = new Attribute("user.custom.badge");
        var yes = new Literal(true);
        var single = new Literal(List.of(true));
        var words = Map.of(
                new Compare(badge, Operator.EQUAL, yes), "the person’s “Badge is valid” is not yes",
                new Compare(badge, Operator.IN, single), "the person’s “Badge is valid” is not yes",
                new Compare(yes, Operator.IN, single), "yes do not include yes",
                new Compare(badge, Operator.NOT_EQUAL, yes), "NOT the person’s “Badge is valid” is not yes",
                new Compare(new Literal("kiwi"), Operator.IN, new Attribute("user.projects")), "NOT the person’s projects include Kiwi");
        words.forEach((compare, text) -> {
            var rule = new Rule("x", "X", Kind.GRANT, true, new HasItems(single), new Not(compare));
            assertEquals(text, PolicyText.of(rule, company, Set.of()).condition());
        });
    }

    @Test
    void unfinishedAndUnknownBlanksAreRefused() {
        var company = company();
        var all = new Documents(DocumentsType.ALL, null);
        var everyone = new Who(WhoType.EVERYONE, null, null);
        assertThrows(IllegalArgumentException.class, () -> new PolicySentence(true, everyone, List.of("read"), all));
        assertThrows(IllegalArgumentException.class, () -> new PolicySentence(false, everyone, List.of(), all));
        assertThrows(IllegalArgumentException.class, () -> new PolicySentence(false, everyone, List.of("edit_policies"), all));
        assertThrows(IllegalArgumentException.class, () -> new PolicySentence(false, null, List.of("read"), all));
        assertThrows(IllegalArgumentException.class, () -> new PolicySentence(false, new Who(WhoType.ROLE, "lead", null), List.of("read"), all));
        for (var type : List.of(WhoType.ROLE, WhoType.DEPARTMENT, WhoType.PROJECT, WhoType.ATTRIBUTE)) for (var id : new String[] {null, "laed"})
            assertThrows(IllegalArgumentException.class, () -> new PolicySentence(false, new Who(type, id, ScopeType.COMPANY), List.of("read"), all).toRule("new", company));
        for (var type : List.of(DocumentsType.TYPE, DocumentsType.SENSITIVITY, DocumentsType.DOCUMENT)) for (var value : new String[] {null, "laed"})
            assertThrows(IllegalArgumentException.class, () -> new PolicySentence(false, everyone, List.of("read"), new Documents(type, value)).toRule("new", company));
    }
}
