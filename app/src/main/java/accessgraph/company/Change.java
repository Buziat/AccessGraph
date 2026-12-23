package accessgraph.company;

import java.util.Optional;
import accessgraph.company.Company.*;

/** A change that an administrator can preview and then confirm. It is described first and made later. */
public sealed interface Change {
    /** The administrative action that must be allowed. */
    String action();

    /** Returns the company as it would be afterwards. Nothing is saved. Throws if the change is invalid. */
    Company applyTo(Company company);

    /** The parent is empty when the department moves to the top level. */
    record MoveDepartment(String department, Optional<String> parent) implements Change {
        public String action() { return "edit_organization"; }
        public Company applyTo(Company company) { return company.moveDepartment(department, parent); }
    }

    record AssignRole(String employee, RoleAssignment role) implements Change {
        public String action() { return "assign_roles"; }
        public Company applyTo(Company company) { return company.assignRole(employee, role); }
    }

    record RemoveRole(String employee, RoleAssignment role) implements Change {
        public String action() { return "assign_roles"; }
        public Company applyTo(Company company) { return company.removeRole(employee, role); }
    }

    record SavePolicy(Rule rule) implements Change {
        public String action() { return "edit_policies"; }
        public Company applyTo(Company company) { return company.savePolicy(rule); }
    }

    /** Names only the policy, so switching it off cannot overwrite an edit someone else just made to it. */
    record EnablePolicy(String policy, boolean enabled) implements Change {
        public String action() { return "edit_policies"; }
        public Company applyTo(Company company) { return company.savePolicy(changed(company)); }

        Rule changed(Company company) {
            var rule = company.rules().stream().filter(r -> r.id().equals(policy)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Unknown id " + policy));
            return new Rule(rule.id(), rule.name(), rule.kind(), enabled, rule.applies(), rule.condition());
        }
    }
}
