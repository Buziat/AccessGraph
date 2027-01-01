package accessgraph.company;

import java.math.BigDecimal;
import java.sql.Types;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import accessgraph.AuthorizationEngine.Decision;
import accessgraph.AuthorizationEngine.Mode;
import accessgraph.app.AccessGraphApplication;
import accessgraph.company.AttributeDefinition.Type;
import accessgraph.company.Company.*;
import static accessgraph.company.SampleCompany.request;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Runs against the accessgraph_test database. Each test uses its own simulations and deletes them. */
@SpringBootTest(classes = AccessGraphApplication.class)
@ActiveProfiles("test")
class CompanyStoreTest {
    @Autowired CompanyStore store;
    @Autowired JdbcClient db;
    @Autowired TransactionTemplate transaction;
    @Autowired CompanyService service;
    @Autowired DataSource source;

    private final Company sample = SampleCompany.create();
    private final UUID first = UUID.randomUUID(), second = UUID.randomUUID();

    @BeforeEach
    void create() {
        store.create(first, sample);
        store.create(second, sample);
    }

    @AfterEach
    void delete() {
        store.delete(first);
        store.delete(second);
        for (var table : List.of("departments", "users", "role_assignments", "role_givers", "fact_recorders", "pending_requests", "exceptions", "exception_rules", "history", "resources", "resource_projects",
                "policies", "policy_attribute_dependencies")) {
            assertEquals(0, db.sql("SELECT count(*) FROM " + table + " WHERE simulation_id IN (:ids)")
                    .param("ids", List.of(first, second)).query(Integer.class).single());
        }
    }

    private Company load(UUID simulation) { return store.load(simulation); }

    @Test
    void loadsExactlyWhatWasSaved() {
        assertEquals(sample, load(first));
        assertThrows(NoSuchElementException.class, () -> load(UUID.randomUUID()));
    }

    @Test
    void keepsEveryAttributeType() {
        var attributes = new HashMap<>(sample.attributes());
        attributes.put("name", AttributeDefinition.of("Name", Type.STRING));
        attributes.put("limit", AttributeDefinition.of("Limit", Type.NUMBER));
        attributes.put("hired", AttributeDefinition.of("Hired", Type.DATE));
        attributes.put("level", new AttributeDefinition("Level", Type.ENUMERATION, Optional.empty(), List.of("basic", "advanced")));
        attributes.put("expiry_dates", new AttributeDefinition("Expiry dates", Type.LIST, Optional.of(Type.DATE), List.of()));
        attributes.put("skills", new AttributeDefinition("Skills", Type.LIST, Optional.of(Type.STRING), List.of()));
        // Text that looks like a date stays text. An empty list stays different from a missing one.
        var ada = new Employee("Ada", Set.of(), Set.of(), List.of(), Map.of("training_completed", false,
                "name", "2027-01-05", "limit", new BigDecimal("5000.25"), "hired", LocalDate.of(2027, 1, 5),
                "level", "advanced", "expiry_dates", List.of(LocalDate.of(2027, 6, 1)), "skills", List.of()));
        var company = new Company(sample.name(), sample.departments(), sample.projects(), sample.roles(), attributes,
                Map.of("ada", ada), Map.of(), sample.rules());
        var id = UUID.randomUUID();
        try {
            store.create(id, company);
            assertEquals(company, load(id));
        } finally {
            store.delete(id);
        }
    }

    @Test
    void savedMoveChangesDecisionsInOneSimulationOnly() {
        var approve = request("sally", "approve", "api");
        assertEquals(Decision.PERMIT, load(first).decide(approve, Mode.STANDARD).decision());
        store.savePlace(first, new Place(ScopeType.DEPARTMENT, "backend"), "Moved backend", Optional.of("operations"));
        assertEquals(sample.savePlace(new Place(ScopeType.DEPARTMENT, "backend"), "Moved backend", Optional.of("operations")), load(first));
        assertEquals(Decision.DENY, load(first).decide(approve, Mode.STANDARD).decision());
        assertEquals(sample, load(second));

        assertThrows(IllegalArgumentException.class, () -> store.savePlace(first, new Place(ScopeType.DEPARTMENT, "engineering"), "Moved engineering", Optional.of("software")));
    }

