package accessgraph.company;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import accessgraph.AuthorizationEngine.Decision;
import accessgraph.AuthorizationEngine.Mode;
import accessgraph.company.Company.*;

/**
 * Every change to a company goes through here, and each one is previewed first. Confirming locks the simulation,
 * checks that the person may make the change, then makes it. Holding the lock throughout means the permission
 * cannot be taken away between the check and the change.
 *
 * <p>An answer can get lost on the way, so someone may confirm the same addition twice. The preview of an addition gives
 * out a random number, and the id of the new thing is made from that number, the person, the change and the token. If
 * something already has this id, then this very confirmation made it, and the second one does nothing.
 */
@Service
public class CompanyService {
    /** Carries the explanation, so the person can see why they were refused. */
    public static final class AccessDenied extends RuntimeException {
        private final transient Explanation explanation;

        AccessDenied(String actor, String action, Explanation explanation) {
            super(actor + " may not " + action);
            this.explanation = explanation;
        }

        public Explanation explanation() { return explanation; }
    }

    /** Limits for a public demonstration on a small free server. A visitor who explores by hand will not reach them. */
    static final int MAX_SIMULATIONS = 500, MAX_DEPARTMENTS = 24, MAX_PROJECTS = 15, MAX_DEPTH = 6, MAX_PEOPLE = 40, MAX_DOCUMENTS = 60, MAX_POLICIES = 60, MAX_FACTS = 20, MAX_HISTORY = 1000;

    private final CompanyStore store;

    CompanyService(CompanyStore store) { this.store = store; }

    @Transactional
    public UUID start() {
        store.deleteUnused(MAX_SIMULATIONS - 1);
        if (store.countSimulations() >= MAX_SIMULATIONS) throw new IllegalStateException("Too many people are trying the demo right now. Try again in an hour");
        var simulation = UUID.randomUUID();
        store.create(simulation, SampleCompany.create());
        return simulation;
    }

    /** Anyone using a simulation can reset it. This is a control for the visitor, not an action in the company. */
    @Transactional
    public void reset(UUID simulation) {
        store.lock(simulation);
        store.touch(simulation);
        store.replace(simulation, SampleCompany.create());
    }

    /** Shows what a change would do without making it. */
    public Preview preview(UUID simulation, String actor, Change change) {
        var nonce = change.adds() ? UUID.randomUUID() : null;
        // Nothing can have this id or name it, because the number in it was just made. A fixed one could be taken.
        return check(store.load(simulation), actor, change, nonce, Change.NEW + ":" + nonce, LocalDate.now()).preview();
    }

    /** The company as it would be afterwards, and what a person may know about that. */
    private record Checked(Company after, Preview preview) {}

    /**
     * Makes a previewed change. The effects are worked out again under the lock. If they are no longer the ones
     * that were shown, nothing is saved and the person must look again. The nonce comes from the preview of an addition,
     * and is null for any other change.
     */
    @Transactional
    public void confirm(UUID simulation, String actor, Change change, UUID nonce, String token) {
        if (change.adds() != (nonce != null)) throw new IllegalArgumentException(change.adds() ? "Missing nonce" : "Only an addition has a nonce");
        store.lock(simulation);
        store.touch(simulation);
        var today = LocalDate.now();
        var company = store.load(simulation);
        var newId = nonce == null ? null : newId(simulation, actor, change, nonce, token);
        if (newId != null && change.added(company, newId)) {
            requireRights(company, actor, change, today);
            return;
        }
        // With the real id. If the thing was there before and was removed again, a policy could still name it.
        var checked = check(company, actor, change, nonce, newId, today);
        if (!checked.preview().token().equals(token))
            throw new IllegalStateException("The effects are no longer the ones you were shown. Preview the change again");
        if (store.countHistory(simulation) >= MAX_HISTORY)
            throw new IllegalStateException("This company has reached the demo's limit of " + MAX_HISTORY + " changes. Reset it to continue");
        var after = checked.after();
        store.removePolicies(simulation, company.rules().stream().map(Rule::id).filter(id -> after.rules().stream().noneMatch(r -> r.id().equals(id))).toList());
        switch (change) {
            case Change.RenameCompany rename -> store.rename(simulation, after.name());
            case Change.SavePlace save -> {
                var place = new Place(save.type(), save.id().orElse(newId));
                store.savePlace(simulation, place, after.nameOf(place), save.parent());
                save.head().ifPresent(head -> {
                    store.savePerson(simulation, head, after.employees().get(head));
                    store.assignRole(simulation, head, Company.headOf(place));
                });
            }
            case Change.RemovePlace remove -> store.removePlace(simulation, remove.place(), after.pending());
            case Change.AssignRole(var employee, var role) -> {
                if (after.employees().get(employee).has(role)) store.assignRole(simulation, employee, role);
            }
            case Change.RemoveRole remove -> store.removeRole(simulation, remove.employee(), remove.role());
            case Change.SetGiving set -> store.saveGiving(simulation, set.employee(), after.employees().get(set.employee()).mayGive());
            case Change.WritePolicy write -> store.savePolicy(simulation, after.rules().getLast());
            case Change.SavePolicy save -> store.savePolicy(simulation, save.rule());
            case Change.EnablePolicy enable -> store.savePolicy(simulation, enable.changed(company));
            case Change.SavePerson save -> {
                var id = save.person().orElse(newId);
                store.savePerson(simulation, id, after.employees().get(id));
            }
            case Change.Approve(var employee, Place place) -> store.savePerson(simulation, employee, after.employees().get(employee));
            case Change.Approve(var employee, RoleAssignment role) -> store.assignRole(simulation, employee, role);
            // Only requests and exceptions change, which are saved below.
            case Change.Approve(var employee, Reading reading) -> { }
            case Change.RequestAccess ask -> { }
            case Change.EndException end -> { }
            case Change.Decline decline -> { }
            case Change.SaveFact save -> {
                var id = save.fact().orElse(newId);
                store.saveFact(simulation, id, after.attributes().get(id), Set.copyOf(save.recorders()));
            }
            case Change.RemoveFact remove -> store.removeFact(simulation, remove.fact());
            case Change.RemovePerson remove -> store.removePerson(simulation, remove.person());
            case Change.SaveDocument save -> {
                var id = save.document().orElse(newId);
                store.saveDocument(simulation, id, after.resources().get(id));
            }
            case Change.RemoveDocument remove -> store.removeDocument(simulation, remove.removed());
        }
        // Any change can end one of these, and what ends was decided above. The database only follows.
        after.employees().forEach((id, person) -> {
            var old = company.employees().get(id);
            if (old != null && !old.exceptions().equals(person.exceptions())) store.saveExceptions(simulation, id, person.exceptions());
        });
        if (!after.pending().equals(company.pending())) store.savePending(simulation, after.pending());
        record(simulation, actor, change, company, after, today);
    }

