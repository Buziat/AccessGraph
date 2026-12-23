package accessgraph.company;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import accessgraph.AuthorizationEngine.Kind;
import accessgraph.company.AttributeDefinition.Type;
import accessgraph.company.Company.*;

/** Saves and loads one simulation's company, including its policies. */
@Repository
public class CompanyStore {
    private final JdbcClient db;

    CompanyStore(JdbcClient db) { this.db = db; }

    /**
     * Loads everything from one moment in time. At PostgreSQL's default level each query could see a
     * different moment, so a change made between two queries could produce a company that never existed.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Company load(UUID simulation) {
        return read(simulation);
    }

    @Transactional
    public void create(UUID simulation, Company company) {
        insert("simulations", simulation, Map.of());
        // A parent must exist before its children.
        company.departments().keySet().stream()
                .sorted(Comparator.comparingInt(id -> company.departmentPath(id).size()))
                .forEach(id -> insert("departments", simulation, row("department_id", id,
                        "name", company.departments().get(id).name(),
                        "parent_id", company.departments().get(id).parent().orElse(null))));
        company.projects().forEach((id, p) -> insert("projects", simulation, row("project_id", id, "name", p.name(),
                "department_id", p.department().orElse(null))));
        company.roles().forEach((id, r) -> insert("roles", simulation, row("role_id", id, "name", r.name())));
        company.roles().forEach((id, r) -> delegateRoles(simulation, id, r.assignable()));
        company.attributes().forEach((key, a) -> insert("user_attribute_definitions", simulation, row(
                "attribute_key", key, "label", a.label(), "value_type", a.type().name().toLowerCase(),
                "item_type", a.itemType().map(t -> t.name().toLowerCase()).orElse(null),
                "options", a.options().toArray(String[]::new))));
        company.employees().forEach((id, e) -> {
            savePerson(simulation, id, e);
            for (var r : e.roles()) insert("role_assignments", simulation, assignment(id, r));
        });
        company.resources().forEach((id, r) -> saveDocument(simulation, id, r));
        saveJoinRequests(simulation, company.joinRequests());
        for (var rule : company.rules()) savePolicy(simulation, rule);
    }

    /** Deletes in this order because departments, projects and roles cannot go while anything still uses them. */
    @Transactional
    public void delete(UUID simulation) {
        for (var table : List.of("resources", "users", "policies", "projects", "simulations")) {
            db.sql("DELETE FROM " + table + " WHERE simulation_id = :s").param("s", simulation).update();
        }
    }

    /**
     * Locks the simulation first, so two administrators cannot each make a move that is valid alone
     * and creates a cycle together. The second move waits, then sees the first.
     */
    @Transactional
    public void moveDepartment(UUID simulation, String department, Optional<String> parent) {
        lock(simulation);
        read(simulation).moveDepartment(department, parent);
        db.sql("UPDATE departments SET parent_id = :parent WHERE simulation_id = :s AND department_id = :id")
                .param("parent", parent.orElse(null)).param("s", simulation).param("id", department).update();
    }

    /**
     * Creates or replaces a policy. This is the only way policies are written. The dependency rows come from
     * the checked expressions in the same transaction, so they cannot disagree with the policy.
     */
    @Transactional
    public void savePolicy(UUID simulation, Rule rule) {
        lock(simulation);
        var dependencies = PolicyCheck.check(rule, attributes(simulation));
        db.sql("""
                INSERT INTO policies (simulation_id, policy_id, name, kind, enabled, position, applies, condition)
                VALUES (:s, :id, :name, :kind, :enabled,
                    (SELECT coalesce(max(position), 0) + 1 FROM policies WHERE simulation_id = :s),
                    CAST(:applies AS jsonb), CAST(:condition AS jsonb))
                ON CONFLICT (simulation_id, policy_id) DO UPDATE SET name = excluded.name, kind = excluded.kind,
                    enabled = excluded.enabled, applies = excluded.applies, condition = excluded.condition
                """)
                .param("s", simulation).param("id", rule.id()).param("name", rule.name())
                .param("kind", rule.kind().name().toLowerCase()).param("enabled", rule.enabled())
                .param("applies", PolicyJson.write(rule.applies())).param("condition", PolicyJson.write(rule.condition()))
                .update();
        db.sql("DELETE FROM policy_attribute_dependencies WHERE simulation_id = :s AND policy_id = :id")
                .param("s", simulation).param("id", rule.id()).update();
        for (var key : dependencies) insert("policy_attribute_dependencies", simulation,
                row("policy_id", rule.id(), "attribute_key", key));
    }

    @Transactional
    public void delegateRoles(UUID simulation, String role, Set<String> assignable) {
        replaceLinks(simulation, "role_delegations", "role_id", role, "assignable_role_id", assignable);
    }