    /** Each move is valid alone. Together they would put each department under the other. */
    @Test
    void simultaneousMovesCannotCreateACycle() throws Exception {
        try (var threads = Executors.newFixedThreadPool(2)) {
            for (int round = 0; round < 30; round++) {
                var start = new CyclicBarrier(2);
                Callable<Boolean> salesUnderOperations = () -> move(start, "sales", "operations");
                Callable<Boolean> operationsUnderSales = () -> move(start, "operations", "sales");
                int succeeded = 0;
                for (var result : threads.invokeAll(List.of(salesUnderOperations, operationsUnderSales)))
                    if (result.get()) succeeded++;
                assertEquals(1, succeeded);
                load(first);
                db.sql("UPDATE departments SET parent_id = NULL WHERE simulation_id = :s AND department_id IN ('sales', 'operations')")
                        .param("s", first).update();
            }
        }
    }

    private boolean move(CyclicBarrier start, String department, String parent) throws Exception {
        start.await();
        try {
            store.savePlace(first, new Place(ScopeType.DEPARTMENT, department), "Moved " + department, Optional.of(parent));
            return true;
        } catch (IllegalArgumentException cycle) {
            return false;
        }
    }

    /** Another connection keeps changing two tables together. A load must never see only one of the changes. */
    @Test
    void loadSeesOneMomentInTime() throws Exception {
        var stop = new AtomicBoolean();
        try (var threads = Executors.newSingleThreadExecutor()) {
            rename("0");
            var writer = threads.submit(() -> {
                for (int i = 1; !stop.get(); i++) rename(String.valueOf(i));
            });
            try {
                for (int i = 0; i < 300; i++) {
                    var company = load(first);
                    assertEquals(company.departments().get("sales").name(), company.employees().get("henry").name());
                }
            } finally {
                stop.set(true);
            }
            writer.get();
        }
    }

    private void rename(String name) {
        transaction.executeWithoutResult(status -> {
            db.sql("UPDATE departments SET name = :n WHERE simulation_id = :s AND department_id = 'sales'")
                    .param("n", name).param("s", first).update();
            db.sql("UPDATE users SET display_name = :n WHERE simulation_id = :s AND user_id = 'henry'")
                    .param("n", name).param("s", first).update();
        });
    }

    private Rule rule(String id) {
        return sample.rules().stream().filter(r -> r.id().equals(id)).findFirst().orElseThrow();
    }

    private Set<String> dependencies(UUID simulation, String policy) {
        return new HashSet<>(db.sql("SELECT attribute_key FROM policy_attribute_dependencies "
                + "WHERE simulation_id = :s AND policy_id = :p").param("s", simulation).param("p", policy)
                .query(String.class).list());
    }

    /** The point of storing policies. An administrator changes a decision with data, not Java. */
    @Test
    void editingAPolicyChangesDecisions() {
        var read = request("henry", "read", "hermes-plan");
        assertEquals(Decision.DENY, load(first).decide(read, Mode.STANDARD).decision());

        // Limit the training requirement to restricted documents, using JSON as an editor would send it.
        var training = rule("training");
        store.savePolicy(first, new Rule(training.id(), training.name(), training.kind(), true, PolicyJson.read("""
                {"type": "compare", "left": {"attribute": "resource.sensitivity"}, "operator": "equal",
                 "right": {"value": "restricted"}}"""), training.condition()));
        assertEquals(Decision.PERMIT, load(first).decide(read, Mode.STANDARD).decision());
        assertEquals(Decision.DENY, load(second).decide(read, Mode.STANDARD).decision());
        // Editing keeps the policy's place, so explanations stay in the same order.
        assertEquals(sample.rules().stream().map(Rule::id).toList(), load(first).rules().stream().map(Rule::id).toList());

        // Turning off the restricted rule lets Sally's manager role reach the prototype.
        var prototype = request("sally", "read", "prototype");
        assertEquals(Decision.DENY, load(first).decide(prototype, Mode.STANDARD).decision());
        var restricted = rule("restricted");
        store.savePolicy(first, new Rule(restricted.id(), restricted.name(), restricted.kind(), false,
                restricted.applies(), restricted.condition()));
        assertEquals(Decision.PERMIT, load(first).decide(prototype, Mode.STANDARD).decision());
    }