    /** Writes to the history in the same transaction, so a change and its entry are saved together or not at all. */
    private void record(UUID simulation, String actor, Change change, Company before, Company after, LocalDate today) {
        var request = change.answered(before);
        var askedBy = request.map(Pending::requestedBy).filter(id -> !id.equals(actor));
        // Taking back a request is not answering it for someone else.
        var steppedInFor = request.filter(r -> !r.requestedBy().equals(actor) || change instanceof Change.Approve)
                .map(r -> before.steppingInFor(actor, r.ask(), today)).orElse(List.of());
        var event = new History.Source(actor, before.nameOf(actor), askedBy,
                askedBy.map(id -> before.employees().get(id).name()), steppedInFor);
        for (var entry : History.between(before, after, request, request.isPresent() && request.get().requestedBy().equals(actor), today))
            store.addHistory(simulation, event, entry);
    }

    /** Nobody can aim for the id of something that exists, because they would have to find a number that leads to it. */
    private static String newId(UUID simulation, String actor, Change change, UUID nonce, String token) {
        var hash = Fingerprint.of(simulation, actor, change, nonce, token);
        // Written like any other random id, with the marks that say so.
        return hash.substring(0, 8) + "-" + hash.substring(8, 12) + "-8" + hash.substring(13, 16) + "-a" + hash.substring(17, 20) + "-" + hash.substring(20, 32);
    }

    /** Throws unless this person may make this change. */
    private static void requireRights(Company company, String actor, Change change, LocalDate today) {
        boolean takesBack = change instanceof Change.Decline(var employee, var ask)
                && company.request(employee, ask).filter(request -> request.requestedBy().equals(actor)).isPresent();
        // Comes first. Someone with limited rights cannot name a document they cannot see, or learn from a refusal that it exists.
        // Taking back a request is always possible, even after losing sight of the document.
        change.document().ifPresent(id -> {
            if (!takesBack && !company.canSee(actor, id, today) && !company.mayAdminister(actor, "inspect_access", today))
                throw new IllegalArgumentException("Unknown id " + id);
        });
        var assigned = change.assignedRoles(company);
        for (var role : assigned) require(company, actor, change.action(), Optional.of(role), Optional.empty(), today);
        if (assigned.isEmpty() && !takesBack)
            for (var action : change.actions(company)) require(company, actor, action, Optional.empty(), change.ask(), today);
        for (var fact : change.recordedFacts(company)) {
            if (!company.attributes().containsKey(fact)) throw new IllegalArgumentException("Undefined attribute " + fact);
            permit(company, Request.record(actor, fact, today), "record “" + company.attributes().get(fact).label() + "”");
        }
        // Choosing a head gives out a role, so adding a place cannot be a way around the rules for that.
        if (change instanceof Change.SavePlace save && save.head().isPresent())
            require(company, actor, Company.ASSIGN_ROLES, Optional.of(Company.headOf(new Place(save.type(), Change.NEW)).role()), Optional.empty(), today);
        if (change instanceof Change.EndException(var holder, var document) && !holder.equals(actor))
            require(company, actor, Company.APPROVE_ACCESS, Optional.empty(), Optional.of(new Reading(holder, document)), today);
        // The policies above say who is in charge. What stands in the way decides whether that is enough.
        if (!takesBack && change.ask().orElse(null) instanceof Reading reading && !company.mayApprove(actor, reading, today))
            throw new IllegalStateException(reading.employee().equals(actor) ? "Someone else has to answer your own request"
                    : "Only someone who may let exceptions past required rules can answer this");
        // A policy can delegate roles and people. It must not let anyone create or remove an administrator.
        boolean concernsAdministrator = switch (change) {
            case Change.AssignRole assign -> assign.role().role().equals(Company.ADMINISTRATOR);
            case Change.RemoveRole remove -> remove.role().role().equals(Company.ADMINISTRATOR);
            case Change.RemovePerson remove -> company.isAdministrator(remove.person());
            default -> false;
        };
        if (concernsAdministrator && !company.isAdministrator(actor))
            throw new IllegalStateException("Only an administrator can add or remove an administrator");
    }

