package accessgraph.company;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import tools.jackson.databind.JsonNode;
import accessgraph.company.Company.*;

/** A change that an administrator can preview and then confirm. It is described first and made later. */
public sealed interface Change {
    /** Stands for a new person or document until it is saved. A real id is random, so it cannot reveal which ids are taken. */
    String NEW = "new";

    /** Who makes the change and when, and the id for anything it adds. */
    record Context(String actor, LocalDate date, String newId) {}

    /** The administrative action that must be allowed. */
    String action();

    /** Every action that must be allowed, when one change can touch things that need different rights. */
    default Set<String> actions(Company company) { return Set.of(action()); }

    /** The existing document that this change edits or removes, if there is one. */
    default Optional<String> document() { return Optional.empty(); }

    /** The roles that this change gives out or takes away, or whose giving it changes. */
    default List<String> assignedRoles(Company company) { return List.of(); }

    /** The request that this change answers, if there is one. */
    default Optional<Ask> ask() { return Optional.empty(); }

    /** Returns the company as it would be afterwards. Nothing is saved. Throws if the change is invalid. */
    Company applyTo(Company company, Context context);

    /** The parent is empty when the department moves to the top level. */
    record MoveDepartment(String department, Optional<String> parent) implements Change {
        public String action() { return "edit_organization"; }
        public Company applyTo(Company company, Context context) { return company.moveDepartment(department, parent); }
    }

    /** Takes effect at once only for someone who could approve it. */
    record AssignRole(String employee, RoleAssignment role) implements Change {
        public String action() { return Company.ASSIGN_ROLES; }
        public List<String> assignedRoles(Company company) { return List.of(role.role()); }
        public Company applyTo(Company company, Context context) { return company.proposeRole(employee, role, context.actor(), context.date()); }
    }

    record RemoveRole(String employee, RoleAssignment role) implements Change {
        public String action() { return Company.ASSIGN_ROLES; }
        public List<String> assignedRoles(Company company) { return List.of(role.role()); }
        public Company applyTo(Company company, Context context) { return company.removeRole(employee, role); }
    }

    /**
     * Sets which roles someone may give out. Whoever makes the change needs the right to give out every role that it
     * adds or takes away, so a right can be passed on and never grows on the way.
     */
    record SetGiving(String employee, List<String> roles) implements Change {
        public String action() { return Company.ASSIGN_ROLES; }

        public List<String> assignedRoles(Company company) {
            var person = company.employees().get(employee);
            if (person == null) throw new IllegalArgumentException("Unknown id " + employee);
            var all = new TreeSet<>(roles);
            all.addAll(person.mayGive());
            all.removeIf(role -> roles.contains(role) && person.mayGive().contains(role));
            if (all.isEmpty()) throw new IllegalArgumentException("Nothing would change");
            return List.copyOf(all);
        }

        public Company applyTo(Company company, Context context) { return company.setGiving(employee, Set.copyOf(roles)); }
    }

    /** Adds the policy that a filled-in sentence stands for. */
    record WritePolicy(PolicySentence sentence) implements Change {
        public String action() { return "edit_policies"; }
        public Optional<String> document() {
            return Optional.of(sentence.documents()).filter(d -> d.type() == PolicySentence.DocumentsType.DOCUMENT).map(PolicySentence.Documents::value);
        }

        public Company applyTo(Company company, Context context) {
            var rule = sentence.toRule(context.newId(), company);
            company.rules().stream().filter(r -> r.kind() == rule.kind() && r.applies().equals(rule.applies()) && r.condition().equals(rule.condition()))
                    .findFirst().ifPresent(same -> {
                        throw new IllegalArgumentException("This policy already exists as “" + same.name() + "”" + (same.enabled() ? "" : ". It is turned off"));
                    });
            return company.savePolicy(rule);
        }
    }

    record SavePolicy(Rule rule) implements Change {
        public String action() { return "edit_policies"; }
        public Company applyTo(Company company, Context context) { return company.savePolicy(rule); }
    }

    /** Names only the policy, so switching it off cannot overwrite an edit someone else just made to it. */
    record EnablePolicy(String policy, boolean enabled) implements Change {
        public String action() { return "edit_policies"; }
        public Company applyTo(Company company, Context context) { return company.savePolicy(changed(company)); }

        Rule changed(Company company) {
            var rule = company.rules().stream().filter(r -> r.id().equals(policy)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Unknown id " + policy));
            return new Rule(rule.id(), rule.name(), rule.kind(), enabled, rule.applies(), rule.condition());
        }
    }