    @Test
    void editsToPeopleAndDocumentsAreSavedExactly() {
        var henry = sample.employees().get("henry");
        // Keeps his roles, which this does not save, and replaces everything else.
        var changed = new Employee("Hank", Set.of("backend", "operations"), Set.of(), henry.roles(), Map.of("training_completed", false));
        store.savePerson(first, "henry", changed);
        var added = new Employee("Zed", Set.of(), Set.of("kiwi"), List.of(), Map.of());
        store.savePerson(first, "zed", added);
        var plan = new Resource("Plan", "plan", "restricted", OwnerType.EMPLOYEE, "zed", Set.of("banana", "kiwi"));
        store.saveDocument(first, "api", plan);
        store.removeDocument(first, "forecast");
        var expected = sample.savePerson("henry", changed).savePerson("zed", added).saveDocument("api", plan).removeDocument("forecast");
        assertEquals(expected, load(first));
        databaseRejects("DELETE FROM users WHERE simulation_id = :s AND user_id = 'zed'");
        // Hana waits for two places, and Sally asked for one of them. Removing Sally removes her request.
        var titles = sample.employees().get("hana").roles();
        var waiting = expected.proposePerson("hana", new Employee("Hana", Set.of("hardware", "sales"), Set.of(), titles, Map.of()), "omar", SampleCompany.TODAY)
                .proposePerson("hana", new Employee("Hana", Set.of("hardware"), Set.of("banana"), titles, Map.of()), "omar", SampleCompany.TODAY)
                .proposePerson("omar", new Employee("Omar", Set.of("backend"), Set.of("kiwi", "hermes"), sample.employees().get("omar").roles(), Map.of(), Set.of("lead", "hr"), Set.of(), Map.of()), "sally", SampleCompany.TODAY)
                .proposeRole("hana", new RoleAssignment("lead", ScopeType.PROJECT, Optional.of("kiwi")), "maya", SampleCompany.TODAY)
                .proposeRole("hana", new RoleAssignment("hr", ScopeType.COMPANY, Optional.empty()), "maya", SampleCompany.TODAY);
        assertEquals(5, waiting.pending().size());
        for (var id : List.of("hana", "omar")) {
            store.savePerson(first, id, waiting.employees().get(id));
            store.saveGiving(first, id, waiting.employees().get(id).mayGive());
        }
        store.savePending(first, waiting.pending());
        assertEquals(waiting, load(first));
        store.removePerson(first, "sally");
        assertEquals(waiting.removePerson("sally"), load(first));
        assertEquals(4, load(first).pending().size());
        assertEquals(sample, load(second));
    }

