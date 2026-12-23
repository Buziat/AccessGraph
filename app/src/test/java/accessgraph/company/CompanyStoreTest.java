package accessgraph.company;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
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
        for (var table : List.of("departments", "users", "role_assignments", "resources", "resource_projects")) {
            assertEquals(0, db.sql("SELECT count(*) FROM " + table + " WHERE simulation_id IN (:ids)")
                    .param("ids", List.of(first, second)).query(Integer.class).single());
        }
    }

    private Company load(UUID simulation) { return store.load(simulation, SampleCompany.defaultRules()); }

    @Test
    void loadsExactlyWhatWasSaved() {
        assertEquals(sample, load(first));
        assertThrows(IllegalArgumentException.class, () -> load(UUID.randomUUID()));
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
        var company = new Company(sample.departments(), sample.projects(), sample.roles(), attributes,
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
        store.moveDepartment(first, "backend", Optional.of("operations"));
        assertEquals(sample.moveDepartment("backend", Optional.of("operations")), load(first));
        assertEquals(Decision.DENY, load(first).decide(approve, Mode.STANDARD).decision());
        assertEquals(sample, load(second));

        assertThrows(IllegalArgumentException.class, () -> store.moveDepartment(first, "engineering", Optional.of("software")));
        assertThrows(IllegalArgumentException.class, () -> store.moveDepartment(first, "missing", Optional.empty()));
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
            store.moveDepartment(first, department, Optional.of(parent));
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

    private void databaseRejects(String sql) {
        assertThrows(DataIntegrityViolationException.class, () -> db.sql(sql).param("s", first).update());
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

        // A department that exists only in the second simulation.
        db.sql("INSERT INTO departments (simulation_id, department_id, name) VALUES (:s, 'legal', 'Legal')")
                .param("s", second).update();
        databaseRejects("INSERT INTO user_departments VALUES (:s, 'sally', 'legal')");
    }
}