    /**
     * The person is empty when adding someone. Joining a department or project may have to wait for
     * approval. Roles are assigned separately, because that needs another right.
     */
    record SavePerson(Optional<String> person, String name, List<String> departments, List<String> projects,
                      JsonNode attributes) implements Change {
        public SavePerson { requireName(name); }
        public String action() { return "edit_people"; }

        /** Someone who may change only attributes can still save a person when nothing else is different. */
        public Set<String> actions(Company company) {
            var old = person.map(company.employees()::get);
            if (person.isPresent() && old.isEmpty()) return Set.of(action());
            var now = changed(company);
            var actions = new TreeSet<String>();
            if (!now.custom().equals(old.map(Employee::custom).orElse(Map.of()))) actions.add(Company.EDIT_ATTRIBUTES);
            boolean onlyAttributes = old.isPresent() && now.name().equals(old.get().name())
                    && now.departments().equals(old.get().departments()) && now.projects().equals(old.get().projects());
            if (!onlyAttributes || actions.isEmpty()) actions.add(action());
            return actions;
        }

        public Company applyTo(Company company, Context context) { return company.proposePerson(person.orElse(context.newId()), changed(company), context.actor(), context.date()); }

        Employee changed(Company company) {
            var before = person.map(company.employees()::get);
            if (person.isPresent() && before.isEmpty()) throw new IllegalArgumentException("Unknown id " + person.get());
            return new Employee(name.strip(), Set.copyOf(departments), Set.copyOf(projects),
                    before.map(Employee::roles).orElse(List.of()), AttributeJson.read(attributes, company.attributes()),
                    before.map(Employee::mayGive).orElse(Set.of()), before.map(Employee::exceptions).orElse(Map.of()));
        }
    }

    record Approve(String employee, Ask asked) implements Change {
        public String action() { return Company.approval(asked); }
        public Optional<Ask> ask() { return Optional.of(asked); }
        public Company applyTo(Company company, Context context) { return company.approve(employee, asked, context.date()); }
        public Optional<String> document() { return documentOf(asked); }
    }

    /** The person who asked can also take the request back. */
    record Decline(String employee, Ask asked) implements Change {
        public String action() { return Company.approval(asked); }
        public Optional<Ask> ask() { return Optional.of(asked); }
        public Company applyTo(Company company, Context context) { return company.decline(employee, asked); }
        public Optional<String> document() { return documentOf(asked); }
    }

    /** Asks for an exception to read one document. Anyone may ask, for themselves and for a document they can see. */
    record RequestAccess(String wanted) implements Change {
        public String action() { return Company.DISCOVER; }
        public Set<String> actions(Company company) { return Set.of(); }
        public Optional<String> document() { return Optional.of(wanted); }
        public Company applyTo(Company company, Context context) { return company.requestReading(context.actor(), wanted, context.date()); }
    }

    /** Whoever may answer requests for the document can end an exception, and people can give up their own. */
    record EndException(String employee, String from) implements Change {
        public String action() { return Company.APPROVE_ACCESS; }
        public Set<String> actions(Company company) { return Set.of(); }
        public Optional<String> document() { return Optional.of(from); }
        public Company applyTo(Company company, Context context) { return company.endException(employee, from); }
    }

    record RemovePerson(String person) implements Change {
        public String action() { return "edit_people"; }
        public Company applyTo(Company company, Context context) { return company.removePerson(person); }
    }

    /** The document is empty when adding one. */
    record SaveDocument(Optional<String> document, String name, String documentType, String sensitivity,
                        OwnerType ownerType, String owner, List<String> projects) implements Change {
        public SaveDocument { requireName(name); }
        public String action() { return "edit_documents"; }
        public Company applyTo(Company company, Context context) { return company.saveDocument(document.orElse(context.newId()), changed()); }
        Resource changed() { return new Resource(name.strip(), documentType, sensitivity, ownerType, owner, Set.copyOf(projects)); }
    }

    record RemoveDocument(String removed) implements Change {
        public String action() { return "edit_documents"; }
        public Optional<String> document() { return Optional.of(removed); }
        public Company applyTo(Company company, Context context) { return company.removeDocument(removed); }
    }

    private static Optional<String> documentOf(Ask ask) { return ask instanceof Reading reading ? Optional.of(reading.document()) : Optional.empty(); }

    private static void requireName(String name) {
        if (name.isBlank() || name.length() > 100) throw new IllegalArgumentException("A name needs 1 to 100 characters");
    }
}
