package accessgraph.company;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import accessgraph.company.Company.*;

/** A change that an administrator can preview and then confirm. It is described first and made later. */
public sealed interface Change {
    /** Stands for a new person or document until it is saved. A real id is random, so it cannot reveal which ids are taken. */
    String NEW = "new";

    /** The administrative action that must be allowed. */
    String action();

    /** The existing document that this change edits or removes, if there is one. */
    default Optional<String> document() { return Optional.empty(); }

    /** The role that this change gives out or takes away, if there is one. */
    default Optional<String> assignedRole() { return Optional.empty(); }

    /** The department or project whose new member this change answers for, if there is one. */
    default Optional<Place> place() { return Optional.empty(); }

    /** Returns the company as it would be afterwards. Nothing is saved. Throws if the change is invalid. */
    Company applyTo(Company company, String actor, LocalDate date);

    /** The parent is empty when the department moves to the top level. */
    record MoveDepartment(String department, Optional<String> parent) implements Change {
        public String action() { return "edit_organization"; }
        public Company applyTo(Company company, String actor, LocalDate date) { return company.moveDepartment(department, parent); }
    }

    record AssignRole(String employee, RoleAssignment role) implements Change {
        public String action() { return Company.ASSIGN_ROLES; }
        public Optional<String> assignedRole() { return Optional.of(role.role()); }
        public Company applyTo(Company company, String actor, LocalDate date) { return company.assignRole(employee, role); }
    }

    record RemoveRole(String employee, RoleAssignment role) implements Change {
        public String action() { return Company.ASSIGN_ROLES; }
        public Optional<String> assignedRole() { return Optional.of(role.role()); }
        public Company applyTo(Company company, String actor, LocalDate date) { return company.removeRole(employee, role); }
    }

    /** Decides who may give out what, so it needs the same right as editing policies. */
    record DelegateRoles(String role, List<String> assignable) implements Change {
        public String action() { return "edit_policies"; }
        public Company applyTo(Company company, String actor, LocalDate date) { return company.delegateRoles(role, Set.copyOf(assignable)); }
    }

    record SavePolicy(Rule rule) implements Change {
        public String action() { return "edit_policies"; }
        public Company applyTo(Company company, String actor, LocalDate date) { return company.savePolicy(rule); }
    }

    /** Names only the policy, so switching it off cannot overwrite an edit someone else just made to it. */
    record EnablePolicy(String policy, boolean enabled) implements Change {
        public String action() { return "edit_policies"; }
        public Company applyTo(Company company, String actor, LocalDate date) { return company.savePolicy(changed(company)); }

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
        public Company applyTo(Company company, String actor, LocalDate date) { return saveAs(person.orElse(NEW), company, actor, date); }

        Company saveAs(String id, Company company, String actor, LocalDate date) {
            return company.proposePerson(id, changed(company), actor, date);
        }

        Employee changed(Company company) {
            var roles = List.<RoleAssignment>of();
            if (person.isPresent()) {
                var before = company.employees().get(person.get());
                if (before == null) throw new IllegalArgumentException("Unknown id " + person.get());
                roles = before.roles();
            }
            return new Employee(name.strip(), Set.copyOf(departments), Set.copyOf(projects), roles,
                    AttributeJson.read(attributes, company.attributes()));
        }
    }

    record ApproveJoin(String employee, Place joins) implements Change {
        public String action() { return Company.APPROVE_MEMBERS; }
        public Optional<Place> place() { return Optional.of(joins); }
        public Company applyTo(Company company, String actor, LocalDate date) { return company.approveJoin(employee, joins); }
    }

    /** The person who asked can also take the request back. */
    record DeclineJoin(String employee, Place joins) implements Change {
        public String action() { return Company.APPROVE_MEMBERS; }
        public Optional<Place> place() { return Optional.of(joins); }
        public Company applyTo(Company company, String actor, LocalDate date) { return company.declineJoin(employee, joins); }
    }

    record RemovePerson(String person) implements Change {
        public String action() { return "edit_people"; }
        public Company applyTo(Company company, String actor, LocalDate date) { return company.removePerson(person); }
    }

    /** The document is empty when adding one. */
    record SaveDocument(Optional<String> document, String name, String documentType, String sensitivity,
                        OwnerType ownerType, String owner, List<String> projects) implements Change {
        public SaveDocument { requireName(name); }
        public String action() { return "edit_documents"; }
        public Company applyTo(Company company, String actor, LocalDate date) { return company.saveDocument(document.orElse(NEW), changed()); }
        Resource changed() { return new Resource(name.strip(), documentType, sensitivity, ownerType, owner, Set.copyOf(projects)); }
    }

    record RemoveDocument(String removed) implements Change {
        public String action() { return "edit_documents"; }
        public Optional<String> document() { return Optional.of(removed); }
        public Company applyTo(Company company, String actor, LocalDate date) { return company.removeDocument(removed); }
    }

    private static void requireName(String name) {
        if (name.isBlank() || name.length() > 100) throw new IllegalArgumentException("A name needs 1 to 100 characters");
    }
}
