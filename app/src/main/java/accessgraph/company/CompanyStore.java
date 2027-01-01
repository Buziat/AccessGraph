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
        insert("simulations", simulation, row("name", company.name()));
        fill(simulation, company);
    }

    /** Puts another company in the place of this one. The row that others lock stays, so they wait instead of finding nothing. */
    @Transactional
    public void replace(UUID simulation, Company company) {
        // In this order because departments, projects, roles and facts cannot go while anything still uses them.
        for (var table : List.of("history", "resources", "users", "policies", "projects", "departments", "roles", "user_attribute_definitions"))
            db.sql("DELETE FROM " + table + " WHERE simulation_id = :s").param("s", simulation).update();
        rename(simulation, company.name());
        fill(simulation, company);
    }

    private void fill(UUID simulation, Company company) {
        // A parent must exist before its children.
        company.departments().keySet().stream()
                .sorted(Comparator.comparingInt(id -> company.departmentPath(id).size()))
                .forEach(id -> insert("departments", simulation, row("department_id", id,
                        "name", company.departments().get(id).name(),
                        "parent_id", company.departments().get(id).parent().orElse(null))));
        company.projects().forEach((id, p) -> insert("projects", simulation, row("project_id", id, "name", p.name(),
                "department_id", p.department().orElse(null))));
        company.roles().forEach((id, name) -> insert("roles", simulation, row("role_id", id, "name", name)));
        company.attributes().forEach((key, a) -> saveFact(simulation, key, a, Set.of()));
        company.employees().forEach((id, e) -> {
            savePerson(simulation, id, e);
            for (var r : e.roles()) insert("role_assignments", simulation, assignment(id, r));
            saveGiving(simulation, id, e.mayGive());
            replaceLinks(simulation, "fact_recorders", "user_id", id, "attribute_key", e.mayRecord());
        });
        company.resources().forEach((id, r) -> saveDocument(simulation, id, r));
        savePending(simulation, company.pending());
        for (var rule : company.rules()) savePolicy(simulation, rule);
        company.employees().forEach((id, e) -> saveExceptions(simulation, id, e.exceptions()));
    }

    /** Deletes in this order because departments, projects and roles cannot go while anything still uses them. */
    @Transactional
    public void delete(UUID simulation) {
        for (var table : List.of("resources", "users", "policies", "projects", "simulations")) {
            db.sql("DELETE FROM " + table + " WHERE simulation_id = :s").param("s", simulation).update();
        }
    }

    /** Notes that someone opened this company. Once an hour is enough and saves writing on every request. */
    @Transactional
    public void touch(UUID simulation) {
        db.sql("UPDATE simulations SET last_used_at = now() WHERE simulation_id = :s AND last_used_at < now() - interval '1 hour'")
                .param("s", simulation).update();
    }

    /**
     * Deletes companies nobody has opened for 30 days, and more if there are too many. One used in the last hour
     * always stays, so a flood of new companies cannot delete one that somebody is using.
     */
    @Transactional
    public void deleteUnused(int keep) {
        db.sql("""
                SELECT simulation_id FROM simulations WHERE last_used_at < now() - interval '30 days'
                    OR last_used_at < now() - interval '1 hour'
                        AND simulation_id IN (SELECT simulation_id FROM simulations ORDER BY last_used_at DESC OFFSET :keep)
                ORDER BY simulation_id FOR UPDATE SKIP LOCKED
                """).param("keep", keep).query(UUID.class).list().forEach(this::delete);
    }

    public int countSimulations() { return db.sql("SELECT count(*) FROM simulations").query(Integer.class).single(); }

    public int countHistory(UUID simulation) {
        return db.sql("SELECT count(*) FROM history WHERE simulation_id = :s").param("s", simulation).query(Integer.class).single();
    }

    @Transactional
    public void rename(UUID simulation, String name) {
        db.sql("UPDATE simulations SET name = :name WHERE simulation_id = :s").param("name", name).param("s", simulation).update();
    }

    /**
     * Locks the simulation first, so two administrators cannot each make a move that is valid alone
     * and creates a cycle together. The second move waits, then sees the first.
     */
    @Transactional
    public void savePlace(UUID simulation, Place place, String name, Optional<String> parent) {
        lock(simulation);
        read(simulation).savePlace(place, name, parent);
        db.sql(place.type() == ScopeType.DEPARTMENT ? """
                INSERT INTO departments (simulation_id, department_id, name, parent_id) VALUES (:s, :id, :name, :parent)
                ON CONFLICT (simulation_id, department_id) DO UPDATE SET name = excluded.name, parent_id = excluded.parent_id
                """ : """
                INSERT INTO projects (simulation_id, project_id, name, department_id) VALUES (:s, :id, :name, :parent)
                ON CONFLICT (simulation_id, project_id) DO UPDATE SET name = excluded.name, department_id = excluded.department_id
                """).param("s", simulation).param("id", place.id()).param("name", name).param("parent", parent.orElse(null)).update();
    }

    /** Takes its members and roles with it. The database refuses if anything else still uses the place. */
    @Transactional
    public void removePlace(UUID simulation, Place place, Set<Pending> pending) {
        savePending(simulation, pending);
        for (var table : place.type() == ScopeType.DEPARTMENT ? List.of("role_assignments", "user_departments", "departments") : List.of("role_assignments", "user_projects", "projects"))
            db.sql("DELETE FROM " + table + " WHERE simulation_id = :s AND " + (place.type() == ScopeType.DEPARTMENT ? "department_id" : "project_id") + " = :id")
                    .param("s", simulation).param("id", place.id()).update();
    }

    /**
     * Creates or replaces a policy. This is the only way policies are written. The dependency rows come from
     * the checked expressions in the same transaction, so they cannot disagree with the policy. Exceptions stay as they
     * are. The caller knows which ones stop covering the policy when its logic changes, and saves those.
     */
    @Transactional
    public void savePolicy(UUID simulation, Rule rule) {
        lock(simulation);
        var dependencies = PolicyCheck.check(rule, attributes(simulation));
        db.sql("""
                INSERT INTO policies (simulation_id, policy_id, name, kind, enabled, position, applies, condition, title)
                VALUES (:s, :id, :name, :kind, :enabled,
                    (SELECT coalesce(max(position), 0) + 1 FROM policies WHERE simulation_id = :s),
                    CAST(:applies AS jsonb), CAST(:condition AS jsonb), CAST(:title AS jsonb))
                ON CONFLICT (simulation_id, policy_id) DO UPDATE SET name = excluded.name, kind = excluded.kind,
                    enabled = excluded.enabled, applies = excluded.applies, condition = excluded.condition, title = excluded.title
                """)
                .param("s", simulation).param("id", rule.id()).param("name", rule.name())
                .param("kind", rule.kind().name().toLowerCase()).param("enabled", rule.enabled())
                .param("applies", PolicyJson.write(rule.applies())).param("condition", PolicyJson.write(rule.condition()))
                .param("title", rule.title().map(PolicyTitle.Saved::write).orElse(null)).update();
        db.sql("DELETE FROM policy_attribute_dependencies WHERE simulation_id = :s AND policy_id = :id")
                .param("s", simulation).param("id", rule.id()).update();
        for (var key : dependencies) insert("policy_attribute_dependencies", simulation,
                row("policy_id", rule.id(), "attribute_key", key));
    }

    @Transactional
    public void saveGiving(UUID simulation, String person, Set<String> roles) {
        replaceLinks(simulation, "role_givers", "user_id", person, "role_id", roles);
    }

    /** Creates or changes a fact, and replaces who may record it. */
    @Transactional
    public void saveFact(UUID simulation, String key, AttributeDefinition fact, Set<String> recorders) {
        db.sql("""
                INSERT INTO user_attribute_definitions (simulation_id, attribute_key, label, value_type, item_type, options)
                VALUES (:s, :key, :label, :type, :item, :options)
                ON CONFLICT (simulation_id, attribute_key) DO UPDATE SET label = excluded.label, value_type = excluded.value_type,
                    item_type = excluded.item_type, options = excluded.options
                """).param("s", simulation).param("key", key).param("label", fact.label()).param("type", fact.type().name().toLowerCase())
                .param("item", fact.itemType().map(t -> t.name().toLowerCase()).orElse(null)).param("options", fact.options().toArray(String[]::new)).update();
        replaceLinks(simulation, "fact_recorders", "attribute_key", key, "user_id", recorders);
    }

    @Transactional
    public void removePolicies(UUID simulation, List<String> ids) {
        for (var id : ids) db.sql("DELETE FROM policies WHERE simulation_id = :s AND policy_id = :id").param("s", simulation).param("id", id).update();
    }

    /** Also removes every record of the fact. The database refuses while a policy still uses it. */
    @Transactional
    public void removeFact(UUID simulation, String key) {
        for (var sql : List.of("UPDATE users SET attributes = attributes - :key WHERE simulation_id = :s",
                "DELETE FROM user_attribute_definitions WHERE simulation_id = :s AND attribute_key = :key"))
            db.sql(sql).param("s", simulation).param("key", key).update();
    }

    /** Replaces all of one person's exceptions. */
    @Transactional
    public void saveExceptions(UUID simulation, String person, Map<String, Set<String>> exceptions) {
        db.sql("DELETE FROM exceptions WHERE simulation_id = :s AND user_id = :id").param("s", simulation).param("id", person).update();
        exceptions.forEach((document, rules) -> {
            insert("exceptions", simulation, row("user_id", person, "resource_id", document));
            for (var rule : rules) insert("exception_rules", simulation, row("user_id", person, "resource_id", document, "policy_id", rule));
        });
    }

    /** Creates or replaces everything about a person except their roles, their exceptions and what they may give out or record. */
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
    public void savePending(UUID simulation, Set<Pending> pending) {
        db.sql("DELETE FROM pending_requests WHERE simulation_id = :s").param("s", simulation).update();
        for (var r : pending) {
            var values = switch (r.ask()) {
                case RoleAssignment role -> assignment(r.employee(), role);
                case Place(var type, var id) -> row("user_id", r.employee(), type == ScopeType.DEPARTMENT ? "department_id" : "project_id", id);
                case Reading reading -> row("user_id", r.employee(), "resource_id", reading.document());
            };
            values.put("requested_by", r.requestedBy());
            insert("pending_requests", simulation, values);
        }
    }

    /** Entries are only ever added. They go away with the whole simulation. */
    @Transactional
    public void addHistory(UUID simulation, History.Source source, History.Entry entry) {
        var values = entry.role().map(role -> assignment(null, role)).orElseGet(() -> row());
        values.remove("user_id");
        values.putAll(row("actor_id", source.actor(), "actor_name", source.actorName(), "asked_by_id", source.askedBy().orElse(null),
                "asked_by_name", source.askedByName().orElse(null),
                "stepped_in_for", source.steppedInFor().isEmpty() ? null : source.steppedInFor().toArray(String[]::new),
                "kind", entry.kind().name().toLowerCase(), "description", entry.text(), "subject_id", entry.person().orElse(null)));
        insert("history", simulation, values);
    }

    /** The latest first. */
    @Transactional(readOnly = true)
    public List<History.Event> history(UUID simulation) {
        return db.sql("SELECT * FROM history WHERE simulation_id = :s ORDER BY event_id DESC").param("s", simulation)
                .query((row, number) -> new History.Event(row.getTimestamp("happened_at").toInstant(),
                        new History.Source(row.getString("actor_id"), row.getString("actor_name"), Optional.ofNullable(row.getString("asked_by_id")),
                                Optional.ofNullable(row.getString("asked_by_name")),
                                row.getArray("stepped_in_for") == null ? List.of() : List.of((String[]) row.getArray("stepped_in_for").getArray())),
                        new History.Entry(History.Kind.valueOf(row.getString("kind").toUpperCase()), row.getString("description"),
                                Optional.ofNullable(row.getString("subject_id")),
                                row.getString("role_id") == null ? Optional.empty() : Optional.of(role(row))))).list();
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
        var name = db.sql("SELECT name FROM simulations WHERE simulation_id = :s")
                .param("s", simulation).query(String.class).optional().orElseThrow(() -> unknown(simulation));

        var departments = map(simulation, "departments", "department_id", row -> new Department(
                row.getString("name"), Optional.ofNullable(row.getString("parent_id"))));
        var projects = map(simulation, "projects", "project_id", row -> new Project(
                row.getString("name"), Optional.ofNullable(row.getString("department_id"))));
        var roles = map(simulation, "roles", "role_id", row -> row.getString("name"));
        var giving = links(simulation, "role_givers", "user_id", "role_id");
        var recording = links(simulation, "fact_recorders", "user_id", "attribute_key");
        var attributes = attributes(simulation);

        // One query per table, then grouped here. Querying once per employee would slow down as the company grows.
        var userDepartments = links(simulation, "user_departments", "user_id", "department_id");
        var userProjects = links(simulation, "user_projects", "user_id", "project_id");
        var assignments = new HashMap<String, List<RoleAssignment>>();
        db.sql("SELECT * FROM role_assignments WHERE simulation_id = :s ORDER BY assignment_id")
                .param("s", simulation).query(row -> {
                    assignments.computeIfAbsent(row.getString("user_id"), id -> new ArrayList<>()).add(role(row));
                });
        var exceptions = new HashMap<String, Map<String, Set<String>>>();
        db.sql("SELECT * FROM exceptions LEFT JOIN exception_rules USING (simulation_id, user_id, resource_id) WHERE simulation_id = :s")
                .param("s", simulation).query(row -> {
                    var rules = exceptions.computeIfAbsent(row.getString("user_id"), id -> new HashMap<>())
                            .computeIfAbsent(row.getString("resource_id"), id -> new HashSet<>());
                    if (row.getString("policy_id") != null) rules.add(row.getString("policy_id"));
                });
        var employees = map(simulation, "users", "user_id", row -> {
            var id = row.getString("user_id");
            return new Employee(row.getString("display_name"), userDepartments.getOrDefault(id, Set.of()),
                    userProjects.getOrDefault(id, Set.of()), assignments.getOrDefault(id, List.of()),
                    AttributeJson.read(row.getString("attributes"), attributes), giving.getOrDefault(id, Set.of()),
                    recording.getOrDefault(id, Set.of()),
                    exceptions.getOrDefault(id, Map.of()));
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
                        PolicyJson.read(row.getString("applies")), PolicyJson.read(row.getString("condition")),
                        Optional.ofNullable(row.getString("title")).map(PolicyTitle.Saved::read))).list();
        var pending = new HashSet<Pending>();
        db.sql("SELECT * FROM pending_requests WHERE simulation_id = :s").param("s", simulation).query(row -> {
            var department = row.getString("department_id");
            Ask ask = row.getString("resource_id") != null ? new Reading(row.getString("user_id"), row.getString("resource_id"))
                    : row.getString("role_id") != null ? role(row) : department != null ? new Place(ScopeType.DEPARTMENT, department)
                    : new Place(ScopeType.PROJECT, row.getString("project_id"));
            pending.add(new Pending(row.getString("user_id"), ask, row.getString("requested_by")));
        });
        return new Company(name, departments, projects, roles, attributes, employees, resources, rules, pending);
    }

    private static RoleAssignment role(ResultSet row) throws SQLException {
        var department = row.getString("department_id");
        var project = row.getString("project_id");
        var type = department != null ? ScopeType.DEPARTMENT : project != null ? ScopeType.PROJECT : ScopeType.COMPANY;
        return new RoleAssignment(row.getString("role_id"), type, Optional.ofNullable(department != null ? department : project));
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
