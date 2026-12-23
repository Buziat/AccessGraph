package accessgraph.company;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import org.springframework.boot.builder.SpringApplicationBuilder;
import accessgraph.AuthorizationEngine.Kind;
import accessgraph.Expression;
import accessgraph.Expression.*;
import accessgraph.app.AccessGraphApplication;
import accessgraph.company.AttributeDefinition.Type;
import accessgraph.company.Company.*;
import static accessgraph.Expression.Operator.*;

/** Companies that have nothing in common with the sample one, because nothing may depend on its names, size or shape. */
public final class OtherCompanies {
    private static final RoleAssignment ADMINISTRATOR = new RoleAssignment("administrator", ScopeType.COMPANY, Optional.empty());

    private OtherCompanies() {}

    public static Map<String, Company> all() {
        var all = new LinkedHashMap<String, Company>();
        all.put("tiny", tiny());
        all.put("clinic", clinic());
        all.put("awkward", awkward());
        all.put("largest", largest());
        return all;
    }

    /** One person and nothing else. */
    static Company tiny() {
        return new Company("Zoe", Map.of(), Map.of(), Map.of("administrator", "Administrator"), Map.of(),
                Map.of("zoe", new Employee("Zoe", Set.of(), Set.of(), List.of(ADMINISTRATOR), Map.of())), Map.of(), List.of());
    }

    /** Has no managers, leads or training, and decides by facts that the sample company does not have. */
    static Company clinic() {
        var facts = Map.of("clearance", AttributeDefinition.of("Clearance", Type.NUMBER),
                "contract_ends", AttributeDefinition.of("Contract ends", Type.DATE),
                "shift", new AttributeDefinition("Shift", Type.ENUMERATION, Optional.empty(), List.of("day", "night")),
                "languages", new AttributeDefinition("Languages", Type.LIST, Optional.of(Type.STRING), List.of()),
                "badge", AttributeDefinition.of("Badge", Type.STRING));
        var people = Map.of(
                "ivo", new Employee("Dr. Ivo Marsh", Set.of("wards"), Set.of("trial"), List.of(ADMINISTRATOR, new RoleAssignment("chief", ScopeType.DEPARTMENT, Optional.of("wards"))),
                        Map.of("clearance", new BigDecimal("9.5"), "shift", "day", "languages", List.of("Dutch", "English"), "badge", "A-1")),
                "lin", new Employee("Nurse Lin", Set.of("wards", "pharmacy"), Set.of(), List.of(new RoleAssignment("nurse", ScopeType.COMPANY, Optional.empty())),
                        Map.of("clearance", new BigDecimal(3), "contract_ends", LocalDate.of(2030, 1, 31), "shift", "night"), Set.of("nurse"), Set.of("shift"), Map.of("stock", Set.of("clearance"))),
                "pat", new Employee("Pat", Set.of(), Set.of("trial"), List.of(), Map.of("contract_ends", LocalDate.of(2020, 1, 31), "languages", List.of())));
        var rules = List.of(
                new Rule("clearance", "Restricted needs clearance 5", Kind.REQUIREMENT, true, new And(List.of(new Not(action("discover")), is("resource.sensitivity", "restricted"))),
                        new Compare(new Attribute("user.custom.clearance"), GREATER_OR_EQUAL, new Literal(new BigDecimal(5)))),
                new Rule("contract", "A contract in effect", Kind.REQUIREMENT, true, action("read", "approve"),
                        new Compare(new Attribute("user.custom.contract_ends"), GREATER_OR_EQUAL, new Attribute("request.date"))),
                new Rule("see", "Everyone sees everything", Kind.GRANT, true, action("discover"), new HasItems(new Literal(List.of(true)))),
                new Rule("ward", "Wards read theirs", Kind.GRANT, true, action("read"), new Compare(new Attribute("resource.owner"), IN, new Attribute("user.departments"))),
                new Rule("dutch", "Dutch speakers read plans", Kind.GRANT, true, new And(List.of(action("read"), is("resource.type", "plan"))),
                        new Compare(new Literal("Dutch"), IN, new Attribute("user.custom.languages"))),
                new Rule("old", "An old rule", Kind.GRANT, false, action("read"), new HasItems(new Literal(List.of(true)))));
        return new Company("St. Ivo's Clinic", Map.of("wards", new Department("Wards", Optional.empty()), "pharmacy", new Department("Pharmacy", Optional.empty())),
                Map.of("trial", new Project("Trial", Optional.empty())), Map.of("administrator", "Administrator", "chief", "Chief Physician", "nurse", "Nurse"), facts, people,
                Map.of("stock", new Resource("Medicine Stock", "report", "restricted", OwnerType.DEPARTMENT, "pharmacy", Set.of()),
                        "rota", new Resource("Rota", "plan", "internal", OwnerType.DEPARTMENT, "wards", Set.of("trial")),
                        "notes", new Resource("Pat's Notes", "manual", "public", OwnerType.EMPLOYEE, "pat", Set.of())), rules);
    }

