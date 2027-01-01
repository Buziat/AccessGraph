package accessgraph.company;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import accessgraph.company.Company.*;

/** A change that an administrator can preview and then confirm. It is described first and made later. */
public sealed interface Change {
    /** What a preview calls a new person or document. The id it gets later is random, so it cannot reveal which ids are taken. */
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

    /** The facts about a person that this change records or clears. */
    default Set<String> recordedFacts(Company company) { return Set.of(); }

    /** Whether this adds something that needs an id of its own. */
    default boolean adds() { return false; }

    /** Whether the company already has the thing that this change adds, under this id. */
    default boolean added(Company company, String id) { return false; }

    /** The department, project, document or fact that this removes, if it removes one. */
    default Optional<Target> removes() { return Optional.empty(); }

    record Target(PolicyCheck.Named type, String id) {
        /** Policies that name it go away with it, which takes the right to edit policies. */
        Set<String> actions(Company company, String action) {
            return company.rulesNaming(type, id).isEmpty() ? Set.of(action) : Set.of(action, "edit_policies");
        }
    }

    /** The request that this change answers, if there is one. */
    default Optional<Ask> ask() { return Optional.empty(); }

    /** The same request with everything that is known about it, or empty when nobody asked. */
    default Optional<Pending> answered(Company company) { return Optional.empty(); }

    /** Returns the company as it would be afterwards. Nothing is saved. Throws if the change is invalid. */
    Company applyTo(Company company, Context context);

    record RenameCompany(String name) implements Change {
        public String action() { return "edit_organization"; }
        public Company applyTo(Company company, Context context) { requireName(name); return company.rename(name.strip()); }
    }

    /**
     * Adds, renames or moves a department or a project. The id is empty when adding one. Only then it names a head, who
     * also joins, because a project's documents are for its members. The parent is empty at the top level.
     */
    record SavePlace(ScopeType type, Optional<String> id, String name, Optional<String> parent, Optional<String> head) implements Change {
        public SavePlace {
            requireName(name);
            requirePlace(type);
            if (id.isEmpty() && head.isEmpty()) throw new IllegalArgumentException("Choose who is in charge first");
            if (id.isPresent() && head.isPresent()) throw new IllegalArgumentException("Choose another head with a role");
        }

        public String action() { return "edit_organization"; }
        public boolean adds() { return id.isEmpty(); }
        public boolean added(Company company, String id) { return company.has(new Place(type, id)); }

        public Company applyTo(Company company, Context context) {
            var place = new Place(type, id.orElse(context.newId()));
            if (id.isPresent()) company.nameOf(place);
            var saved = company.savePlace(place, name.strip(), parent);
            if (saved.equals(company)) throw new IllegalArgumentException("Nothing would change");
            return head.map(person -> saved.putInCharge(person, place)).orElse(saved);
        }
    }

    /** Its roles, members and requests go with it. */
    record RemovePlace(Place place) implements Change {
        public RemovePlace { requirePlace(place.type()); }
        public String action() { return "edit_organization"; }
        public Optional<Target> removes() { return Optional.of(new Target(PolicyCheck.Named.of(place.type()), place.id())); }
        public Set<String> actions(Company company) { return removes().get().actions(company, action()); }
        public Company applyTo(Company company, Context context) { return company.removePlace(place); }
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
        public boolean adds() { return true; }
        public boolean added(Company company, String id) { return hasRule(company, id); }

        public Company applyTo(Company company, Context context) {
            var rule = sentence.toRule(context.newId(), company);
            company.rules().stream().filter(rule::sameLogic).findFirst().ifPresent(same -> {
                        throw new IllegalArgumentException("This policy already exists as “" + same.name() + "”" + (same.enabled() ? "" : ". It is turned off"));
                    });
            return company.savePolicy(rule);
        }
    }

    /** Adds the policy, or replaces the one with this id. */
    record SavePolicy(Rule rule) implements Change {
        private static final Pattern ID = Pattern.compile("[A-Za-z0-9._-]{1,100}"), RANDOM = Pattern.compile("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");

