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
        assertEquals("[\"assign_roles\",\"edit_organization\",\"edit_policies\",\"inspect_access\"]",
                send("GET", simulation + "/permissions", "bob", null).body().toString());
        assertEquals("[]", send("GET", simulation + "/permissions", "sally", null).body().toString());
        // Empty brackets mean the document is visible and locked. The forecast is missing, not locked.
        assertEquals(List.of("api[read, approve]", "banana-plan[read, approve]", "handbook[read]", "hermes-budget[]",
                "hermes-plan[read]", "manual[read, approve]", "prototype[]"), documents("sally"));
        assertEquals(List.of("api[read, approve]", "banana-plan[]", "handbook[read]", "manual[read]",
                "prototype[read, approve]"), documents("omar"));
        assertEquals(List.of("forecast[]", "handbook[read]", "hermes-budget[]", "hermes-plan[]"), documents("henry"));
        // Administering the company does not include reading its documents.
        assertEquals(List.of("handbook[read]"), documents("bob"));
        assertEquals(5, send("GET", simulation + "/people", null, null).body().size());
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
        expect(403, "GET", "/company", "sally", null);
        expect(200, "GET", "/company", "bob", null);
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
        // A preview shows other people's access, so assigning roles also needs the right to inspect it.
        expectChange(403, "sally", role("assign_role", "omar", "lead", "project", "kiwi"));
        expectChange(204, "bob", policy("inspect", delegate.replace("ACTION", "inspect_access")));
        expectChange(204, "sally", role("assign_role", "omar", "lead", "project", "kiwi"));
        expectChange(409, "sally", role("assign_role", "sally", "administrator", "company", null));
        expectChange(409, "sally", role("remove_role", "bob", "administrator", "company", null));
        assertEquals("[\"assign_roles\",\"inspect_access\"]", send("GET", simulation + "/permissions", "sally", null).body().toString());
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
        assertEquals(4, promoted.get(0).get("gained").size());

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