    /** The longest names that the site accepts, other alphabets, characters that mean something in HTML, and two people with one name. */
    static Company awkward() {
        String unbroken = "Donaudampfschifffahrt".repeat(5).substring(0, 100), wordy = "The Office of the Deputy Assistant Vice President for ".repeat(2).substring(0, 100).strip();
        String html = "<b>R&D</b> \"quoted\" 'n' {braces}", arabic = "قسم الهندسة والتطوير", chinese = "工程与研究开发部门", emoji = "👩‍🚀 Rocket 🚀";
        var names = List.of(unbroken, wordy, html, arabic, chinese, emoji, "X", "Sam", "Sam", "élise o’neill-Ærø");
        var departments = new HashMap<String, Department>();
        var projects = new HashMap<String, Project>();
        var roles = new HashMap<>(Map.of("administrator", "Administrator", "manager", "Manager", "lead", "Lead"));
        var facts = new HashMap<String, AttributeDefinition>();
        var people = new HashMap<String, Employee>();
        var documents = new HashMap<String, Resource>();
        for (int i = 0; i < 6; i++) {
            departments.put("d" + i, new Department(names.get(i), i % 3 == 0 ? Optional.empty() : Optional.of("d" + (i - 1))));
            projects.put("p" + i, new Project(names.get(i), i == 5 ? Optional.empty() : Optional.of("d" + i)));
            roles.put("r" + i, names.get(i));
            facts.put("f" + i, i == 0 ? new AttributeDefinition(names.get(0), Type.ENUMERATION, Optional.empty(), List.of(unbroken.substring(0, 60), html)) : AttributeDefinition.of(names.get(i), Type.BOOLEAN));
        }
        for (int i = 0; i < names.size(); i++) {
            int j = i % 6;
            people.put("e" + i, new Employee(names.get(i), Set.of("d" + j), Set.of("p" + j, "p" + (j + 1) % 6), i == 6 ? List.of(ADMINISTRATOR) : List.of(
                    new RoleAssignment("r" + j, ScopeType.COMPANY, Optional.empty()), new RoleAssignment("manager", ScopeType.DEPARTMENT, Optional.of("d" + j)),
                    new RoleAssignment("lead", ScopeType.PROJECT, Optional.of("p" + j))), Map.of("f0", html, "f" + (1 + i % 4), i % 2 == 0, "f5", true)));
            documents.put("x" + i, new Resource(names.get(i), Company.DOCUMENT_TYPES.get(i % 5), Company.SENSITIVITIES.get(i % 3), i % 2 == 0 ? OwnerType.DEPARTMENT : OwnerType.PROJECT,
                    (i % 2 == 0 ? "d" : "p") + j, Set.of("p" + j)));
        }
        return new Company(names.get(0), departments, projects, roles, facts, people, documents, rules(html, "f5"));
    }