        public SavePolicy {
            requireName(rule.name());
            if (!ID.matcher(rule.id()).matches()) throw new IllegalArgumentException("A policy id has 1 to 100 letters, digits, dots, dashes and underscores");
        }

        public String action() { return "edit_policies"; }
        public Company applyTo(Company company, Context context) {
            // Otherwise someone could take the id of a policy that is about to be added.
            if (RANDOM.matcher(rule.id()).matches() && !hasRule(company, rule.id())) throw new IllegalArgumentException("Choose another id. Ids like this one are given by the server");
            return company.savePolicy(rule);
        }
    }

    /** Names only the policy, so switching it off cannot overwrite an edit someone else just made to it. */
    record EnablePolicy(String policy, boolean enabled) implements Change {
        public String action() { return "edit_policies"; }
        public Company applyTo(Company company, Context context) { return company.savePolicy(changed(company)); }

        Rule changed(Company company) {
            var rule = company.rules().stream().filter(r -> r.id().equals(policy)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Unknown id " + policy));
            return rule.switched(enabled);
        }
    }

    /**
     * The person is empty when adding someone. Joining a department or project may have to wait for
     * approval. Roles are assigned separately, because that needs another right. The attributes name only what changes,
     * so nobody clears a record that they were never shown.
     *
     * <p>Every fact that is named needs the right to record it, even if its value stays the same. Otherwise someone could
     * try values until one is accepted, and so learn what is recorded.
     */
    record SavePerson(Optional<String> person, String name, List<String> departments, List<String> projects,
                      JsonNode attributes) implements Change {
        public SavePerson { requireName(name); }
        public String action() { return "edit_people"; }
        public boolean adds() { return person.isEmpty(); }
        public boolean added(Company company, String id) { return company.employees().containsKey(id); }
        public Set<String> recordedFacts(Company company) { return new TreeSet<>(attributes.propertyNames()); }

        /** Someone who may only record facts can still save a person when nothing else is different. */
        public Set<String> actions(Company company) {
            var old = person.map(company.employees()::get);
            if (person.isPresent() && old.isEmpty()) return Set.of(action());
            var now = changed(company);
            boolean onlyFacts = old.isPresent() && now.name().equals(old.get().name())
                    && now.departments().equals(old.get().departments()) && now.projects().equals(old.get().projects());
            return onlyFacts && !recordedFacts(company).isEmpty() ? Set.of() : Set.of(action());
        }

        public Company applyTo(Company company, Context context) { return company.proposePerson(person.orElse(context.newId()), changed(company), context.actor(), context.date()); }

        Employee changed(Company company) {
            var before = person.map(company.employees()::get);
            if (person.isPresent() && before.isEmpty()) throw new IllegalArgumentException("Unknown id " + person.get());
            return new Employee(name.strip(), Set.copyOf(departments), Set.copyOf(projects),
                    before.map(Employee::roles).orElse(List.of()), AttributeJson.update(before.map(Employee::custom).orElse(Map.of()), attributes, company.attributes()),
                    before.map(Employee::mayGive).orElse(Set.of()), before.map(Employee::mayRecord).orElse(Set.of()), before.map(Employee::exceptions).orElse(Map.of()));
        }
    }

    record Approve(String employee, Ask asked) implements Change {
        public String action() { return Company.approval(asked); }
        public Optional<Ask> ask() { return Optional.of(asked); }
        public Optional<Pending> answered(Company company) { return company.request(employee, asked); }
        public Company applyTo(Company company, Context context) { return company.approve(employee, asked, context.date()); }
        public Optional<String> document() { return documentOf(asked); }
    }

    /** The person who asked can also take the request back. */
    record Decline(String employee, Ask asked) implements Change {
        public String action() { return Company.approval(asked); }
        public Optional<Ask> ask() { return Optional.of(asked); }
        public Optional<Pending> answered(Company company) { return company.request(employee, asked); }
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

    /** The fact is empty when adding one. The recorders are the people besides administrators who may record it. */
    record SaveFact(Optional<String> fact, String label, AttributeDefinition.Type type, List<String> options, List<String> recorders) implements Change {
        private static final Set<AttributeDefinition.Type> TYPES = Set.of(AttributeDefinition.Type.BOOLEAN, AttributeDefinition.Type.ENUMERATION,
                AttributeDefinition.Type.NUMBER, AttributeDefinition.Type.DATE);