    /** Checks everything about a change and works out its effects. */
    private static Checked check(Company company, String actor, Change change, UUID nonce, String newId, LocalDate today) {
        requireRights(company, actor, change, today);
        change.removes().ifPresent(target -> {
            var active = company.rulesNaming(target.type(), target.id()).stream().filter(Rule::enabled).map(r -> "“" + company.nameFor(r, actor, today) + "”").toList();
            if (!active.isEmpty()) throw new IllegalStateException("Turn off " + Company.list(active) + " first. " + (active.size() == 1 ? "It names" : "They name") + " this " + target.type().word());
        });
        var after = change.applyTo(company, new Change.Context(actor, today, newId)).settled(today);
        if (change instanceof Change.SavePlace save && save.head().isPresent()) {
            var role = Company.headOf(new Place(save.type(), newId));
            if (!after.decidesAlone(actor, role, today)) throw new IllegalStateException("Only " + approvers(after, role, today) + " can choose its head");
        }
        limit("departments", MAX_DEPARTMENTS, company.departments().size(), after.departments().size());
        limit("projects", MAX_PROJECTS, company.projects().size(), after.projects().size());
        limit("departments inside each other", MAX_DEPTH, company.depth(), after.depth());
        limit("people", MAX_PEOPLE, company.employees().size(), after.employees().size());
        limit("documents", MAX_DOCUMENTS, company.resources().size(), after.resources().size());
        limit("policies", MAX_POLICIES, company.rules().size(), after.rules().size());
        limit("facts", MAX_FACTS, company.attributes().size(), after.attributes().size());
        if (!after.hasAdministrator()) throw new IllegalStateException("The company needs at least one administrator");
        // A place that never had a head may stay that way. One that has a head keeps one.
        var before = company.withoutHead();
        var vacant = after.withoutHead().stream().filter(place -> !before.contains(place)).map(after::nameOf).sorted().toList();
        if (!vacant.isEmpty()) throw new IllegalStateException(Company.list(vacant) + " would have nobody in charge. Make someone else "
                + (vacant.size() == 1 ? "its head" : "their head") + " first");
        return new Checked(after, Preview.of(change, company, after, actor, today, nonce, newId));
    }

    private static String approvers(Company company, RoleAssignment role, LocalDate date) {
        return Stream.concat(company.approvers(role, date).stream().map(company::nameOf), Stream.of("an administrator")).collect(Collectors.joining(" or "));
    }

    private static void limit(String what, int most, int before, int after) {
        if (after > most && after > before) throw new IllegalStateException("The demo allows at most " + most + " " + what);
    }

    /** Throws unless a policy or the protected administrator rule allows the action. */
    public static void require(Company company, String actor, String action) {
        require(company, actor, action, Optional.empty(), Optional.empty(), LocalDate.now());
    }

    private static void require(Company company, String actor, String action, Optional<String> role, Optional<Ask> ask, LocalDate today) {
        permit(company, Request.administer(actor, action, role, ask, today), role
                .map(id -> "give out or take away the role " + company.roles().get(id))
                .or(() -> ask.map(a -> switch (a) {
                    case Place place -> "approve new members of " + company.nameOf(place);
                    case RoleAssignment assignment -> "approve a new " + company.nameOf(assignment);
                    case Reading reading -> "answer for this document";
                })).orElse(action.replace('_', ' ')));
    }

    private static void permit(Company company, Request request, String action) {
        var result = company.decide(request, Mode.EXPLAIN);
        if (result.decision() != Decision.PERMIT)
            throw new AccessDenied(company.nameOf(request.employee()), action, Explanation.of(company, request, result, request.employee(), request.date()));
    }
}