    /** Creates or replaces everything about a person except their roles, which are assigned separately. */
    @Transactional
    public void savePerson(UUID simulation, String id, Employee person) {
        db.sql("""
                INSERT INTO users (simulation_id, user_id, display_name, attributes)
                VALUES (:s, :id, :name, CAST(:attributes AS jsonb))
                ON CONFLICT (simulation_id, user_id) DO UPDATE
                    SET display_name = excluded.display_name, attributes = excluded.attributes
                """).param("s", simulation).param("id", id).param("name", person.name())
                .param("attributes", AttributeJson.write(person.custom())).update();
        replaceLinks(simulation, "user_departments", "user_id", id, "department_id", person.departments());
        replaceLinks(simulation, "user_projects", "user_id", id, "project_id", person.projects());
    }

    /** Replaces every waiting request. There are few, and this way the saved ones cannot differ from the checked ones. */
    @Transactional
    public void saveJoinRequests(UUID simulation, Set<JoinRequest> requests) {
        db.sql("DELETE FROM join_requests WHERE simulation_id = :s").param("s", simulation).update();
        for (var r : requests) insert("join_requests", simulation, row("user_id", r.employee(), "requested_by", r.requestedBy(),
                "department_id", r.place().type() == ScopeType.DEPARTMENT ? r.place().id() : null,
                "project_id", r.place().type() == ScopeType.PROJECT ? r.place().id() : null));
    }

    @Transactional
    public void removePerson(UUID simulation, String id) {
        db.sql("DELETE FROM users WHERE simulation_id = :s AND user_id = :id").param("s", simulation).param("id", id).update();
    }

    @Transactional
    public void saveDocument(UUID simulation, String id, Resource document) {
        db.sql("""
                INSERT INTO resources (simulation_id, resource_id, name, resource_type, sensitivity,
                    owner_user_id, owner_department_id, owner_project_id)
                VALUES (:s, :id, :name, :type, :sensitivity, :user, :department, :project)
                ON CONFLICT (simulation_id, resource_id) DO UPDATE SET name = excluded.name,
                    resource_type = excluded.resource_type, sensitivity = excluded.sensitivity,
                    owner_user_id = excluded.owner_user_id, owner_department_id = excluded.owner_department_id,
                    owner_project_id = excluded.owner_project_id
                """).param("s", simulation).param("id", id).param("name", document.name())
                .param("type", document.type()).param("sensitivity", document.sensitivity())
                .param("user", document.ownerType() == OwnerType.EMPLOYEE ? document.owner() : null)
                .param("department", document.ownerType() == OwnerType.DEPARTMENT ? document.owner() : null)
                .param("project", document.ownerType() == OwnerType.PROJECT ? document.owner() : null).update();
        replaceLinks(simulation, "resource_projects", "resource_id", id, "project_id", document.projects());
    }

    @Transactional
    public void removeDocument(UUID simulation, String id) {
        db.sql("DELETE FROM resources WHERE simulation_id = :s AND resource_id = :id").param("s", simulation).param("id", id).update();
    }

    private void replaceLinks(UUID simulation, String table, String from, String id, String to, Set<String> targets) {
        db.sql("DELETE FROM " + table + " WHERE simulation_id = :s AND " + from + " = :id")
                .param("s", simulation).param("id", id).update();
        for (var target : targets) insert(table, simulation, row(from, id, to, target));
    }

    @Transactional
    public void assignRole(UUID simulation, String employee, RoleAssignment role) {
        insert("role_assignments", simulation, assignment(employee, role));
    }

    @Transactional
    public void removeRole(UUID simulation, String employee, RoleAssignment role) {
        db.sql("""
                DELETE FROM role_assignments WHERE simulation_id = :s AND user_id = :user_id AND role_id = :role_id
                AND department_id IS NOT DISTINCT FROM :department_id AND project_id IS NOT DISTINCT FROM :project_id
                """).params(assignment(employee, role)).param("s", simulation).update();
    }

    private static Map<String, Object> assignment(String employee, RoleAssignment r) {
        return row("user_id", employee, "role_id", r.role(),
                "department_id", r.type() == ScopeType.DEPARTMENT ? r.scope().orElseThrow() : null,
                "project_id", r.type() == ScopeType.PROJECT ? r.scope().orElseThrow() : null);
    }