        public SaveFact {
            requireName(label);
            if (!TYPES.contains(type)) throw new IllegalArgumentException("A fact is yes or no, a choice, a number or a date");
            options = options.stream().map(String::strip).toList();
            if (type == AttributeDefinition.Type.ENUMERATION && options.isEmpty()) throw new IllegalArgumentException("Add at least one choice");
            if (options.size() > 20 || Set.copyOf(options).size() < options.size() || options.stream().anyMatch(o -> o.isEmpty() || o.length() > 60))
                throw new IllegalArgumentException("Use at most 20 different choices of 1 to 60 characters");
            options.forEach(Change::requireVisible);
        }

        public String action() { return Company.DEFINE_FACTS; }
        public boolean adds() { return fact.isEmpty(); }
        public boolean added(Company company, String id) { return company.attributes().containsKey(id); }
        public Company applyTo(Company company, Context context) {
            if (fact.isPresent() && !company.attributes().containsKey(fact.get())) throw new IllegalArgumentException("Unknown id " + fact.get());
            return company.saveFact(fact.orElse(context.newId()), new AttributeDefinition(label.strip(), type, Optional.empty(), options), Set.copyOf(recorders));
        }
    }

    record RemoveFact(String fact) implements Change {
        public String action() { return Company.DEFINE_FACTS; }
        public Optional<Target> removes() { return Optional.of(new Target(PolicyCheck.Named.FACT, fact)); }
        public Set<String> actions(Company company) { return removes().get().actions(company, action()); }
        public Company applyTo(Company company, Context context) { return company.removeFact(fact); }
    }

    /** The document is empty when adding one. */
    record SaveDocument(Optional<String> document, String name, String documentType, String sensitivity,
                        OwnerType ownerType, String owner, List<String> projects) implements Change {
        public SaveDocument { requireName(name); }
        public String action() { return "edit_documents"; }
        public boolean adds() { return document.isEmpty(); }
        public boolean added(Company company, String id) { return company.resources().containsKey(id); }
        public Company applyTo(Company company, Context context) {
            if (document.isPresent() && !company.resources().containsKey(document.get())) throw new IllegalArgumentException("Unknown id " + document.get());
            return company.saveDocument(document.orElse(context.newId()), changed());
        }
        Resource changed() { return new Resource(name.strip(), documentType, sensitivity, ownerType, owner, Set.copyOf(projects)); }
    }

    record RemoveDocument(String removed) implements Change {
        public String action() { return "edit_documents"; }
        public Optional<String> document() { return Optional.of(removed); }
        public Optional<Target> removes() { return Optional.of(new Target(PolicyCheck.Named.DOCUMENT, removed)); }
        public Set<String> actions(Company company) { return removes().get().actions(company, action()); }
        public Company applyTo(Company company, Context context) { return company.removeDocument(removed); }
    }

    private static Optional<String> documentOf(Ask ask) { return ask instanceof Reading reading ? Optional.of(reading.document()) : Optional.empty(); }

    private static boolean hasRule(Company company, String id) { return company.rules().stream().anyMatch(r -> r.id().equals(id)); }

    private static void requirePlace(ScopeType type) {
        if (type == ScopeType.COMPANY) throw new IllegalArgumentException("Choose a department or a project");
    }

    private static void requireName(String name) {
        if (name.isBlank() || name.length() > 100) throw new IllegalArgumentException("A name needs 1 to 100 characters");
        requireVisible(name);
    }

    /** Pasted text can contain characters that the database refuses, or that leave a name nobody can see. */
    private static void requireVisible(String text) {
        if (text.strip().codePoints().anyMatch(c -> Character.getType(c) == Character.CONTROL || Character.getType(c) == Character.SURROGATE))
            throw new IllegalArgumentException("A name cannot contain control characters");
        if (text.codePoints().allMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c) || Character.getType(c) == Character.FORMAT))
            throw new IllegalArgumentException("A name needs a character that can be seen");
    }
}
