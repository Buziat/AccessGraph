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
    private static final String ADMIN = "role=administrator&type=company";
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
        expect(204, "PUT", "/policies/hide", "bob",
                forDocument.replace("KIND", "requirement").replace("DOCUMENT", "hermes-budget").replace("USER", "henry"));
        expect(204, "PUT", "/policies/reveal", "bob",
                forDocument.replace("KIND", "grant").replace("DOCUMENT", "forecast").replace("USER", "sally"));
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
        expect(403, "PUT", "/departments/backend/parent", "sally", "{\"parent\":\"operations\"}");
        expect(204, "PUT", "/departments/backend/parent", "bob", "{\"parent\":\"operations\"}");
        // The move takes the document out of her sight, so she cannot even ask about it. Bob can.
        assertEquals("400", decision("sally", "sally", "approve", "api"));
        assertEquals("DENY", decision("bob", "sally", "approve", "api"));
        expect(400, "PUT", "/departments/operations/parent", "bob", "{\"parent\":\"backend\"}");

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
        expect(204, "PUT", "/policies/everyone", "bob", BLOCK_EVERYTHING);
        assertEquals("DENY", decision("bob", "bob", "read", "handbook"));
        var explanation = send("POST", simulation + "/decisions", "bob", "{\"employee\":\"bob\",\"action\":\"edit_policies\"}").body();
        assertEquals("PERMIT", explanation.get("decision").stringValue());
        // The explanation is honest. The requirement did fail, and the protected rule overrode it.
        assertTrue(explanation.toString().contains("\"name\":\"Protected administrator rule\",\"kind\":\"GRANT\",\"outcome\":\"PASSED\""));
        assertTrue(explanation.toString().contains("\"name\":\"Everyone needs training\",\"kind\":\"REQUIREMENT\",\"outcome\":\"UNKNOWN_CONDITION\""));
        expect(204, "PUT", "/policies/everyone", "bob", BLOCK_EVERYTHING.replace("\"enabled\": true", "\"enabled\": false"));
        assertEquals("PERMIT", decision("bob", "bob", "read", "handbook"));
    }

    @Test
    void thereIsAlwaysAnAdministrator() throws Exception {
        expect(409, "DELETE", "/people/bob/roles?" + ADMIN, "bob", null);
        expect(204, "POST", "/people/sally/roles?" + ADMIN, "bob", null);
        expect(400, "POST", "/people/sally/roles?" + ADMIN, "bob", null);
        expect(204, "DELETE", "/people/bob/roles?" + ADMIN, "bob", null);
        expect(403, "PUT", "/policies/everyone", "bob", BLOCK_EVERYTHING);
        // The administrator of one department is not an administrator of the company.
        expect(204, "POST", "/people/omar/roles?role=administrator&type=department&scope=backend", "sally", null);
        expect(409, "DELETE", "/people/sally/roles?" + ADMIN, "sally", null);
    }

    /** The quick check from Step 12. Both administrators remove themselves at the same moment. */
    @Test
    void lastTwoAdministratorsCannotBothLeave() throws Exception {
        try (var threads = Executors.newFixedThreadPool(2)) {
            for (int round = 0; round < 15; round++) {
                expect(204, "POST", "/people/sally/roles?" + ADMIN, "bob", null);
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
            together.await();
            return send("DELETE", simulation + "/people/" + person + "/roles?" + ADMIN, person, null).status();
        };
    }

    /** A policy can let Sally assign roles. She must not be able to use that to become administrator. */
    @Test
    void assigningRolesCannotCreateAnAdministrator() throws Exception {
        expect(403, "POST", "/people/omar/roles?role=lead&type=project&scope=kiwi", "sally", null);
        expect(204, "PUT", "/policies/delegate", "bob", """
                {"name": "Sally assigns roles", "kind": "grant", "enabled": true,
                 "applies": {"type": "compare", "left": {"attribute": "request.action"}, "operator": "equal", "right": {"value": "assign_roles"}},
                 "condition": {"type": "compare", "left": {"attribute": "user.id"}, "operator": "equal", "right": {"value": "sally"}}}""");
        expect(204, "POST", "/people/omar/roles?role=lead&type=project&scope=kiwi", "sally", null);
        expect(409, "POST", "/people/sally/roles?" + ADMIN, "sally", null);
        expect(409, "DELETE", "/people/bob/roles?" + ADMIN, "sally", null);
        assertEquals("[\"assign_roles\"]", send("GET", simulation + "/permissions", "sally", null).body().toString());
    }

    @Test
    void badRequestsAreExplained() throws Exception {
        var typo = send("PUT", simulation + "/policies/typo", "bob", BLOCK_EVERYTHING.replace("training_completed", "trianing"));
        assertEquals(400, typo.status());
        assertEquals("typo.condition.left: unknown custom attribute trianing", typo.body().get("message").stringValue());
        expect(400, "PUT", "/policies/typo", "bob", BLOCK_EVERYTHING.replace("\"enabled\"", "\"enabeld\""));
        expect(400, "PUT", "/policies/typo", "bob", "{");
        expect(400, "GET", "/documents", null, null);
        expect(400, "GET", "/documents", "nobody", null);
        expect(400, "POST", "/people/sally/roles?role=king&type=company", "bob", null);
        expect(400, "POST", "/people/sally/roles?role=lead&type=planet", "bob", null);
        assertEquals("400", decision("bob", "bob", "destroy", "api"));
        assertEquals("400", decision("bob", "bob", "read", null));
        assertEquals(404, send("GET", "/" + UUID.randomUUID() + "/people", null, null).status());
        assertEquals(400, send("GET", "/not-an-id/people", null, null).status());
    }
}