    /** Step 26. */
    @Test
    void factsAreSavedExactly() {
        var level = new AttributeDefinition("Level", Type.ENUMERATION, Optional.empty(), List.of("basic", "advanced"));
        var changed = sample.saveFact("level", level, Set.of("hana", "omar"));
        store.saveFact(first, "level", level, Set.of("hana", "omar"));
        assertEquals(changed, load(first));
        var hana = changed.employees().get("hana");
        var recorded = new Employee("Hana", hana.departments(), hana.projects(), hana.roles(), Map.of("level", "basic", "training_completed", true), Set.of(), hana.mayRecord(), Map.of());
        changed = changed.savePerson("hana", recorded);
        store.savePerson(first, "hana", recorded);
        // Nobody recorded advanced, and no policy asks for it.
        var renamed = new AttributeDefinition("Rank", Type.ENUMERATION, Optional.empty(), List.of("basic"));
        changed = changed.saveFact("level", renamed, Set.of("hana"));
        store.saveFact(first, "level", renamed, Set.of("hana"));
        var budget = rule("budget");
        var policy = new Rule("ranked", "Ranked", budget.kind(), true, budget.applies(), PolicyJson.read("""
                {"type": "compare", "left": {"attribute": "user.custom.level"}, "operator": "equal", "right": {"value": "basic"}}"""));
        changed = changed.savePolicy(policy);
        store.savePolicy(first, policy);
        // An exception past that policy survives it, and keeps the other rule it goes past.
        changed = CompanyTest.except(changed, "sally", "hermes-budget");
        assertEquals(Set.of("budget", "ranked"), changed.employees().get("sally").exceptions().get("hermes-budget"));
        store.saveExceptions(first, "sally", changed.employees().get("sally").exceptions());
        assertEquals(changed, load(first));
        var id = UUID.randomUUID();
        try {
            store.create(id, changed);
            assertEquals(changed, load(id));
        } finally {
            store.delete(id);
        }

        var active = changed;
        assertThrows(IllegalStateException.class, () -> active.removeFact("level"));
        var off = new Rule("ranked", "Ranked", budget.kind(), false, policy.applies(), policy.condition());
        store.savePolicy(first, off);
        databaseRejects("DELETE FROM user_attribute_definitions WHERE simulation_id = :s AND attribute_key = 'level'");
        store.removePolicies(first, List.of("ranked"));
        store.removeFact(first, "level");
        var removed = changed.savePolicy(off).removeFact("level");
        assertEquals(removed, load(first));
        assertEquals(sample, removed.endException("sally", "hermes-budget"));
        assertEquals(sample, load(second));
        databaseRejects("INSERT INTO fact_recorders VALUES (:s, 'hana', 'level')");
    }

    /** Step 25. What the database keeps must match what Java works out, or a reload would change someone's access. */
    @Test
    void exceptionsAreSavedExactly() {
        var changed = CompanyTest.except(CompanyTest.except(sample, "sally", "hermes-budget"), "hana", "api")
                .requestReading("sally", "prototype", SampleCompany.TODAY).requestReading("henry", "hermes-plan", SampleCompany.TODAY);
        for (var id : List.of("sally", "hana")) store.saveExceptions(first, id, changed.employees().get(id).exceptions());
        store.savePending(first, changed.pending());
        assertEquals(changed, load(first));
        var id = UUID.randomUUID();
        try {
            store.create(id, changed);
            assertEquals(changed, load(id));
        } finally {
            store.delete(id);
        }

        var budget = rule("budget");
        for (var edited : List.of(new Rule("budget", "Renamed", budget.kind(), false, budget.applies(), budget.condition()),
                new Rule("budget", "Renamed", budget.kind(), true, budget.condition(), budget.condition()))) {
            changed = changed.savePolicy(edited);
            store.savePolicy(first, edited);
            store.saveExceptions(first, "sally", changed.employees().get("sally").exceptions());
            assertEquals(changed, load(first));
        }
        assertEquals(Map.of("hermes-budget", Set.of()), load(first).employees().get("sally").exceptions());
        store.removeDocument(first, "hermes-budget");
        store.removeDocument(first, "prototype");
        store.removePerson(first, "hana");
        assertEquals(changed.removeDocument("hermes-budget").removeDocument("prototype").removePerson("hana"), load(first));
        databaseRejects("INSERT INTO pending_requests VALUES (:s, 'henry', NULL, NULL, NULL, 'henry', 'hermes-plan')");
        databaseRejects("INSERT INTO pending_requests VALUES (:s, 'henry', NULL, 'sales', NULL, 'henry', 'forecast')");
        assertEquals(sample, load(second));
    }

