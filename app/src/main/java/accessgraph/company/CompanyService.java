package accessgraph.company;

import java.time.LocalDate;
import java.util.HashSet;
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
            super(actor + " may not " + action);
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
            case Change.DelegateRoles delegate -> store.delegateRoles(simulation, delegate.role(), new HashSet<>(delegate.assignable()));
            case Change.SavePolicy save -> store.savePolicy(simulation, save.rule());
            case Change.EnablePolicy enable -> store.savePolicy(simulation, enable.changed(company));
            case Change.SavePerson save -> {
                var id = save.person().orElseGet(CompanyService::newId);
                savePerson(simulation, id, save.saveAs(id, company, actor, LocalDate.now()));
            }
            case Change.ApproveJoin approve -> savePerson(simulation, approve.employee(), company.approveJoin(approve.employee(), approve.joins()));
            case Change.DeclineJoin decline -> savePerson(simulation, decline.employee(), company.declineJoin(decline.employee(), decline.joins()));
            case Change.RemovePerson remove -> store.removePerson(simulation, remove.person());
            case Change.SaveDocument save -> store.saveDocument(simulation, save.document().orElseGet(CompanyService::newId), save.changed());
            case Change.RemoveDocument remove -> store.removeDocument(simulation, remove.removed());
        }
    }

    private void savePerson(UUID simulation, String id, Company after) {
        store.savePerson(simulation, id, after.employees().get(id));
        store.saveJoinRequests(simulation, after.joinRequests());
    }

    private static String newId() { return UUID.randomUUID().toString(); }

    /** Checks everything about a change and works out its effects. */
    private static Preview check(Company company, String actor, Change change) {
        var today = LocalDate.now();
        boolean takesBack = change instanceof Change.DeclineJoin decline && company.joinRequest(decline.employee(), decline.joins())
                .filter(request -> request.requestedBy().equals(actor)).isPresent();
        if (!takesBack) require(company, actor, change.action(), change.assignedRole(), change.place());
        // Someone with limited rights cannot edit a document they cannot see, or learn from the refusal that it exists.
        change.document().ifPresent(id -> {
            if (!company.canSee(actor, id, today) && !company.mayAdminister(actor, "inspect_access", today))
                throw new IllegalArgumentException("Unknown id " + id);
        });
        // A policy can delegate roles and people. It must not let anyone create or remove an administrator.
        boolean concernsAdministrator = switch (change) {
            case Change.AssignRole assign -> assign.role().role().equals(Company.ADMINISTRATOR);
            case Change.RemoveRole remove -> remove.role().role().equals(Company.ADMINISTRATOR);
            case Change.RemovePerson remove -> company.isAdministrator(remove.person());
            default -> false;
        };
        if (concernsAdministrator && !company.isAdministrator(actor))
            throw new IllegalStateException("Only an administrator can add or remove an administrator");
        var after = change.applyTo(company, actor, today);
        if (!after.hasAdministrator()) throw new IllegalStateException("The company needs at least one administrator");
        return Preview.of(change, company, after, actor, today);
    }

    /** Throws unless a policy or the protected administrator rule allows the action. */
    public static void require(Company company, String actor, String action) {
        require(company, actor, action, Optional.empty(), Optional.empty());
    }

    private static void require(Company company, String actor, String action, Optional<String> role, Optional<Place> place) {
        var result = company.decide(Request.administer(actor, action, role, place, LocalDate.now()), Mode.EXPLAIN);
        if (result.decision() != Decision.PERMIT) throw new AccessDenied(actor, role
                .map(id -> "give out or take away the role " + company.roles().get(id).name())
                .or(() -> place.map(p -> "approve new members of " + company.nameOf(p))).orElse(action.replace('_', ' ')), result);
    }
}
