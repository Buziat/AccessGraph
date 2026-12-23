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
 * Every change to a company goes through here, and each one is previewed first. Confirming locks the simulation,
 * checks that the person may make the change, then makes it. Holding the lock throughout means the permission
 * cannot be taken away between the check and the change.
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

    /** Shows what a change would do without making it. */
    public Preview preview(UUID simulation, String actor, Change change) {
        return check(store.load(simulation), actor, change);
    }

    /**
     * Makes a previewed change. The effects are worked out again under the lock. If they are no longer the ones
     * that were shown, nothing is saved and the person must look again.
     */
    @Transactional
    public void confirm(UUID simulation, String actor, Change change, String token) {
        store.lock(simulation);
        var company = store.load(simulation);
        if (!check(company, actor, change).token().equals(token))
            throw new IllegalStateException("The effects are no longer the ones you were shown. Preview the change again");
        switch (change) {
            case Change.MoveDepartment move -> store.moveDepartment(simulation, move.department(), move.parent());
            case Change.AssignRole assign -> store.assignRole(simulation, assign.employee(), assign.role());
            case Change.RemoveRole remove -> store.removeRole(simulation, remove.employee(), remove.role());
            case Change.SavePolicy save -> store.savePolicy(simulation, save.rule());
            case Change.EnablePolicy enable -> store.savePolicy(simulation, enable.changed(company));
        }
    }

    /**
     * Checks everything about a change and works out its effects. A preview describes other people's access,
     * so it needs the right to inspect access as well as the right to make the change.
     */
    private static Preview check(Company company, String actor, Change change) {
        require(company, actor, change.action());
        require(company, actor, "inspect_access");
        // A policy can let other people assign roles. It must not let them make themselves administrator.
        var role = switch (change) {
            case Change.AssignRole assign -> assign.role().role();
            case Change.RemoveRole remove -> remove.role().role();
            default -> "";
        };
        if (role.equals(Company.ADMINISTRATOR) && !company.isAdministrator(actor))
            throw new IllegalStateException("Only an administrator can add or remove an administrator");
        var after = change.applyTo(company);
        if (!after.hasAdministrator()) throw new IllegalStateException("The company needs at least one administrator");
        return Preview.of(change, company, after, LocalDate.now());
    }

    /** Throws unless a policy or the protected administrator rule allows the action. */
    public static void require(Company company, String actor, String action) {
        var result = company.decide(new Request(actor, action, Optional.empty(), Optional.empty(), LocalDate.now()), Mode.EXPLAIN);
        if (result.decision() != Decision.PERMIT) throw new AccessDenied(actor, action, result);
    }
}
