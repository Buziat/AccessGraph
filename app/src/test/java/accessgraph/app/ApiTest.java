package accessgraph.app;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import accessgraph.company.CompanyStore;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Sends real HTTP requests to a running server that uses the accessgraph_test database. */
@SpringBootTest(classes = AccessGraphApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class ApiTest {
    private static final String BLOCK_EVERYTHING = """
            {"name": "Everyone needs training", "kind": "requirement", "enabled": true,
             "applies": {"type": "has_items", "list": {"value": [true]}},
             "condition": {"type": "compare", "left": {"attribute": "user.custom.training_completed"},
                           "operator": "equal", "right": {"value": true}}}""";

    private record Response(int status, JsonNode body) {}

    @Autowired Environment environment;
    @Autowired CompanyStore store;
    private final HttpClient http = HttpClient.newHttpClient();
    private final List<UUID> started = new ArrayList<>();
    private String simulation;

    @BeforeEach
    void start() throws Exception { simulation = startAnother(); }

    @AfterEach
    void delete() { started.forEach(store::delete); }

    private String startAnother() throws Exception {
        var response = send("POST", "", null, null);
        assertEquals(201, response.status());
        var id = response.body().get("simulation").stringValue();
        started.add(UUID.fromString(id));
        return "/" + id;
    }

    private Response send(String method, String path, String viewAs, String json) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:"
                + environment.getProperty("local.server.port") + "/api/simulations" + path));
        if (viewAs != null) request.header("View-As", viewAs);
        if (json != null) request.header("Content-Type", "application/json");
        request.method(method, json == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json));
        var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        return new Response(response.statusCode(),
                response.body().isEmpty() ? null : JsonMapper.shared().readTree(response.body()));
    }

    private void expect(int status, String method, String path, String viewAs, String json) throws Exception {
        var response = send(method, simulation + path, viewAs, json);
        assertEquals(status, response.status(), () -> method + " " + path + " " + response.body());
    }

    private static String move(String department, String parent) {
        return "{\"type\":\"move_department\",\"department\":\"" + department + "\",\"parent\":\"" + parent + "\"}";
    }

    private static String role(String type, String employee, String role, String scopeType, String scope) {
        return "{\"type\":\"" + type + "\",\"employee\":\"" + employee + "\",\"role\":\"" + role + "\",\"scopeType\":\"" + scopeType
                + "\"" + (scope == null ? "" : ",\"scope\":\"" + scope + "\"") + "}";
    }

    private static String policy(String id, String body) {
        return body.replaceFirst("\\{", "{\"type\": \"save_policy\", \"id\": \"" + id + "\",");
    }

    private Response preview(String viewAs, String change) throws Exception {
        return send("POST", simulation + "/changes/preview", viewAs, change);
    }

    private Response confirm(String viewAs, String change, String token) throws Exception {
        return send("POST", simulation + "/changes", viewAs, "{\"change\":" + change + ",\"token\":\"" + token + "\"}");
    }

    /** Previews and then confirms, as the page does. A refused preview is the result. */
    private void expectChange(int status, String viewAs, String change) throws Exception {
        var response = preview(viewAs, change);
        if (response.status() == 200) response = confirm(viewAs, change, response.body().get("token").stringValue());
        var result = response;
        assertEquals(status, result.status(), () -> change + " " + result.body());
    }

    private String decision(String viewAs, String employee, String action, String document) throws Exception {
        var response = send("POST", simulation + "/decisions", viewAs, "{\"employee\":\"" + employee + "\",\"action\":\"" + action
                + "\"" + (document == null ? "" : ",\"resource\":\"" + document + "\"") + "}");
        return response.status() == 200 ? response.body().get("decision").stringValue() : String.valueOf(response.status());
    }

    private List<String> documents(String viewAs) throws Exception {
        var found = new ArrayList<String>();
        for (var document : send("GET", simulation + "/documents", viewAs, null).body()) {
            var allowed = new ArrayList<String>();
            for (var access : document.get("access"))
                if (access.get("allowed").booleanValue()) allowed.add(access.get("action").stringValue());
            found.add(document.get("id").stringValue() + allowed);
        }
        return found;
    }

    @Test
    void theInterfaceFollowsThePerson() throws Exception {
        assertEquals("[\"approve_members\",\"assign_roles\",\"edit_documents\",\"edit_organization\",\"edit_people\",\"edit_policies\",\"inspect_access\"]",
                send("GET", simulation + "/permissions", "bob", null).body().toString());
        assertEquals("[\"approve_members\"]", send("GET", simulation + "/permissions", "sally", null).body().toString());
        assertEquals("[]", send("GET", simulation + "/permissions", "hana", null).body().toString());
        // Empty brackets mean the document is visible and locked. The forecast is missing, not locked.
        assertEquals(List.of("api[read, approve]", "banana-plan[read, approve]", "handbook[read]", "hermes-budget[]",
                "hermes-plan[read]", "manual[read, approve]", "prototype[]"), documents("sally"));
        assertEquals(List.of("api[read, approve]", "banana-plan[]", "handbook[read]", "manual[read]",
                "prototype[read, approve]"), documents("omar"));
        assertEquals(List.of("forecast[]", "handbook[read]", "hermes-budget[]", "hermes-plan[]"), documents("henry"));
        // Administering the company does not include reading its documents.
        assertEquals(List.of("handbook[read]"), documents("bob"));
        assertEquals(6, send("GET", simulation + "/people", null, null).body().size());
    }

    /** Asking about a hidden document must not reveal that it exists. */
    @Test
    void hiddenLooksTheSameAsMissing() throws Exception {
        for (var action : List.of("read", "approve", "discover", "edit_policies", "destroy")) {
            for (var project : List.of("", ",\"project\":\"hermes\"", ",\"project\":\"nothing\"")) {
                var question = "{\"employee\":\"sally\",\"action\":\"" + action + "\",\"resource\":\"ID\"" + project + "}";
                var hidden = send("POST", simulation + "/decisions", "sally", question.replace("ID", "forecast"));
                var missing = send("POST", simulation + "/decisions", "sally", question.replace("ID", "nonsense"));
                assertEquals(400, hidden.status());
                assertEquals(missing.status(), hidden.status());
                assertEquals(missing.body().toString().replace("nonsense", "forecast"), hidden.body().toString());
            }
        }
        // Someone who may inspect access gets the real answer.
        assertEquals("DENY", decision("bob", "sally", "discover", "forecast"));
        assertEquals("DENY", decision("bob", "bob", "read", "forecast"));
    }

    /** "Unless specifically changed." One policy hides a document and another reveals one. */
    @Test
    void policiesHideAndRevealSingleDocuments() throws Exception {
        var forDocument = """
                {"name": "Exception", "kind": "KIND", "enabled": true,
                 "applies": {"type": "and", "conditions": [
                   {"type": "compare", "left": {"attribute": "request.action"}, "operator": "equal", "right": {"value": "discover"}},
                   {"type": "compare", "left": {"attribute": "resource.id"}, "operator": "equal", "right": {"value": "DOCUMENT"}}]},
                 "condition": {"type": "compare", "left": {"attribute": "user.id"}, "operator": "equal", "right": {"value": "USER"}}}""";
        expectChange(204, "bob", policy("hide", forDocument.replace("KIND", "requirement").replace("DOCUMENT", "hermes-budget").replace("USER", "henry")));
        expectChange(204, "bob", policy("reveal", forDocument.replace("KIND", "grant").replace("DOCUMENT", "forecast").replace("USER", "sally")));
        assertEquals(List.of("api[read, approve]", "banana-plan[read, approve]", "forecast[]", "handbook[read]",
                "hermes-plan[read]", "manual[read, approve]", "prototype[]"), documents("sally"));
        assertEquals("400", decision("sally", "sally", "read", "hermes-budget"));
        assertEquals("DENY", decision("sally", "sally", "read", "forecast"));
        assertTrue(documents("henry").contains("hermes-budget[]"));
    }

    @Test
    void profileShowsWhatIsMissing() throws Exception {
        var henry = send("GET", simulation + "/profile", "henry", null).body();
        assertEquals("[{\"label\":\"Training completed\",\"value\":null}]", henry.get("attributes").toString());
        assertEquals("[\"Hermes\"]", henry.get("projects").toString());
        var bob = send("GET", simulation + "/profile", "bob", null).body();
        assertEquals("[{\"role\":\"Administrator\",\"scope\":null}]", bob.get("roles").toString());
        expect(400, "GET", "/profile", "nobody", null);
    }

    @Test
    void explainingSomeoneElsesAccessNeedsPermission() throws Exception {
        assertEquals("DENY", decision("sally", "sally", "read", "prototype"));
        assertEquals("403", decision("sally", "omar", "read", "prototype"));
        assertEquals("PERMIT", decision("bob", "omar", "read", "prototype"));
        expect(403, "GET", "/administration", "hana", null);
        expect(200, "GET", "/administration", "bob", null);
    }

    @Test
    void changesTakeEffectAndStayInOneSimulation() throws Exception {
        var other = startAnother();
        assertEquals("PERMIT", decision("sally", "sally", "approve", "api"));
        expectChange(403, "sally", move("backend", "operations"));
        expectChange(204, "bob", move("backend", "operations"));
        // The move takes the document out of her sight, so she cannot even ask about it. Bob can.
        assertEquals("400", decision("sally", "sally", "approve", "api"));
        assertEquals("DENY", decision("bob", "sally", "approve", "api"));
        expectChange(400, "bob", move("operations", "backend"));

        var changed = simulation;
        simulation = other;
        assertEquals("PERMIT", decision("sally", "sally", "approve", "api"));
        simulation = changed;
        expect(204, "POST", "/reset", null, null);
        assertEquals("PERMIT", decision("sally", "sally", "approve", "api"));
    }

    /** The prediction from Step 14. Bob's own training record is missing. */
    @Test
    void administratorCannotBeLockedOut() throws Exception {
        expectChange(204, "bob", policy("everyone", BLOCK_EVERYTHING));
        assertEquals("DENY", decision("bob", "bob", "read", "handbook"));
        var explanation = send("POST", simulation + "/decisions", "bob", "{\"employee\":\"bob\",\"action\":\"edit_policies\"}").body();
        assertEquals("PERMIT", explanation.get("decision").stringValue());
        // The explanation is honest. The requirement did fail, and the protected rule overrode it.
        assertTrue(explanation.toString().contains("\"name\":\"Protected administrator rule\",\"kind\":\"GRANT\",\"outcome\":\"PASSED\""));
        assertTrue(explanation.toString().contains("\"name\":\"Everyone needs training\",\"kind\":\"REQUIREMENT\",\"outcome\":\"UNKNOWN_CONDITION\""));
        expectChange(204, "bob", policy("everyone", BLOCK_EVERYTHING.replace("\"enabled\": true", "\"enabled\": false")));
        assertEquals("PERMIT", decision("bob", "bob", "read", "handbook"));
    }

    @Test
    void thereIsAlwaysAnAdministrator() throws Exception {
        expectChange(409, "bob", role("remove_role", "bob", "administrator", "company", null));
        expectChange(204, "bob", role("assign_role", "sally", "administrator", "company", null));
        expectChange(400, "bob", role("assign_role", "sally", "administrator", "company", null));
        expectChange(204, "bob", role("remove_role", "bob", "administrator", "company", null));
        expectChange(403, "bob", policy("everyone", BLOCK_EVERYTHING));
        // The administrator of one department is not an administrator of the company.
        expectChange(204, "sally", role("assign_role", "omar", "administrator", "department", "backend"));
        expectChange(409, "sally", role("remove_role", "sally", "administrator", "company", null));
    }

    /** The quick check from Step 12. Both administrators remove themselves at the same moment. */
    @Test
    void lastTwoAdministratorsCannotBothLeave() throws Exception {
        try (var threads = Executors.newFixedThreadPool(2)) {
            for (int round = 0; round < 15; round++) {
                expectChange(204, "bob", role("assign_role", "sally", "administrator", "company", null));
                var together = new CyclicBarrier(2);
                var results = new ArrayList<Integer>();
                for (var result : threads.invokeAll(List.of(leave(together, "bob"), leave(together, "sally")))) results.add(result.get());
                results.sort(null);
                assertEquals(List.of(204, 409), results);
                expect(204, "POST", "/reset", null, null);
            }
        }
    }

    private Callable<Integer> leave(CyclicBarrier together, String person) {
        return () -> {
            var change = role("remove_role", person, "administrator", "company", null);
            var token = preview(person, change).body().get("token").stringValue();
            together.await();
            return confirm(person, change, token).status();
        };
    }

    /** A policy can let Sally assign roles. She must not be able to use that to become administrator. */
    @Test
    void assigningRolesCannotCreateAnAdministrator() throws Exception {
        expectChange(403, "sally", role("assign_role", "omar", "lead", "project", "kiwi"));
        var delegate = """
                {"name": "Sally assigns roles", "kind": "grant", "enabled": true,
                 "applies": {"type": "compare", "left": {"attribute": "request.action"}, "operator": "equal", "right": {"value": "ACTION"}},
                 "condition": {"type": "compare", "left": {"attribute": "user.id"}, "operator": "equal", "right": {"value": "sally"}}}""";
        expectChange(204, "bob", policy("delegate", delegate.replace("ACTION", "assign_roles")));
        expectChange(204, "sally", role("assign_role", "omar", "lead", "project", "kiwi"));
        expectChange(409, "sally", role("assign_role", "sally", "administrator", "company", null));
        expectChange(409, "sally", role("remove_role", "bob", "administrator", "company", null));
        assertEquals("[\"approve_members\",\"assign_roles\"]", send("GET", simulation + "/permissions", "sally", null).body().toString());
        assertEquals("[\"contributor\",\"hr\",\"lead\",\"manager\",\"software-engineer\"]",
                send("GET", simulation + "/administration", "sally", null).body().get("assignableRoles").toString());
    }

    private static String document(String id, String name, String sensitivity) {
        return "{\"type\":\"save_document\"" + (id == null ? "" : ",\"document\":\"" + id + "\"") + ",\"name\":\"" + name
                + "\",\"documentType\":\"plan\",\"sensitivity\":\"" + sensitivity
                + "\",\"ownerType\":\"department\",\"owner\":\"operations\",\"projects\":[]}";
    }

    private static String person(String id, String name, String department, String attributes) {
        return "{\"type\":\"save_person\"" + (id == null ? "" : ",\"person\":\"" + id + "\"") + ",\"name\":\"" + name
                + "\",\"departments\":[\"" + department + "\"],\"projects\":[\"hermes\"],\"attributes\":" + attributes + "}";
    }

    private static String delegate(String role, String... assignable) {
        return "{\"type\":\"delegate_roles\",\"role\":\"" + role + "\",\"assignable\":["
                + String.join(",", Stream.of(assignable).map(id -> "\"" + id + "\"").toList()) + "]}";
    }

    private void letMayaGiveOut(String... roles) throws Exception { expectChange(204, "bob", delegate("hr", roles)); }

    /** Step 18. The list limits what she gives to anyone, so an accomplice does not help. */
    @Test
    void rolesAreGivenOutOnlyFromTheList() throws Exception {
        // Until Bob changes the list, she gives out nothing.
        expectChange(403, "maya", role("assign_role", "omar", "contributor", "project", "kiwi"));
        letMayaGiveOut("contributor", "software-engineer");
        for (var person : List.of("maya", "omar")) {
            for (var id : List.of("manager", "lead", "hr")) expectChange(403, "maya", role("assign_role", person, id, "company", null));
            expectChange(204, "maya", role("assign_role", person, "contributor", "project", "kiwi"));
            expectChange(204, "maya", role("remove_role", person, "contributor", "project", "kiwi"));
        }
        // Taking a role away follows the same list.
        expectChange(403, "maya", role("remove_role", "omar", "manager", "department", "backend"));
        var refused = preview("maya", role("assign_role", "maya", "manager", "department", "engineering")).body();
        assertEquals("maya may not give out or take away the role Manager", refused.get("message").stringValue());
        assertTrue(refused.get("explanation").toString().contains("\"name\":\"Some roles can give out other roles\",\"kind\":\"GRANT\",\"outcome\":\"FAILED\""));
        assertEquals("[\"contributor\",\"software-engineer\"]", send("GET", simulation + "/administration", "maya", null).body().get("assignableRoles").toString());
        assertTrue(send("GET", simulation + "/administration", "maya", null).body().get("delegations").isNull());

        // She cannot extend her own list, and nobody can put the administrator role on one.
        expectChange(403, "maya", delegate("hr", "manager"));
        expectChange(400, "bob", delegate("hr", "administrator"));
        expectChange(400, "bob", delegate("hr", "missing"));
        expectChange(400, "bob", delegate("missing", "lead"));

        // Bob sees exactly what the list changes. It takes effect at once, in both directions.
        var effects = preview("bob", delegate("hr", "contributor", "manager")).body().get("effects");
        assertEquals(1, effects.size());
        assertEquals("[\"assign_role:Manager\"]", effects.get(0).get("gained").toString());
        assertEquals("[\"assign_role:Software Engineer\"]", effects.get(0).get("lost").toString());
        letMayaGiveOut("contributor", "manager");
        var change = role("assign_role", "omar", "manager", "department", "sales");
        var token = preview("maya", change).body().get("token").stringValue();
        letMayaGiveOut();
        assertEquals(403, confirm("maya", change, token).status());
        assertEquals("[\"edit_people\"]", send("GET", simulation + "/permissions", "maya", null).body().toString());

        // The list belongs to the company-wide role. Holding it for one department does not count.
        letMayaGiveOut("contributor");
        expectChange(204, "bob", role("assign_role", "hana", "hr", "department", "hardware"));
        expectChange(403, "hana", role("assign_role", "hana", "contributor", "project", "kiwi"));
    }

    /** Step 17. Maya may assign roles and may not inspect access. */
    @Test
    void partialPreviewRevealsNothingHidden() throws Exception {
        letMayaGiveOut("manager", "contributor");
        // Omar would see three hidden documents. Bob is told, and Maya is told only that her preview is partial.
        var change = role("assign_role", "omar", "manager", "department", "sales");
        var complete = preview("bob", change).body();
        // The fourth effect is that he would approve new members of Sales and its project.
        assertEquals(4, complete.get("effects").size());
        assertEquals("[\"approve_members:Sales\",\"approve_members:Hermes\"]", complete.get("effects").get(0).get("gained").toString());
        assertEquals("false", complete.get("partial").toString());
        var partial = preview("maya", change).body();
        assertEquals("[]", partial.get("effects").toString());
        assertEquals("true", partial.get("partial").toString());
        // A change with no effects at all looks the same to her.
        var harmless = preview("maya", role("assign_role", "omar", "contributor", "project", "banana")).body();
        assertEquals("[]", harmless.get("effects").toString());
        assertEquals("true", harmless.get("partial").toString());

        // The hidden effects shrink, and neither her token nor her confirmation gives that away.
        expectChange(204, "bob", "{\"type\":\"remove_document\",\"document\":\"forecast\"}");
        assertEquals(3, preview("bob", change).body().get("effects").size());
        assertEquals(partial, preview("maya", change).body());
        assertEquals(204, confirm("maya", change, partial.get("token").stringValue()).status());
        // Project Hermes owns the plan, so managing Sales shows it to him and does not open it.
        assertTrue(documents("omar").contains("hermes-plan[]"));

        // She does see effects on a document that she can see.
        var hidesHandbook = "{\"type\":\"remove_person\",\"person\":\"hana\"}";
        var effects = preview("maya", hidesHandbook).body().get("effects");
        assertEquals(1, effects.size());
        assertEquals("Employee Handbook", effects.get(0).get("documentName").stringValue());
    }

    @Test
    void administrationShowsOnlyWhatIsNeeded() throws Exception {
        var maya = send("GET", simulation + "/administration", "maya", null).body();
        assertTrue(maya.get("documents").isNull());
        assertTrue(maya.get("policies").isNull());
        assertEquals("[\"sales\"]", maya.get("people").get("henry").get("departments").toString());
        for (var hidden : List.of("Forecast", "Hermes Plan", "budget-")) assertTrue(!maya.toString().contains(hidden), hidden);
        assertEquals(8, send("GET", simulation + "/administration", "bob", null).body().get("documents").size());

        expectChange(403, "maya", move("backend", "operations"));
        expectChange(403, "maya", document(null, "Notes", "public"));
        expectChange(403, "maya", role("assign_role", "maya", "administrator", "company", null));
        expectChange(409, "maya", "{\"type\":\"remove_person\",\"person\":\"bob\"}");
        expectChange(409, "bob", "{\"type\":\"remove_person\",\"person\":\"bob\"}");

        // Bob is protected from her even when he is not the last administrator.
        expectChange(204, "bob", role("assign_role", "sally", "administrator", "company", null));
        expectChange(409, "maya", "{\"type\":\"remove_person\",\"person\":\"bob\"}");
        expectChange(204, "bob", role("remove_role", "sally", "administrator", "company", null));

        // With the right to edit documents, she still cannot tell a hidden document from a missing one.
        expectChange(204, "bob", policy("documents", """
                {"name": "HR edits documents", "kind": "grant", "enabled": true,
                 "applies": {"type": "compare", "left": {"attribute": "request.action"}, "operator": "equal", "right": {"value": "edit_documents"}},
                 "condition": {"type": "compare", "left": {"attribute": "user.id"}, "operator": "equal", "right": {"value": "maya"}}}"""));
        assertEquals("[handbook]", send("GET", simulation + "/administration", "maya", null).body().get("documents").propertyNames().toString());
        for (var change : List.of(document("ID", "Mine", "public"), "{\"type\":\"remove_document\",\"document\":\"ID\"}")) {
            var hidden = preview("maya", change.replace("ID", "forecast"));
            assertEquals(400, hidden.status());
            assertEquals(preview("maya", change.replace("ID", "nonsense")).body().toString().replace("nonsense", "forecast"), hidden.body().toString());
        }
        expectChange(204, "maya", document("handbook", "Handbook", "public"));
    }

    /** The prediction from Step 15. An internal document is open to its whole department. */
    @Test
    void documentsAreAddedChangedAndRemoved() throws Exception {
        var added = preview("bob", document(null, "Layoff Plan", "internal")).body().get("effects");
        assertEquals("[\"discover\"]", added.get(0).get("gained").toString());
        assertEquals("Maya", added.get(1).get("name").stringValue());
        assertEquals("[\"discover\",\"read\"]", added.get(1).get("gained").toString());
        assertEquals(2, added.size());
        expectChange(204, "bob", document(null, "Layoff Plan", "internal"));
        var id = documents("maya").stream().filter(d -> d.endsWith("[read]") && !d.startsWith("handbook")).findFirst().orElseThrow().replace("[read]", "");
        assertEquals("new", added.get(1).get("document").stringValue());
        assertTrue(id.length() == 36);

        expectChange(204, "bob", document(id, "Layoff Plan", "restricted"));
        assertTrue(documents("maya").contains(id + "[]"));
        expectChange(204, "bob", "{\"type\":\"remove_document\",\"document\":\"" + id + "\"}");
        assertEquals(List.of("handbook[read]"), documents("maya"));

        expectChange(400, "bob", document(null, " ", "internal"));
        expectChange(400, "bob", document(null, "Plan", "secret"));
        expectChange(400, "bob", document(null, "Plan", "internal").replace("\"plan\"", "\"plann\""));
        expectChange(400, "bob", document(null, "Plan", "internal").replace("operations", "missing"));
        expectChange(400, "bob", document(null, "Plan", "internal").replace("[]", "[null]"));
    }

    /** The question from Step 16. A role that changes nothing today takes effect once training is recorded. */
    @Test
    void trainingUnlocksARoleGivenEarlier() throws Exception {
        letMayaGiveOut("lead");
        assertEquals("[]", preview("maya", role("assign_role", "henry", "lead", "project", "hermes")).body().get("effects").toString());
        assertEquals("[]", preview("bob", role("assign_role", "henry", "lead", "project", "hermes")).body().get("effects").toString());
        expectChange(204, "maya", role("assign_role", "henry", "lead", "project", "hermes"));
        assertTrue(documents("henry").contains("hermes-plan[]"));
        expectChange(204, "maya", person("henry", "Henry", "sales", "{\"training_completed\":true}"));
        assertTrue(documents("henry").contains("hermes-plan[read, approve]"));
        assertTrue(documents("henry").contains("hermes-budget[read, approve]"));
    }

    @Test
    void peopleAreAddedChangedAndRemoved() throws Exception {
        expectChange(204, "bob", person(null, "Zoë", "sales", "{\"training_completed\":true}"));
        String id = null;
        for (var p : send("GET", simulation + "/people", null, null).body())
            if (p.get("name").stringValue().equals("Zoë")) id = p.get("id").stringValue();
        assertEquals(List.of("forecast[read]", "handbook[read]", "hermes-budget[]", "hermes-plan[read]"), documents(id));

        // Bob is an administrator. Editing his other details keeps his roles.
        expectChange(204, "maya", person("bob", "Robert", "sales", "{}"));
        assertEquals("[{\"role\":\"Administrator\",\"scope\":null}]", send("GET", simulation + "/profile", "bob", null).body().get("roles").toString());

        // A person who owns a document cannot disappear and leave it without an owner.
        expectChange(204, "bob", document("handbook", "Handbook", "public").replace("department\",\"owner\":\"operations", "employee\",\"owner\":\"" + id));
        expectChange(409, "maya", "{\"type\":\"remove_person\",\"person\":\"" + id + "\"}");
        expectChange(204, "bob", document("handbook", "Handbook", "public"));
        expectChange(204, "maya", "{\"type\":\"remove_person\",\"person\":\"" + id + "\"}");
        expect(400, "GET", "/documents", id, null);

        expectChange(400, "maya", person("nobody", "New", "sales", "{}"));
        expectChange(400, "maya", person(null, "New", "missing", "{}"));
        expectChange(400, "maya", person(null, "New", "sales", "{\"training_completed\":\"yes\"}"));
        expectChange(400, "maya", person(null, "New", "sales", "{\"training_completed\":null}"));
        expectChange(400, "maya", person(null, "New", "sales", "{\"salary\":1}"));
        expectChange(400, "maya", person(null, "New", "sales", "[]"));
    }

    private static String joins(String person, String departments, String projects) {
        return "{\"type\":\"save_person\",\"person\":\"" + person + "\",\"name\":\"Maya\",\"departments\":" + departments
                + ",\"projects\":" + projects + ",\"attributes\":{\"training_completed\":true}}";
    }

    private static String answer(String type, String person, String placeType, String place) {
        return "{\"type\":\"" + type + "\",\"employee\":\"" + person + "\",\"placeType\":\"" + placeType + "\",\"place\":\"" + place + "\"}";
    }

    /** What each person sees waiting, with a star when they can approve it. */
    private List<String> requests(String viewAs) throws Exception {
        var found = new ArrayList<String>();
        for (var r : send("GET", simulation + "/administration", viewAs, null).body().get("requests"))
            found.add(r.get("name").stringValue() + " " + r.get("placeName").stringValue() + " " + r.get("approvers")
                    + (r.get("canApprove").booleanValue() ? "*" : ""));
        return found;
    }

    /** Step 19. The way around the list of roles that Step 18 left open. */
    @Test
    void joiningNeedsTheNearestPersonInCharge() throws Exception {
        var change = joins("maya", "[\"operations\",\"backend\"]", "[\"banana\",\"kiwi\",\"hermes\"]");
        var shown = preview("maya", change).body();
        assertEquals("[]", shown.get("effects").toString());
        // Banana has a lead. Kiwi has none, so it falls to the manager of Backend, which runs it. Nobody manages Sales.
        assertEquals("[{\"place\":\"Backend\",\"approvers\":[\"Omar\"]},{\"place\":\"Banana\",\"approvers\":[\"Sally\"]},"
                + "{\"place\":\"Hermes\",\"approvers\":[]},{\"place\":\"Kiwi\",\"approvers\":[\"Omar\"]}]", shown.get("waiting").toString());
        expectChange(204, "maya", change);
        expectChange(204, "maya", change);
        assertEquals(List.of("handbook[read]"), documents("maya"));
        assertEquals(List.of("Maya Backend [\"Omar\"]", "Maya Banana [\"Sally\"]", "Maya Hermes []", "Maya Kiwi [\"Omar\"]"), requests("maya"));
        assertEquals(List.of("Maya Backend [\"Omar\"]*", "Maya Kiwi [\"Omar\"]*"), requests("omar"));
        assertEquals(List.of("Maya Banana [\"Sally\"]*"), requests("sally"));
        assertEquals(4, requests("bob").size());
        assertEquals("{}", send("GET", simulation + "/administration", "omar", null).body().get("people").toString());

        // Neither the person who asked nor someone further up can approve.
        for (var other : List.of("maya", "sally", "henry")) expectChange(403, other, answer("approve_join", "maya", "department", "backend"));
        expectChange(403, "sally", answer("decline_join", "maya", "department", "backend"));
        var refused = preview("sally", answer("approve_join", "maya", "department", "backend")).body();
        assertEquals("sally may not approve new members of Backend", refused.get("message").stringValue());
        assertTrue(refused.get("explanation").toString().contains("The nearest manager or lead approves new members"));

        // Approving shows the effects first, like any other change. Then she is in.
        var approve = answer("approve_join", "maya", "department", "backend");
        assertTrue(preview("omar", approve).body().get("effects").toString().contains("API Design"));
        expectChange(204, "omar", approve);
        assertTrue(documents("maya").contains("api[read]"));
        expectChange(409, "omar", approve);
        // Omar declines, Maya takes one back, and an administrator can always answer.
        expectChange(204, "omar", answer("decline_join", "maya", "project", "kiwi"));
        expectChange(204, "maya", answer("decline_join", "maya", "project", "banana"));
        expectChange(204, "bob", answer("approve_join", "maya", "project", "hermes"));
        assertEquals(List.of(), requests("bob"));
        assertEquals(List.of("api[read]", "banana-plan[]", "handbook[read]", "hermes-budget[]", "hermes-plan[read]", "manual[read]", "prototype[]"), documents("maya"));
        // Leaving needs nobody.
        expectChange(204, "maya", joins("maya", "[\"operations\"]", "[]"));
        assertEquals(List.of("handbook[read]"), documents("maya"));
        expectChange(400, "omar", answer("approve_join", "maya", "company", "backend"));
    }

    @Test
    void requestsFollowTheCompany() throws Exception {
        expectChange(204, "maya", joins("maya", "[\"backend\"]", "[]"));
        // Leaving Operations took effect at once. Only joining waits.
        assertEquals("[]", send("GET", simulation + "/profile", "maya", null).body().get("departments").toString());
        // Without Omar, the nearest manager is Sally, two levels up. Without her training, only Bob is left.
        expectChange(204, "bob", role("remove_role", "omar", "manager", "department", "backend"));
        assertEquals(List.of("Maya Backend [\"Sally\"]*"), requests("sally"));
        expectChange(204, "maya", "{\"type\":\"save_person\",\"person\":\"sally\",\"name\":\"Sally\",\"departments\":[\"engineering\"],"
                + "\"projects\":[\"banana\",\"hermes\"],\"attributes\":{}}");
        assertEquals(List.of("Maya Backend []"), requests("maya"));
        expectChange(403, "sally", answer("approve_join", "maya", "department", "backend"));
        // Bob adds her himself, which settles the request. Someone new can also wait, and removing them removes the request.
        expectChange(204, "bob", joins("maya", "[\"backend\"]", "[]"));
        assertEquals(List.of(), requests("bob"));
        expectChange(204, "maya", person(null, "Zoë", "backend", "{}"));
        assertEquals(List.of("Zoë Backend []*", "Zoë Hermes []*"), requests("bob"));
        for (var p : send("GET", simulation + "/people", null, null).body())
            if (p.get("name").stringValue().equals("Zoë")) expectChange(204, "maya", "{\"type\":\"remove_person\",\"person\":\"" + p.get("id").stringValue() + "\"}");
        assertEquals(List.of(), requests("bob"));
    }

    @Test
    void previewShowsTheEffectsAndSavesNothing() throws Exception {
        var shown = preview("bob", move("backend", "operations")).body();
        var effects = new ArrayList<String>();
        for (var e : shown.get("effects")) effects.add(e.get("name").stringValue() + " " + e.get("documentName") + " +" + e.get("gained") + " -" + e.get("lost"));
        assertEquals(List.of(
                "Omar \"Engineering Manual\" +[] -[\"discover\",\"read\"]",
                "Sally \"API Design\" +[] -[\"discover\",\"read\",\"approve\"]",
                "Sally \"Kiwi Prototype\" +[] -[\"discover\"]"), effects);
        assertEquals("PERMIT", decision("sally", "sally", "approve", "api"));

        // Administration is part of the effects.
        var promoted = preview("bob", role("assign_role", "hana", "administrator", "company", null)).body().get("effects");
        assertEquals(1, promoted.size());
        assertTrue(promoted.get(0).get("document").isNull());
        // Five other rights, each of the six roles, and new members of nine departments and projects.
        assertEquals(20, promoted.get(0).get("gained").size());

        // Switching off a policy keeps the rest of it, and switching it on again restores the original effects.
        expectChange(204, "bob", "{\"type\":\"enable_policy\",\"policy\":\"restricted\",\"enabled\":false}");
        assertEquals("PERMIT", decision("sally", "sally", "read", "prototype"));
        expectChange(204, "bob", "{\"type\":\"enable_policy\",\"policy\":\"restricted\",\"enabled\":true}");
        assertEquals("DENY", decision("sally", "sally", "read", "prototype"));
    }

    /** A confirmation covers one change with the effects that were shown, made by someone who may make it. */
    @Test
    void confirmationCoversOnlyWhatWasShown() throws Exception {
        var move = move("backend", "operations");
        var token = preview("bob", move).body().get("token").stringValue();
        assertEquals(409, confirm("bob", move, "guess").status());
        assertEquals(409, confirm("bob", move("backend", "sales"), token).status());
        assertEquals(403, confirm("sally", move, token).status());

        // Meanwhile Hana becomes a manager in Backend. The move does not affect that, so the preview still holds.
        expectChange(204, "bob", role("assign_role", "hana", "manager", "department", "backend"));
        assertEquals(token, preview("bob", move).body().get("token").stringValue());
        // Then she becomes a manager of Engineering. Now the move would also take API Design from her.
        expectChange(204, "bob", role("remove_role", "hana", "manager", "department", "backend"));
        expectChange(204, "bob", role("assign_role", "hana", "manager", "department", "engineering"));
        assertEquals(409, confirm("bob", move, token).status());
        assertEquals("PERMIT", decision("sally", "sally", "approve", "api"));

        var again = preview("bob", move).body();
        assertTrue(again.get("effects").toString().contains("Hana"));
        assertEquals(204, confirm("bob", move, again.get("token").stringValue()).status());
        assertEquals("DENY", decision("bob", "sally", "approve", "api"));
    }

    @Test
    void badRequestsAreExplained() throws Exception {
        var typo = preview("bob", policy("typo", BLOCK_EVERYTHING.replace("training_completed", "trianing")));
        assertEquals(400, typo.status());
        assertEquals("typo.condition.left: unknown custom attribute trianing", typo.body().get("message").stringValue());
        expectChange(400, "bob", policy("typo", BLOCK_EVERYTHING.replace("\"enabled\"", "\"enabeld\"")));
        expectChange(400, "bob", policy("typo", "{"));
        expect(400, "GET", "/documents", null, null);
        expect(400, "GET", "/documents", "nobody", null);
        expectChange(400, "bob", role("assign_role", "sally", "king", "company", null));
        expectChange(400, "bob", role("assign_role", "sally", "lead", "planet", null));
        expectChange(400, "bob", "{\"type\":\"delete_company\"}");
        // A field that belongs to another kind of change is a mistake too.
        expectChange(400, "bob", "{\"type\":\"enable_policy\",\"policy\":\"training\",\"enabled\":true,\"parent\":\"sales\"}");
        expectChange(400, "bob", "{\"type\":\"enable_policy\",\"policy\":\"missing\",\"enabled\":true}");
        expect(400, "POST", "/changes", "bob", "{\"change\":" + move("backend", "operations") + "}");
        assertEquals("400", decision("bob", "bob", "destroy", "api"));
        assertEquals("400", decision("bob", "bob", "read", null));
        assertEquals(404, send("GET", "/" + UUID.randomUUID() + "/people", null, null).status());
        assertEquals(400, send("GET", "/not-an-id/people", null, null).status());
    }
}