    @Test
    void dependenciesFollowEveryEdit() {
        assertEquals(Set.of("training_completed"), dependencies(first, "training"));
        assertEquals(Set.of(), dependencies(first, "restricted"));

        // A disabled policy still counts. It could be enabled again.
        var training = rule("training");
        store.savePolicy(first, new Rule("training", "Training", training.kind(), false, training.applies(), training.condition()));
        assertEquals(Set.of("training_completed"), dependencies(first, "training"));
        databaseRejects("DELETE FROM user_attribute_definitions WHERE simulation_id = :s");

        store.savePolicy(first, new Rule("training", "Training", training.kind(), true, training.applies(), training.applies()));
        assertEquals(Set.of(), dependencies(first, "training"));
        assertEquals(Set.of("training_completed"), dependencies(second, "training"));
    }

    @Test
    void rejectedEditLeavesThePolicyUnchanged() {
        var training = rule("training");
        var typo = PolicyJson.read("""
                {"type": "compare", "left": {"attribute": "user.custom.trianing_completed"}, "operator": "equal",
                 "right": {"value": true}}""");
        assertThrows(IllegalArgumentException.class, () -> store.savePolicy(first,
                new Rule("training", "Changed", training.kind(), true, training.applies(), typo)));
        assertThrows(NoSuchElementException.class, () -> store.savePolicy(UUID.randomUUID(), training));
        // Fails after the policy row is written, so this also proves the transaction rolls back.
        db.sql("ALTER TABLE policy_attribute_dependencies ADD CONSTRAINT fail_for_test CHECK (simulation_id <> '"
                + first + "') NOT VALID").update();
        try {
            assertThrows(DataIntegrityViolationException.class, () -> store.savePolicy(first,
                    new Rule("training", "Changed", training.kind(), true, training.applies(), training.condition())));
        } finally {
            db.sql("ALTER TABLE policy_attribute_dependencies DROP CONSTRAINT fail_for_test").update();
        }
        assertEquals(sample, load(first));
        assertEquals(Set.of("training_completed"), dependencies(first, "training"));
    }

    private void databaseRejects(String sql) {
        assertThrows(DataIntegrityViolationException.class, () -> db.sql(sql).param("s", first).update());
    }

    private void lastUsed(UUID simulation, String ago) {
        db.sql("UPDATE simulations SET last_used_at = now() - CAST(:ago AS interval) WHERE simulation_id = :s").param("ago", ago).param("s", simulation).update();
    }

    private boolean exists(UUID simulation) {
        return db.sql("SELECT count(*) FROM simulations WHERE simulation_id = :s").param("s", simulation).query(Integer.class).single() == 1;
    }

    /** Runs beside other tests, whose companies are all in use and must survive. */
    @Test
    void unusedCompaniesAreDeleted() {
        lastUsed(first, "31 days");
        lastUsed(second, "29 days");
        store.deleteUnused(100_000);
        assertEquals(List.of(false, true), List.of(exists(first), exists(second)));
        store.touch(second);
        store.deleteUnused(0);
        assertEquals(true, exists(second));
        lastUsed(second, "2 hours");
        store.deleteUnused(0);
        assertEquals(false, exists(second));
    }

    /** Someone who changes or resets a company is using it. */
    @Test
    void aChangeAndAResetCountAsUse() {
        lastUsed(first, "31 days");
        lastUsed(second, "31 days");
        service.reset(first);
        var change = new Change.RenameCompany("Another name");
        service.confirm(second, "bob", change, null, service.preview(second, "bob", change).token());
        store.deleteUnused(100_000);
        assertEquals(List.of(true, true), List.of(exists(first), exists(second)));
    }