    /**
     * Makes changes to one simulation take turns. Other simulations are unaffected.
     * The lock lasts until the surrounding transaction ends, so there must be one.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lock(UUID simulation) {
        db.sql("SELECT simulation_id FROM simulations WHERE simulation_id = :s FOR UPDATE")
                .param("s", simulation).query(UUID.class).optional().orElseThrow(() -> unknown(simulation));
    }

    private Map<String, AttributeDefinition> attributes(UUID simulation) {
        return map(simulation, "user_attribute_definitions", "attribute_key", row -> new AttributeDefinition(
                row.getString("label"), type(row.getString("value_type")),
                Optional.ofNullable(row.getString("item_type")).map(CompanyStore::type),
                List.of((String[]) row.getArray("options").getArray())));
    }

    private Company read(UUID simulation) {
        if (db.sql("SELECT simulation_id FROM simulations WHERE simulation_id = :s")
                .param("s", simulation).query(UUID.class).optional().isEmpty()) throw unknown(simulation);

        var departments = map(simulation, "departments", "department_id", row -> new Department(
                row.getString("name"), Optional.ofNullable(row.getString("parent_id"))));
        var projects = map(simulation, "projects", "project_id", row -> new Project(
                row.getString("name"), Optional.ofNullable(row.getString("department_id"))));
        var delegations = links(simulation, "role_delegations", "role_id", "assignable_role_id");
        var roles = map(simulation, "roles", "role_id", row -> new Role(
                row.getString("name"), delegations.getOrDefault(row.getString("role_id"), Set.of())));
        var attributes = attributes(simulation);

        // One query per table, then grouped here. Querying once per employee would slow down as the company grows.
        var userDepartments = links(simulation, "user_departments", "user_id", "department_id");
        var userProjects = links(simulation, "user_projects", "user_id", "project_id");
        var assignments = new HashMap<String, List<RoleAssignment>>();
        db.sql("SELECT * FROM role_assignments WHERE simulation_id = :s ORDER BY assignment_id")
                .param("s", simulation).query(row -> {
                    var department = row.getString("department_id");
                    var project = row.getString("project_id");
                    var type = department != null ? ScopeType.DEPARTMENT
                            : project != null ? ScopeType.PROJECT : ScopeType.COMPANY;
                    assignments.computeIfAbsent(row.getString("user_id"), id -> new ArrayList<>()).add(
                            new RoleAssignment(row.getString("role_id"), type,
                                    Optional.ofNullable(department != null ? department : project)));
                });
        var employees = map(simulation, "users", "user_id", row -> {
            var id = row.getString("user_id");
            return new Employee(row.getString("display_name"), userDepartments.getOrDefault(id, Set.of()),
                    userProjects.getOrDefault(id, Set.of()), assignments.getOrDefault(id, List.of()),
                    AttributeJson.read(row.getString("attributes"), attributes));
        });

        var resourceProjects = links(simulation, "resource_projects", "resource_id", "project_id");
        var resources = map(simulation, "resources", "resource_id", row -> {
            var user = row.getString("owner_user_id");
            var department = row.getString("owner_department_id");
            var type = user != null ? OwnerType.EMPLOYEE : department != null ? OwnerType.DEPARTMENT : OwnerType.PROJECT;
            return new Resource(row.getString("name"), row.getString("resource_type"), row.getString("sensitivity"), type,
                    user != null ? user : department != null ? department : row.getString("owner_project_id"),
                    resourceProjects.getOrDefault(row.getString("resource_id"), Set.of()));
        });
        var rules = db.sql("SELECT * FROM policies WHERE simulation_id = :s ORDER BY position").param("s", simulation)
                .query((row, number) -> new Rule(row.getString("policy_id"), row.getString("name"),
                        Kind.valueOf(row.getString("kind").toUpperCase()), row.getBoolean("enabled"),
                        PolicyJson.read(row.getString("applies")), PolicyJson.read(row.getString("condition")))).list();
        var requests = new HashSet<JoinRequest>();
        db.sql("SELECT * FROM join_requests WHERE simulation_id = :s").param("s", simulation).query(row -> {
            var department = row.getString("department_id");
            requests.add(new JoinRequest(row.getString("user_id"), department != null ? new Place(ScopeType.DEPARTMENT, department)
                    : new Place(ScopeType.PROJECT, row.getString("project_id")), row.getString("requested_by")));
        });
        return new Company(departments, projects, roles, attributes, employees, resources, rules, requests);
    }

    private interface RowReader<T> { T read(ResultSet row) throws SQLException; }

    // Table and column names below are fixed in this file. Values are always sent as parameters.

    private <T> Map<String, T> map(UUID simulation, String table, String key, RowReader<T> reader) {
        var found = new HashMap<String, T>();
        db.sql("SELECT * FROM " + table + " WHERE simulation_id = :s").param("s", simulation)
                .query(row -> { found.put(row.getString(key), reader.read(row)); });
        return found;
    }

    private Map<String, Set<String>> links(UUID simulation, String table, String from, String to) {
        var found = new HashMap<String, Set<String>>();
        db.sql("SELECT * FROM " + table + " WHERE simulation_id = :s").param("s", simulation)
                .query(row -> { found.computeIfAbsent(row.getString(from), id -> new HashSet<>()).add(row.getString(to)); });
        return found;
    }

    private void insert(String table, UUID simulation, Map<String, Object> values) {
        var row = new HashMap<>(values);
        row.put("simulation_id", simulation);
        var columns = List.copyOf(row.keySet());
        db.sql("INSERT INTO " + table + " (" + String.join(", ", columns) + ") VALUES (:"
                + String.join(", :", columns) + ")").params(row).update();
    }

    /** Unlike Map.of, allows null for an empty column. */
    private static Map<String, Object> row(Object... pairs) {
        var row = new HashMap<String, Object>();
        for (int i = 0; i < pairs.length; i += 2) row.put((String) pairs[i], pairs[i + 1]);
        return row;
    }

    private static Type type(String stored) { return Type.valueOf(stored.toUpperCase()); }

    private static NoSuchElementException unknown(UUID simulation) {
        return new NoSuchElementException("Unknown simulation " + simulation);
    }
}
