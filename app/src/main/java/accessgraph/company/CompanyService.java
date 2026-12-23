package accessgraph.company;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import accessgraph.AuthorizationEngine.Decision;
import accessgraph.AuthorizationEngine.Mode;
import accessgraph.AuthorizationEngine.Result;
import accessgraph.company.Company.*;

/**
 * Every change to a company goes through here. Each method locks the simulation, checks that the person
 * may make the change, then makes it. Holding the lock throughout means the permission cannot be taken
 * away between the check and the change.
 */
@Service
public class CompanyService {
    /** Carries the explanation, so the person can see why they were refused. */
    public static final class AccessDenied extends RuntimeException {
        private final transient Result result;

        AccessDenied(String actor, String action, Result result) {
            super(actor + " may not " + action.replace('_', ' '));
            this.result = result;
        }

        public Result result() { return result; }
    }

    private final CompanyStore store;

    CompanyService(CompanyStore store) { this.store = store; }

    public UUID start() {
        var simulation = UUID.randomUUID();
        store.create(simulation, SampleCompany.create());
        return simulation;
    }

    /** Anyone using a simulation can reset it. This is a control for the visitor, not an action in the company. */
    @Transactional
    public void reset(UUID simulation) {
        store.lock(simulation);
        store.delete(simulation);
        store.create(simulation, SampleCompany.create());
    }

    @Transactional
    public void savePolicy(UUID simulation, String actor, Rule rule) {
        authorize(simulation, actor, "edit_policies");
        store.savePolicy(simulation, rule);
    }

    @Transactional
    public void moveDepartment(UUID simulation, String actor, String department, Optional<String> parent) {
        authorize(simulation, actor, "edit_organization");
        store.moveDepartment(simulation, department, parent);
    }

    @Transactional
    public void assignRole(UUID simulation, String actor, String employee, RoleAssignment role) {
        var company = authorizeRoleChange(simulation, actor, role);
        company.assignRole(employee, role);
        store.assignRole(simulation, employee, role);
    }

    @Transactional
    public void removeRole(UUID simulation, String actor, String employee, RoleAssignment role) {
        var company = authorizeRoleChange(simulation, actor, role);
        if (!company.removeRole(employee, role).hasAdministrator())
            throw new IllegalStateException("The company needs at least one administrator");
        store.removeRole(simulation, employee, role);
    }

    /** Throws unless a policy or the protected administrator rule allows the action. */
    public static void require(Company company, String actor, String action) {
        var result = company.decide(new Request(actor, action, Optional.empty(), Optional.empty(), LocalDate.now()), Mode.EXPLAIN);
        if (result.decision() != Decision.PERMIT) throw new AccessDenied(actor, action, result);
    }

    private Company authorize(UUID simulation, String actor, String action) {
        store.lock(simulation);
        var company = store.load(simulation);
        require(company, actor, action);
        return company;
    }

    /** A policy can let other people assign roles. It must not let them make themselves administrator. */
    private Company authorizeRoleChange(UUID simulation, String actor, RoleAssignment role) {
        var company = authorize(simulation, actor, "assign_roles");
        if (role.role().equals(Company.ADMINISTRATOR) && !company.isAdministrator(actor))
            throw new IllegalStateException("Only an administrator can add or remove an administrator");
        return company;
    }
}