    /** What the public database went through. An entry from before keeps its text, and a policy keeps its name. */
    @Test
    void theLatestMigrationKeepsWhatIsThere() {
        var schema = "upgrade_" + first.toString().replace("-", "");
        var flyway = Flyway.configure().dataSource(source).schemas(schema);
        try {
            flyway.target("11").load().migrate();
            db.sql("INSERT INTO " + schema + ".simulations (simulation_id, name) VALUES (:s, 'Old')").param("s", first).update();
            for (var names : Arrays.asList("Omar, Hana", null)) db.sql("INSERT INTO " + schema + ".history (simulation_id, actor_id, actor_name, stepped_in_for, kind, description) VALUES (:s, 'bob', 'Bob', :names, 'other', 'Something')")
                    .param("s", first).param("names", names, Types.VARCHAR).update();
            db.sql("INSERT INTO " + schema + ".policies (simulation_id, policy_id, name, kind, enabled, position, applies, condition) VALUES (:s, 'old', 'Old name', 'grant', true, 1, '{}', '{}')").param("s", first).update();
            flyway.target("latest").load().migrate();
            assertEquals(Arrays.asList("{\"Omar, Hana\"}", null), db.sql("SELECT CAST(stepped_in_for AS text) FROM " + schema + ".history ORDER BY event_id").query(String.class).list());
            assertEquals(1, db.sql("SELECT count(*) FROM " + schema + ".policies WHERE name = 'Old name' AND title IS NULL").query(Integer.class).single());
        } finally {
            db.sql("DROP SCHEMA IF EXISTS " + schema + " CASCADE").update();
        }
    }

    /** These bypass Java on purpose. The database must protect itself. */
    @Test
    void databaseRejectsInvalidRows() {
        databaseRejects("UPDATE resources SET owner_project_id = 'kiwi' WHERE simulation_id = :s AND resource_id = 'api'");
        databaseRejects("UPDATE resources SET owner_department_id = NULL WHERE simulation_id = :s AND resource_id = 'api'");
        databaseRejects("UPDATE resources SET sensitivity = 'secret' WHERE simulation_id = :s");
        databaseRejects("UPDATE departments SET parent_id = department_id WHERE simulation_id = :s");
        databaseRejects("UPDATE users SET attributes = '[]' WHERE simulation_id = :s");
        databaseRejects("INSERT INTO user_departments VALUES (:s, 'sally', 'engineering')");
        databaseRejects("DELETE FROM departments WHERE simulation_id = :s AND department_id = 'sales'");
        databaseRejects("INSERT INTO role_assignments (simulation_id, user_id, role_id, department_id, project_id) "
                + "VALUES (:s, 'sally', 'lead', 'backend', 'kiwi')");
        // The same company-wide role twice. Without NULLS NOT DISTINCT, PostgreSQL would allow this.
        databaseRejects("INSERT INTO role_assignments (simulation_id, user_id, role_id) VALUES (:s, 'sally', 'software-engineer')");

        databaseRejects("UPDATE projects SET department_id = 'missing' WHERE simulation_id = :s");
        databaseRejects("INSERT INTO role_givers VALUES (:s, 'maya', 'administrator')");
        databaseRejects("INSERT INTO role_givers VALUES (:s, 'maya', 'missing')");

        databaseRejects("INSERT INTO pending_requests VALUES (:s, 'hana', NULL, 'sales', 'kiwi', 'maya')");
        databaseRejects("INSERT INTO pending_requests VALUES (:s, 'hana', NULL, NULL, NULL, 'maya')");
        databaseRejects("INSERT INTO pending_requests VALUES (:s, 'hana', NULL, 'sales', NULL, 'maya'), (:s, 'hana', NULL, 'sales', NULL, 'omar')");

        // A department that exists only in the second simulation.
        db.sql("INSERT INTO departments (simulation_id, department_id, name) VALUES (:s, 'legal', 'Legal')")
                .param("s", second).update();
        databaseRejects("INSERT INTO user_departments VALUES (:s, 'sally', 'legal')");
        databaseRejects("UPDATE projects SET department_id = 'legal' WHERE simulation_id = :s");
    }
}