    /** As much as the site allows, and departments six levels deep. */
    static Company largest() {
        var random = new Random(7);
        var departments = new HashMap<String, Department>();
        for (int i = 0; i < 24; i++) departments.put("d" + i, new Department("Department " + i,
                i < 5 ? Optional.empty() : Optional.of("d" + (i < 11 ? i == 5 ? 0 : i - 1 : random.nextInt(i)))));
        var projects = new HashMap<String, Project>();
        for (int i = 0; i < 15; i++) projects.put("p" + i, new Project("Project " + i, i < 2 ? Optional.empty() : Optional.of("d" + random.nextInt(24))));
        var roles = new HashMap<>(Map.of("administrator", "Administrator", "manager", "Manager", "lead", "Lead"));
        for (int i = 0; i < 12; i++) roles.put("r" + i, "Specialist " + i);
        var facts = new HashMap<String, AttributeDefinition>();
        for (int i = 0; i < CompanyService.MAX_FACTS; i++) facts.put("f" + i, AttributeDefinition.of("Course " + i, Type.BOOLEAN));
        var people = new HashMap<String, Employee>();
        for (int i = 0; i < CompanyService.MAX_PEOPLE; i++) {
            // The first person has no place, and the second is nearly everywhere.
            var places = some(random, "d", 24, i == 0 ? 0 : i == 1 ? 16 : 1 + random.nextInt(2));
            var work = some(random, "p", 15, i == 0 ? 0 : i == 1 ? 12 : random.nextInt(3));
            var held = new ArrayList<RoleAssignment>();
            if (i < 2) held.add(ADMINISTRATOR);
            if (i > 0) held.add(new RoleAssignment("r" + i % 12, ScopeType.COMPANY, Optional.empty()));
            for (var place : places) if (i == 1 || random.nextInt(3) == 0) held.add(new RoleAssignment("manager", ScopeType.DEPARTMENT, Optional.of(place)));
            for (var project : work) if (random.nextInt(2) == 0) held.add(new RoleAssignment("lead", ScopeType.PROJECT, Optional.of(project)));
            var known = new HashMap<String, Object>();
            for (var fact : some(random, "f", 20, 8)) known.put(fact, random.nextInt(4) > 0);
            people.put("e" + i, new Employee("Person " + i, places, work, held, known));
        }
        var documents = new HashMap<String, Resource>();
        for (int i = 0; i < CompanyService.MAX_DOCUMENTS; i++) documents.put("x" + i, new Resource("Document " + i, Company.DOCUMENT_TYPES.get(i % 5), Company.SENSITIVITIES.get(i % 3),
                i % 3 == 0 ? OwnerType.PROJECT : OwnerType.DEPARTMENT, i % 3 == 0 ? "p" + i % 15 : "d" + i % 24, some(random, "p", 15, random.nextInt(3))));
        var rules = rules("Course 0", "f0");
        for (int i = rules.size(); i < CompanyService.MAX_POLICIES; i++) rules.add(new Rule("extra-" + i, "Specialists " + i % 12 + " read department " + i % 24, Kind.GRANT, i % 7 != 0, action("read", "discover"),
                new And(List.of(is("resource.owner", "d" + i % 24), new AnyItem(new Attribute("user.roles"), new Compare(new ItemField("role"), EQUAL, new Literal("r" + i % 12)))))));
        return new Company("Largest Company", departments, projects, roles, facts, people, documents, rules);
    }

    /** The sample policies with another fact in place of training. */
    private static ArrayList<Rule> rules(String name, String fact) {
        var rules = new ArrayList<Rule>();
        for (var rule : SampleCompany.defaultRules()) if (!rule.id().equals("hr-attributes")) rules.add(!rule.id().equals("training") ? rule
                : new Rule(rule.id(), name, rule.kind(), true, rule.applies(), new Compare(new Attribute("user.custom." + fact), EQUAL, new Literal(true))));
        return rules;
    }

    private static Set<String> some(Random random, String prefix, int size, int count) {
        var found = new HashSet<String>();
        while (found.size() < count) found.add(prefix + random.nextInt(size));
        return found;
    }

    private static Expression is(String attribute, String value) { return new Compare(new Attribute(attribute), EQUAL, new Literal(value)); }

    private static Expression action(String... names) { return new Compare(new Attribute("request.action"), IN, new Literal(List.of(names))); }

    /** Serves these companies from the test database so that a person can look at them, and prints their ids. Deletes them when its input closes. */
    public static void main(String[] args) throws Exception {
        try (var context = new SpringApplicationBuilder(AccessGraphApplication.class).profiles("test")
                .properties("server.port=8090", "spring.main.banner-mode=off", "logging.level.root=warn").run()) {
            var store = context.getBean(CompanyStore.class);
            var ids = new ArrayList<UUID>();
            try {
                all().forEach((name, company) -> {
                    ids.add(UUID.randomUUID());
                    store.create(ids.getLast(), company);
                    System.out.println(name + " " + ids.getLast());
                });
                System.out.println("ready");
                while (System.in.read() >= 0) { /* Keeps running. */ }
            } finally {
                ids.forEach(store::delete);
            }
        }
    }
}
