package accessgraph.app;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import accessgraph.company.Company;
import accessgraph.company.Company.RoleAssignment;
import accessgraph.company.Company.ScopeType;
import accessgraph.company.CompanyStore;
import accessgraph.company.History;
import accessgraph.company.OtherCompanies;
import accessgraph.company.SampleCompany;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Sends real HTTP requests to a running server that uses the accessgraph_test database. Each test has its own company, so they can overlap. */
@Execution(ExecutionMode.CONCURRENT)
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
        var name = Map.of("backend", "Backend", "operations", "Operations").get(department);
        return place("department", department, name, parent, null);
    }

    private static String place(String type, String id, String name, String parent, String head) {
        return "{\"type\":\"save_place\",\"placeType\":\"" + type + "\",\"name\":\"" + name + "\"" + (id == null ? "" : ",\"place\":\"" + id + "\"")
                + (parent == null ? "" : ",\"parent\":\"" + parent + "\"") + (head == null ? "" : ",\"head\":\"" + head + "\"") + "}";
    }

    private static String removePlace(String type, String id) {
        return "{\"type\":\"remove_place\",\"placeType\":\"" + type + "\",\"place\":\"" + id + "\"}";
    }

    private static String rename(String name) { return "{\"type\":\"rename_company\",\"name\":\"" + name + "\"}"; }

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

    /** With everything that the preview says to send back. */
    private Response confirm(String viewAs, String change, JsonNode preview) throws Exception {
        return send("POST", simulation + "/changes", viewAs, "{\"change\":" + change + ",\"nonce\":" + preview.get("nonce") + ",\"token\":" + preview.get("token") + "}");
    }

    /** Previews and then confirms, as the page does. A refused preview is the result. */
    private void expectChange(int status, String viewAs, String change) throws Exception {
        var response = preview(viewAs, change);
        if (response.status() == 200) response = confirm(viewAs, change, response.body());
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
        assertEquals("[\"approve_access\",\"approve_members\",\"approve_roles\",\"assign_roles\",\"bypass_rules\",\"define_facts\",\"edit_attributes\",\"edit_documents\",\"edit_organization\",\"edit_people\",\"edit_policies\",\"inspect_access\"]",
                send("GET", simulation + "/permissions", "bob", null).body().toString());
        assertEquals("[\"approve_access\",\"approve_members\",\"approve_roles\"]", send("GET", simulation + "/permissions", "sally", null).body().toString());
        assertEquals("[]", send("GET", simulation + "/permissions", "hana", null).body().toString());
        // Empty brackets mean the document is visible and locked. The forecast is missing, not locked.
        assertEquals(List.of("api[read, approve]", "banana-plan[read, approve]", "handbook[read]", "hermes-budget[]",
                "hermes-plan[read]", "manual[read, approve]", "prototype[]"), documents("sally"));
        assertEquals(List.of("api[read, approve]", "banana-plan[]", "handbook[read]", "manual[read]",
                "prototype[read, approve]"), documents("omar"));
        assertEquals(List.of("forecast[]", "handbook[read]", "hermes-budget[]", "hermes-plan[]"), documents("henry"));
        // An administrator can do everything, whatever the policies say.
        assertEquals(List.of("api", "banana-plan", "forecast", "handbook", "hermes-budget", "hermes-plan", "manual", "prototype").stream().map(id -> id + "[read, approve]").toList(), documents("bob"));
        assertEquals(9, send("GET", simulation + "/people", null, null).body().size());
    }

    private String companyName() throws Exception { return send("GET", simulation + "/chart", null, null).body().get("name").stringValue(); }

    @Test
    void theCompanyCanBeRenamed() throws Exception {
        assertEquals("Buziat Industries", companyName());
        var other = startAnother();
        // Spaces around the name are dropped, and other characters stay as they are.
        assertEquals("[]", preview("visitor", rename("  Łódź & <b>Sons</b> 🚀 ")).body().get("effects").toString());
        expectChange(204, "visitor", rename("  Łódź & <b>Sons</b> 🚀 "));
        assertEquals("Łódź & <b>Sons</b> 🚀", companyName());
        assertEquals("Buziat Industries", send("GET", other + "/chart", null, null).body().get("name").stringValue());
        assertTrue(send("GET", simulation + "/history", "bob", null).body().toString().contains("Renamed the company from Buziat Industries to Łódź & <b>Sons</b> 🚀"));
        // An administrator inside the company can do it too, and nobody else.
        expectChange(204, "bob", rename("x".repeat(100)));
        for (var person : List.of("sally", "omar", "maya", "hana", "henry")) expectChange(403, person, rename("Mine"));
        for (var name : List.of("", "   ", "x".repeat(101), "x".repeat(100))) expectChange(400, "visitor", rename(name));
        expectChange(400, "visitor", "{\"type\":\"rename_company\"}");
        // Another change keeps the name.
        expectChange(204, "visitor", move("backend", "operations"));
        assertEquals("x".repeat(100), companyName());
        assertEquals("x".repeat(100), send("GET", simulation + "/administration", "visitor", null).body().get("name").stringValue());
        expect(204, "POST", "/reset", null, null);
        assertEquals("Buziat Industries", companyName());
    }

    /** Only Engineering, Backend and Banana have a head here. A company can start that way, though no change can make it so. */
    private void startWithVacancies(UnaryOperator<Company> change) {
        var company = SampleCompany.create().removePerson("nora").removePerson("priya").removePerson("victor");
        company = company.removeRole("omar", new RoleAssignment("lead", ScopeType.PROJECT, Optional.of("kiwi")))
                .removeRole("sally", new RoleAssignment("manager", ScopeType.DEPARTMENT, Optional.of("software")));
        var id = UUID.randomUUID();
        store.create(id, change.apply(company));
        started.add(id);
        simulation = "/" + id;
    }

    private void refusedWithoutHead(String viewAs, String change, String message) throws Exception {
        var refused = preview(viewAs, change);
        assertEquals(409, refused.status(), () -> refused.body().toString());
        assertEquals(message + " first", refused.body().get("message").stringValue());
    }

    /** The last manager or lead stays until someone else has the role. */
    @Test
    void everyPlaceKeepsAHead() throws Exception {
        assertEquals(Set.of(), SampleCompany.create().withoutHead());
        var steppingDown = role("remove_role", "omar", "manager", "department", "backend");
        var leaving = "{\"type\":\"remove_person\",\"person\":\"omar\"}";
        // It holds for everyone who could otherwise do this, and also for the visitor.
        for (var person : List.of("bob", "visitor")) refusedWithoutHead(person, steppingDown, "Backend would have nobody in charge. Make someone else its head");
        for (var person : List.of("maya", "bob", "visitor")) refusedWithoutHead(person, leaving, "Backend and Kiwi would have nobody in charge. Make someone else their head");
        // Someone who only asked for the role is not the head yet.
        letMayaGiveOut("manager");
        expectChange(204, "maya", role("assign_role", "hana", "manager", "department", "backend"));
        refusedWithoutHead("bob", steppingDown, "Backend would have nobody in charge. Make someone else its head");
        expectChange(204, "sally", answer("approve", "hana", "manager", "department", "backend"));

        // With two managers either one can leave, and not both. The second change was shown before the first was made.
        var other = role("remove_role", "hana", "manager", "department", "backend");
        var token = preview("bob", other).body().get("token").stringValue();
        expectChange(204, "bob", steppingDown);
        assertEquals(409, confirm("bob", other, token).status());
        refusedWithoutHead("maya", leaving, "Kiwi would have nobody in charge. Make someone else its head");
        expectChange(204, "bob", role("assign_role", "hana", "lead", "project", "kiwi"));
        expectChange(204, "maya", leaving);

        // A company that started with vacancies can still be changed, and filled.
        startWithVacancies(c -> c);
        expectChange(204, "bob", person("henry", "Hank", "sales", "{}"));
        expectChange(204, "bob", role("assign_role", "henry", "manager", "department", "sales"));
        refusedWithoutHead("bob", role("remove_role", "henry", "manager", "department", "sales"), "Sales would have nobody in charge. Make someone else its head");
    }

    private void refused(int status, String viewAs, String change, String message) throws Exception {
        var refused = preview(viewAs, change);
        assertEquals(status + " " + message, refused.status() + " " + refused.body().get("message").stringValue());
    }

    private String placeCalled(String kind, String name) throws Exception {
        for (var e : send("GET", simulation + "/chart", null, null).body().get(kind).properties()) if (e.getValue().get("name").stringValue().equals(name)) return e.getKey();
        throw new AssertionError("No " + name);
    }

    @Test
    void departmentsAndProjectsAreAddedChangedAndRemoved() throws Exception {
        refused(400, "bob", place("department", null, "Robotics", "engineering", null), "Choose who is in charge first");
        var shown = preview("visitor", place("department", null, " Robotics ", "engineering", "hana")).body();
        assertEquals("[]", shown.get("waiting").toString());
        assertTrue(shown.get("effects").toString().contains("\"name\":\"Hana\",\"document\":null,\"documentName\":null,\"gained\":[\"approve_members:Robotics\"]"), shown.toString());
        expectChange(204, "visitor", place("department", null, " Robotics ", "engineering", "hana"));
        assertEquals(List.of("Made Hana Manager of Robotics / You *", "Added Hana to Robotics / You", "Added the department Robotics under Engineering / You"), history(""));
        var robotics = placeCalled("departments", "Robotics");
        // She is in charge at once, and she stays until someone else is.
        expectChange(204, "maya", joins("maya", "[\"operations\",\"" + robotics + "\"]", "[]"));
        assertEquals(List.of("Maya joining Robotics [\"Hana\"]*"), requests("hana"));
        refusedWithoutHead("bob", role("remove_role", "hana", "manager", "department", robotics), "Robotics would have nobody in charge. Make someone else its head");

        // A project works the same way. Its lead reads its documents, because they join it.
        expectChange(204, "bob", place("project", null, "Apollo", robotics, "henry"));
        var apollo = placeCalled("projects", "Apollo");
        assertEquals("[\"Apollo\",\"Hermes\"]", send("GET", simulation + "/profile", "henry", null).body().get("projects").toString());

        // A name belongs to one place, whatever its kind. Another name changes nobody's access.
        for (var name : List.of("Backend", "bAnana")) refused(400, "bob", place("project", null, name, null, "henry"), "There is already a department or project called “" + name + "”");
        assertEquals("[]", preview("bob", place("department", "backend", "Core", "software", null)).body().get("effects").toString());
        expectChange(204, "bob", place("department", "backend", "Core", "software", null));
        assertEquals("Renamed the department Backend to Core / Bob", history("").getFirst());
        expectChange(204, "bob", place("project", apollo, "Apollo 2", "sales", null));
        assertEquals(List.of("Moved Apollo 2 from Robotics to Sales / Bob", "Renamed the project Apollo to Apollo 2 / Bob"), history("Apollo 2").subList(0, 2));
        expectChange(204, "bob", place("project", apollo, "Apollo 2", null, null));
        assertEquals("Moved Apollo 2 from Sales to the top level / Bob", history("").getFirst());
        refused(400, "bob", place("project", apollo, "Apollo 2", null, null), "Nothing would change");

        // Whatever is inside has to go somewhere else first.
        refused(409, "bob", removePlace("department", "engineering"), "Move or remove Hardware, Robotics and Software Engineering first. They are part of Engineering");
        refused(409, "bob", removePlace("department", "sales"), "Move or remove Hermes first. It is part of Sales");
        refused(409, "bob", removePlace("project", "kiwi"), "Kiwi still has documents. Move or remove them first");
        refused(409, "bob", removePlace("department", "operations"), "Operations still has documents. Move or remove them first");
        // Its members, roles and requests go with it.
        assertTrue(preview("bob", removePlace("department", robotics)).body().get("effects").toString().contains("\"lost\":[\"approve_members:Robotics\"]"));
        expectChange(204, "bob", removePlace("department", robotics));
        assertEquals(List.of("Dropped the request for Maya joining Robotics / Bob", "Took the role Manager of Robotics from Hana / Bob", "Took Hana out of Robotics / Bob", "Removed the department Robotics / Bob"), history("").subList(0, 4));
        assertEquals("[\"Hardware\"]", send("GET", simulation + "/profile", "hana", null).body().get("departments").toString());
        assertEquals(List.of(), requests("maya"));
        expectChange(204, "bob", removePlace("project", apollo));
        for (var gone : List.of(removePlace("project", apollo), removePlace("department", robotics), place("department", robotics, "Robotics", null, null),
                place("company", null, "All", null, "hana"), removePlace("company", "all"), place("project", null, "X", "missing", "hana"), place("project", null, "X", null, "missing"),
                place("project", null, "  ", null, "hana"), place("department", "software", "Software Engineering", "backend", null), place("project", "kiwi", "Kiwi", "backend", "hana")))
            expectChange(400, "bob", gone);
    }

    @Test
    void placesHaveLimits() throws Exception {
        // Engineering, Software Engineering and Backend are three levels already.
        var parent = "backend";
        for (var name : List.of("Four", "Five", "Six")) {
            expectChange(204, "bob", place("department", null, name, parent, "hana"));
            parent = placeCalled("departments", name);
        }
        refused(409, "bob", place("department", null, "Seven", parent, "hana"), "The demo allows at most 6 departments inside each other");
        refused(409, "bob", place("department", "engineering", "Engineering", "operations", null), "The demo allows at most 6 departments inside each other");
        for (int i = 3; i < 15; i++) expectChange(204, "bob", place("project", null, "Project " + i, null, "hana"));
        refused(409, "bob", place("project", null, "One more", null, "hana"), "The demo allows at most 15 projects");
    }

    /** Adding a department puts someone in charge, so it must not be a way around the approval that this takes. */
    @Test
    void addingAPlaceTakesTheRightToChooseItsHead() throws Exception {
        for (var person : List.of("sally", "omar", "maya", "hana")) for (var change : List.of(place("department", null, "New", "backend", person), place("department", "backend", "New", null, null), removePlace("department", "hardware")))
            expectChange(403, person, change);
        for (var person : List.of("maya", "sally")) expectChange(204, "bob", policy(person, """
                {"name": "PERSON edits places", "kind": "grant", "enabled": true,
                 "applies": {"type": "compare", "left": {"attribute": "request.action"}, "operator": "equal", "right": {"value": "edit_organization"}},
                 "condition": {"type": "compare", "left": {"attribute": "user.id"}, "operator": "equal", "right": {"value": "PERSON"}}}""".replace("PERSON", person)));
        expectChange(204, "maya", place("department", "hardware", "Devices", "engineering", null));
        var add = place("department", null, "Labs", "engineering", "maya");
        expectChange(403, "maya", add);
        letMayaGiveOut("manager", "lead");
        refused(409, "maya", add, "Only Sally or an administrator can choose its head");
        refused(409, "maya", place("department", null, "Labs", null, "maya"), "Only an administrator can choose its head");
        refused(409, "maya", place("project", null, "Labs", "backend", "maya"), "Only Omar or an administrator can choose its head");
        // Sally is above it, so she can.
        expectChange(204, "bob", giving("sally", "manager"));
        expectChange(204, "sally", add);
    }

    /** What Human Resources can do about Omar while everyone who could replace him is asleep. */
    @Test
    void clearingTrainingStopsAHeadAtOnce() throws Exception {
        var leaving = "{\"type\":\"remove_person\",\"person\":\"omar\"}";
        refusedWithoutHead("maya", leaving, "Backend and Kiwi would have nobody in charge. Make someone else their head");
        assertEquals("PERMIT", decision("omar", "omar", "read", "api"));
        expectChange(204, "maya", "{\"type\":\"save_person\",\"person\":\"omar\",\"name\":\"Omar\",\"departments\":[\"backend\"],\"projects\":[\"kiwi\"],\"attributes\":{\"training_completed\":null}}");
        // He is still the head and can open nothing but the public handbook.
        assertEquals(List.of("api[]", "banana-plan[]", "handbook[read]", "manual[]", "prototype[]"), documents("omar"));
        assertEquals("[]", send("GET", simulation + "/permissions", "omar", null).body().toString());
        assertEquals(Set.of(), store.load(UUID.fromString(simulation.substring(1))).withoutHead());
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
        assertEquals("PERMIT", decision("bob", "bob", "read", "forecast"));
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
        for (var action : List.of("discover", "read", "approve")) for (var document : SampleCompany.create().resources().keySet()) assertEquals("PERMIT", decision("bob", "bob", action, document));
        // Others are stopped by it, and it takes the company-wide role to get past.
        assertEquals("DENY", decision("bob", "henry", "read", "handbook"));
        var explanation = send("POST", simulation + "/decisions", "bob", "{\"employee\":\"bob\",\"action\":\"edit_policies\"}").body();
        assertEquals("PERMIT", explanation.get("decision").stringValue());
        // No rule is asked. Being an administrator is the whole reason, in both categories.
        assertEquals(List.of("REQUIREMENT Is admin PASSED", "GRANT Is admin PASSED"), explanation.get("trace").valueStream()
                .map(c -> c.get("kind").stringValue() + " " + c.get("name").stringValue() + " " + c.get("outcome").stringValue()).toList());
        // It ends with the role.
        expectChange(204, "bob", role("assign_role", "sally", "administrator", "company", null));
        assertTrue(documents("sally").contains("forecast[read, approve]"));
        expectChange(204, "bob", role("remove_role", "bob", "administrator", "company", null));
        assertEquals(List.of(), documents("bob"));
    }

    @Test
    void theReportSaysWhoIsAnAdministrator() throws Exception {
        var found = new ArrayList<String>();
        for (var p : send("GET", simulation + "/access", "bob", null).body().get("people")) if (p.get("administrator").booleanValue()) found.add(p.get("name").stringValue());
        assertEquals(List.of("Bob"), found);
    }

    /** The page groups the policies by this. */
    @Test
    void policiesSayWhatTheyAreAbout() throws Exception {
        expectChange(204, "bob", policy("everyone", BLOCK_EVERYTHING));
        var about = new java.util.TreeMap<String, List<String>>();
        for (var p : send("GET", simulation + "/administration", "bob", null).body().get("policies"))
            about.computeIfAbsent(p.get("about").stringValue(), k -> new ArrayList<>()).add(p.get("id").stringValue());
        about.values().forEach(java.util.Collections::sort);
        assertEquals(Map.of("SEE", List.of("department-discover", "manager-discover", "project-discover"),
                "USE", List.of("budget", "department-read", "everyone", "lead-approve", "manager-access", "project-read", "public-read", "restricted", "training"),
                "COMPANY", List.of("fact-recorders", "hr-attributes", "hr-people", "in-charge", "role-givers", "step-in")), about);
    }

    /** What the page shows for "Information missing". */
    @Test
    void anExplanationSaysWhatIsMissing() throws Exception {
        assertEquals(Map.of("Training completed", "[Henry has no record of “Training completed”.]"), missing("henry", "henry", "read", "hermes-plan"));
        // Sally leads Banana, but this document belongs to no project.
        assertEquals(Map.of("Project leads approve for their project", "[API Design is not part of any project, so nobody can act for one.]"),
                missing("sally", "sally", "approve", "api"));
        // Someone who inspects others reads whose record it is.
        assertEquals("[Henry has no record of “Training completed”.]", missing("bob", "henry", "read", "hermes-plan").get("Training completed"));
        // Training no longer matters once the document is public, so nothing is missing.
        assertEquals(Map.of(), missing("henry", "henry", "read", "handbook"));
    }

    private Map<String, String> missing(String viewAs, String employee, String action, String document) throws Exception {
        var found = new java.util.TreeMap<String, String>();
        for (var check : send("POST", simulation + "/decisions", viewAs, "{\"employee\":\"" + employee + "\",\"action\":\"" + action
                + "\",\"resource\":\"" + document + "\"}").body().get("trace")) {
            var texts = check.get("missing").valueStream().map(JsonNode::stringValue).toList();
            assertEquals(check.get("outcome").stringValue().startsWith("UNKNOWN"), !texts.isEmpty(), check.toString());
            if (!texts.isEmpty()) found.put(check.get("name").stringValue(), texts.toString());
        }
        return found;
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
        expectChange(403, "sally", role("assign_role", "omar", "lead", "project", "banana"));
        var delegate = """
                {"name": "Sally assigns roles", "kind": "grant", "enabled": true,
                 "applies": {"type": "compare", "left": {"attribute": "request.action"}, "operator": "equal", "right": {"value": "ACTION"}},
                 "condition": {"type": "compare", "left": {"attribute": "user.id"}, "operator": "equal", "right": {"value": "sally"}}}""";
        expectChange(204, "bob", policy("delegate", delegate.replace("ACTION", "assign_roles")));
        expectChange(204, "sally", role("assign_role", "omar", "lead", "project", "banana"));
        expectChange(409, "sally", role("assign_role", "sally", "administrator", "company", null));
        expectChange(409, "sally", role("remove_role", "bob", "administrator", "company", null));
        assertEquals("[\"approve_access\",\"approve_members\",\"approve_roles\",\"assign_roles\"]", send("GET", simulation + "/permissions", "sally", null).body().toString());
        assertEquals("[\"contributor\",\"hardware-engineer\",\"hr\",\"lead\",\"manager\",\"sales-representative\",\"software-engineer\"]",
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

    private static String giving(String person, String... roles) {
        return "{\"type\":\"set_giving\",\"employee\":\"" + person + "\",\"roles\":["
                + String.join(",", Stream.of(roles).map(id -> "\"" + id + "\"").toList()) + "]}";
    }

    private void letMayaGiveOut(String... roles) throws Exception { expectChange(204, "bob", giving("maya", roles)); }

    /** Steps 18 and 20. The right covers certain roles, and passing it on never adds one. */
    @Test
    void theRightToGiveOutRolesOnlyShrinks() throws Exception {
        expectChange(403, "maya", role("assign_role", "omar", "contributor", "project", "kiwi"));
        letMayaGiveOut("contributor", "lead");
        for (var person : List.of("maya", "omar"))
            for (var id : List.of("manager", "hr", "administrator")) expectChange(403, "maya", role("assign_role", person, id, "company", null));
        expectChange(403, "maya", role("remove_role", "omar", "manager", "department", "backend"));
        var refused = preview("maya", role("assign_role", "maya", "manager", "department", "engineering")).body();
        assertEquals("Maya may not give out or take away the role Manager", refused.get("message").stringValue());
        assertTrue(refused.get("explanation").toString().contains("\"name\":\"People give out the roles they were trusted with\",\"kind\":\"GRANT\",\"outcome\":\"FAILED\""));
        assertEquals("[\"contributor\",\"lead\"]", send("GET", simulation + "/administration", "maya", null).body().get("assignableRoles").toString());

        // The chain from Step 19. She cannot give Omar, or herself, more than she has.
        expectChange(403, "maya", giving("omar", "lead", "manager"));
        expectChange(403, "maya", giving("maya", "contributor", "lead", "manager"));
        expectChange(403, "maya", giving("omar", "administrator"));
        expectChange(204, "maya", giving("omar", "lead"));
        expectChange(400, "maya", giving("omar", "lead"));
        // Editing his other details keeps the right, and does not claim otherwise.
        expectChange(204, "maya", person("omar", "Omar", "backend", "{\"training_completed\":true}"));
        assertEquals(List.of(), history("Stopped"));
        expectChange(403, "omar", giving("hana", "lead", "contributor"));
        expectChange(204, "omar", giving("hana", "lead"));
        // Holding Lead brings no right to give anything out.
        expectChange(204, "bob", role("assign_role", "henry", "lead", "company", null));
        expectChange(403, "henry", role("assign_role", "henry", "contributor", "project", "kiwi"));
        // She cannot take away a right to a role that is not hers to give.
        expectChange(204, "bob", giving("omar", "lead", "manager"));
        expectChange(403, "maya", giving("omar", "lead"));
        expectChange(204, "maya", giving("omar", "manager"));
        expectChange(204, "maya", giving("omar", "manager", "lead"));

        // Step 20, answer 2. Bob takes it from Maya. Those she passed it to keep it until he takes it from them.
        var assign = role("assign_role", "henry", "lead", "project", "kiwi");
        var token = preview("maya", assign).body().get("token").stringValue();
        letMayaGiveOut();
        assertEquals(403, confirm("maya", assign, token).status());
        assertEquals("[\"edit_attributes\",\"edit_people\"]", send("GET", simulation + "/permissions", "maya", null).body().toString());
        expectChange(204, "omar", assign);
        expectChange(204, "bob", giving("omar"));
        expectChange(403, "omar", role("remove_role", "henry", "lead", "project", "kiwi"));

        expectChange(400, "bob", giving("maya", "administrator"));
        expectChange(400, "bob", giving("maya", "missing"));
        expectChange(400, "bob", giving("nobody", "lead"));
        var effects = preview("bob", giving("maya", "manager")).body().get("effects");
        assertEquals("[\"assign_role:Manager\"]", effects.get(0).get("gained").toString());
    }

    /** Step 20, answer 1. Nobody chooses their own replacement. */
    @Test
    void rolesAreApprovedOneLevelAbove() throws Exception {
        letMayaGiveOut("manager", "lead", "contributor");
        expectChange(204, "maya", role("assign_role", "hana", "manager", "department", "backend"));
        expectChange(204, "maya", role("assign_role", "hana", "lead", "project", "kiwi"));
        expectChange(204, "maya", role("assign_role", "hana", "contributor", "project", "banana"));
        expectChange(204, "maya", role("assign_role", "maya", "manager", "department", "engineering"));
        expectChange(204, "maya", role("assign_role", "hana", "contributor", "company", null));
        expectChange(400, "maya", role("assign_role", "hana", "contributor", "company", null));
        assertEquals(List.of("Hana as Contributor across the company []", "Hana as Contributor of Banana [\"Sally\"]", "Hana as Lead of Kiwi [\"Omar\"]",
                "Hana as Manager of Backend [\"Sally\"]", "Maya as Manager of Engineering []"), requests("maya"));
        assertEquals("[{\"role\":\"Hardware Engineer\",\"scope\":null}]", send("GET", simulation + "/profile", "hana", null).body().get("roles").toString());
        // Omar manages Backend. He is asked about Kiwi, may step in for Banana, and has no say about his own position.
        assertEquals(List.of("Hana as Lead of Kiwi [\"Omar\"]*", "Hana as Contributor of Banana [\"Sally\"]~"), requests("omar"));
        assertEquals(List.of("Hana as Contributor of Banana [\"Sally\"]*", "Hana as Manager of Backend [\"Sally\"]*", "Hana as Lead of Kiwi [\"Omar\"]~"), requests("sally"));
        for (var other : List.of("omar", "maya", "hana")) expectChange(403, other, answer("approve", "hana", "manager", "department", "backend"));
        for (var other : List.of("sally", "maya")) expectChange(403, other, answer("approve", "maya", "manager", "department", "engineering"));
        expectChange(204, "sally", answer("approve", "hana", "manager", "department", "backend"));
        assertTrue(documents("hana").contains("api[read, approve]"));

        // With the right to give it out, someone above needs nobody else. On her own level she does.
        expectChange(204, "bob", giving("sally", "manager"));
        expectChange(204, "sally", role("assign_role", "omar", "manager", "department", "hardware"));
        expectChange(204, "sally", role("assign_role", "omar", "manager", "department", "engineering"));
        assertTrue(send("GET", simulation + "/profile", "omar", null).body().get("roles").toString().contains("Hardware"));
        assertTrue(requests("sally").contains("Omar as Manager of Engineering []"));
        // Taking a role away needs nobody, so that it can be quick.
        expectChange(204, "sally", role("remove_role", "omar", "manager", "department", "hardware"));
    }

    private List<String> history(String filter) throws Exception {
        var found = new ArrayList<String>();
        for (var e : send("GET", simulation + "/history", "bob", null).body()) {
            var line = e.get("text").stringValue() + " / " + e.get("actor").stringValue()
                    + (e.get("askedBy").isNull() ? "" : " for " + e.get("askedBy").stringValue())
                    + (e.get("steppedInFor").isEmpty() ? "" : " instead of " + String.join(", ", e.get("steppedInFor").valueStream().map(JsonNode::stringValue).toList()))
                    + (e.get("inEffect").booleanValue() ? " *" : "");
            if (line.contains(filter)) found.add(line);
        }
        return found;
    }

    /** Step 20. The trail Bob follows after taking a right away from someone. */
    @Test
    void theHistoryShowsWhoGaveWhat() throws Exception {
        for (var path : List.of("/history", "/access")) for (var other : List.of("maya", "sally", "hana")) expect(403, "GET", path, other, null);
        letMayaGiveOut("lead", "contributor");
        expectChange(204, "maya", giving("omar", "lead"));
        expectChange(204, "maya", role("assign_role", "hana", "lead", "project", "kiwi"));
        expectChange(204, "maya", role("assign_role", "henry", "contributor", "project", "kiwi"));
        // Omar is away, so Sally steps in for one. That makes Hana another lead of Kiwi, and Bob answers the other instead of them.
        expectChange(204, "sally", answer("approve", "hana", "lead", "project", "kiwi"));
        expectChange(204, "bob", answer("decline", "henry", "contributor", "project", "kiwi"));
        letMayaGiveOut();
        assertEquals(List.of(
                "Stopped Maya from giving out the role Lead / Bob", "Stopped Maya from giving out the role Contributor / Bob",
                "Declined the request for Henry as Contributor of Kiwi / Bob for Maya instead of Hana, Omar",
                "Made Hana Lead of Kiwi / Sally for Maya instead of Omar *",
                "Asked for Henry as Contributor of Kiwi / Maya", "Asked for Hana as Lead of Kiwi / Maya",
                "Let Omar give out the role Lead / Maya *",
                "Let Maya give out the role Lead / Bob", "Let Maya give out the role Contributor / Bob"), history(""));

        // Undoing what she did. Giving the role again later leaves only the new entry in effect.
        expectChange(204, "bob", giving("omar"));
        expectChange(204, "bob", role("remove_role", "hana", "lead", "project", "kiwi"));
        assertEquals(List.of(), history("*"));
        expectChange(204, "bob", role("assign_role", "hana", "lead", "project", "kiwi"));
        assertEquals(List.of("Made Hana Lead of Kiwi / Bob *"), history("*"));

        // An entry survives the person it mentions. A refused or unconfirmed change leaves none.
        int size = history("").size();
        preview("bob", "{\"type\":\"remove_person\",\"person\":\"hana\"}");
        expectChange(403, "hana", move("backend", "sales"));
        assertEquals(409, confirm("bob", move("backend", "sales"), "guess").status());
        assertEquals(size, history("").size());
        expectChange(204, "bob", "{\"type\":\"remove_person\",\"person\":\"hana\"}");
        assertEquals("Removed Hana / Bob", history("").getFirst());
        assertTrue(history("").contains("Made Hana Lead of Kiwi / Bob"));
        expect(204, "POST", "/reset", null, null);
        assertEquals(List.of(), history(""));
    }

    @Test
    void everyKindOfChangeIsRecorded() throws Exception {
        expectChange(204, "bob", move("backend", "operations"));
        expectChange(204, "bob", policy("training", BLOCK_EVERYTHING));
        expectChange(204, "bob", "{\"type\":\"enable_policy\",\"policy\":\"restricted\",\"enabled\":false}");
        expectChange(204, "bob", person(null, "Zoë", "sales", "{\"training_completed\":true}"));
        expectChange(204, "bob", person("henry", "Hank", "backend", "{}"));
        expectChange(204, "maya", person("omar", "Omar", "backend", "{\"training_completed\":true}"));
        expectChange(204, "maya", answer("decline", "omar", null, "project", "hermes"));
        expectChange(204, "bob", document(null, "Notes", "public"));
        expectChange(204, "bob", document("handbook", "Employee Handbook", "internal"));
        expectChange(204, "bob", "{\"type\":\"remove_document\",\"document\":\"api\"}");
        assertEquals(List.of("Removed the document API Design / Bob",
                "Changed the document Employee Handbook: type from manual to plan, sensitivity from public to internal / Bob",
                "Added the document Notes / Bob", "Took back the request for Omar joining Hermes / Maya", "Asked for Omar joining Hermes / Maya",
                "Took Omar out of Kiwi / Maya", "Took Hank out of Sales / Bob", "Added Hank to Backend / Bob", "Renamed Henry to Hank / Bob",
                "Changed “Training completed” for Zoë from no record to yes / Bob", "Added Zoë to Hermes / Bob", "Added Zoë to Sales / Bob", "Added Zoë / Bob",
                "Turned off the policy “Restricted documents need project membership” / Bob", "Changed the policy “Training completed”, now called “Everyone needs training” / Bob",
                "Moved Backend from Software Engineering to Operations / Bob"), history(""));
    }

    /** The overview must agree with what each person sees for themselves. */
    @Test
    void theOverviewMatchesEachPersonsOwnView() throws Exception {
        var report = send("GET", simulation + "/access", "bob", null).body();
        assertEquals(9, report.get("people").size());
        for (var person : report.get("people")) {
            var found = new ArrayList<String>();
            for (int i = 0; i < report.get("documents").size(); i++) {
                var actions = new ArrayList<String>();
                for (var action : person.get("access").get(i)) actions.add(action.stringValue());
                if (actions.remove("discover")) found.add(report.get("documents").get(i).get("id").stringValue() + actions);
            }
            assertEquals(documents(person.get("id").stringValue()), found);
        }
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
        // Nobody manages anything above Sales, so only Bob can approve its manager.
        assertEquals(List.of("Omar as Manager of Sales []"), requests("maya"));
        expectChange(204, "bob", answer("approve", "omar", "manager", "department", "sales"));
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
        assertEquals("[\"discover\",\"read\",\"approve\"]", added.get(0).get("gained").toString());
        assertEquals("Maya", added.get(1).get("name").stringValue());
        assertEquals("[\"discover\",\"read\"]", added.get(1).get("gained").toString());
        // Nora manages the department that owns it.
        assertEquals("Nora", added.get(2).get("name").stringValue());
        assertEquals("[\"discover\",\"read\",\"approve\"]", added.get(2).get("gained").toString());
        assertEquals(3, added.size());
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
        expectChange(204, "bob", role("assign_role", "henry", "lead", "project", "hermes"));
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
        expectChange(400, "maya", person("henry", "Henry", "sales", "{\"salary\":null}"));
        expectChange(400, "maya", person(null, "New", "sales", "{\"salary\":1}"));
        expectChange(400, "maya", person(null, "New", "sales", "[]"));
    }

    private static String joins(String person, String departments, String projects) {
        return "{\"type\":\"save_person\",\"person\":\"" + person + "\",\"name\":\"Maya\",\"departments\":" + departments
                + ",\"projects\":" + projects + ",\"attributes\":{\"training_completed\":true}}";
    }

    /** Without a role, the request is about joining. */
    private static String answer(String type, String person, String role, String scopeType, String scope) {
        return "{\"type\":\"" + type + "\",\"employee\":\"" + person + "\"" + (role == null ? "" : ",\"role\":\"" + role + "\"")
                + ",\"scopeType\":\"" + scopeType + "\",\"scope\":\"" + scope + "\"}";
    }

    /** What each person sees waiting. A star means it is theirs to answer, and a wave that they could step in. */
    private List<String> requests(String viewAs) throws Exception {
        var found = new ArrayList<String>();
        for (var r : send("GET", simulation + "/administration", viewAs, null).body().get("requests"))
            found.add(r.get("text").stringValue() + " " + r.get("approvers")
                    + (r.get("steppingIn").booleanValue() ? "~" : r.get("canApprove").booleanValue() ? "*" : ""));
        return found;
    }

    /** Step 19. The way around the list of roles that Step 18 left open. */
    @Test
    void joiningNeedsTheNearestPersonInCharge() throws Exception {
        startWithVacancies(c -> c);
        var change = joins("maya", "[\"operations\",\"backend\"]", "[\"banana\",\"kiwi\",\"hermes\"]");
        var shown = preview("maya", change).body();
        assertEquals("[]", shown.get("effects").toString());
        // Banana has a lead. Kiwi has none, so it falls to the manager of Backend, which runs it. Nobody manages Sales.
        assertEquals("[{\"request\":\"Maya joining Backend\",\"approvers\":[\"Omar\"]},{\"request\":\"Maya joining Banana\",\"approvers\":[\"Sally\"]},"
                + "{\"request\":\"Maya joining Hermes\",\"approvers\":[]},{\"request\":\"Maya joining Kiwi\",\"approvers\":[\"Omar\"]}]", shown.get("waiting").toString());
        expectChange(204, "maya", change);
        expectChange(204, "maya", change);
        assertEquals(List.of("handbook[read]"), documents("maya"));
        assertEquals(List.of("Maya joining Backend [\"Omar\"]", "Maya joining Banana [\"Sally\"]", "Maya joining Hermes []", "Maya joining Kiwi [\"Omar\"]"), requests("maya"));
        assertEquals(List.of("Maya joining Backend [\"Omar\"]*", "Maya joining Kiwi [\"Omar\"]*", "Maya joining Banana [\"Sally\"]~"), requests("omar"));
        assertEquals(List.of("Maya joining Banana [\"Sally\"]*", "Maya joining Backend [\"Omar\"]~", "Maya joining Kiwi [\"Omar\"]~"), requests("sally"));
        assertEquals(List.of("Maya joining Hermes []*", "Maya joining Backend [\"Omar\"]~", "Maya joining Banana [\"Sally\"]~", "Maya joining Kiwi [\"Omar\"]~"), requests("bob"));
        assertEquals("{}", send("GET", simulation + "/administration", "omar", null).body().get("people").toString());

        // Neither the person who asked nor someone outside that line can answer.
        for (var other : List.of("maya", "henry", "hana")) expectChange(403, other, answer("approve", "maya", null, "department", "backend"));
        expectChange(403, "hana", answer("decline", "maya", null, "department", "backend"));
        var refused = preview("hana", answer("approve", "maya", null, "department", "backend")).body();
        assertEquals("Hana may not approve new members of Backend", refused.get("message").stringValue());
        assertTrue(refused.get("explanation").toString().contains("The nearest manager or lead approves"));

        // Approving shows the effects first, like any other change. Then she is in.
        var approve = answer("approve", "maya", null, "department", "backend");
        assertTrue(preview("omar", approve).body().get("effects").toString().contains("API Design"));
        expectChange(204, "omar", approve);
        assertTrue(documents("maya").contains("api[read]"));
        expectChange(409, "omar", approve);
        // Omar declines, Maya takes one back, and an administrator can always answer.
        expectChange(204, "omar", answer("decline", "maya", null, "project", "kiwi"));
        expectChange(204, "maya", answer("decline", "maya", null, "project", "banana"));
        expectChange(204, "bob", answer("approve", "maya", null, "project", "hermes"));
        assertEquals(List.of(), requests("bob"));
        assertEquals(List.of("api[read]", "banana-plan[]", "handbook[read]", "hermes-budget[]", "hermes-plan[read]", "manual[read]", "prototype[]"), documents("maya"));
        // Leaving needs nobody.
        expectChange(204, "maya", joins("maya", "[\"operations\"]", "[]"));
        assertEquals(List.of("handbook[read]"), documents("maya"));
        expectChange(400, "omar", answer("approve", "maya", null, "company", "backend"));
    }

    /** Step 20. Someone higher up can answer, but adding people directly still goes to the person whose answer it is. */
    @Test
    void steppingInIsPossibleAndTakesASecondStep() throws Exception {
        startWithVacancies(c -> c);
        expectChange(204, "bob", policy("sally-people", """
                {"name": "Sally edits people", "kind": "grant", "enabled": true,
                 "applies": {"type": "compare", "left": {"attribute": "request.action"}, "operator": "equal", "right": {"value": "edit_people"}},
                 "condition": {"type": "compare", "left": {"attribute": "user.id"}, "operator": "equal", "right": {"value": "sally"}}}"""));
        // Naming a fact she may not record is refused, even when its value stays the same. Otherwise a guess would tell her the value.
        var joining = joins("maya", "[\"operations\",\"backend\",\"hardware\"]", "[]");
        expectChange(403, "sally", joining);
        expectChange(403, "sally", joining.replace("true", "false"));
        expectChange(403, "sally", joining.replace("true", "null"));
        expectChange(204, "sally", joining.replace("\"training_completed\":true", ""));
        // Nobody manages Hardware, so that was hers to decide. Backend is Omar's.
        assertEquals("[\"Hardware\",\"Operations\"]", send("GET", simulation + "/profile", "maya", null).body().get("departments").toString());
        assertEquals(List.of("Maya joining Backend [\"Omar\"]*"), requests("omar"));
        expectChange(204, "sally", answer("approve", "maya", null, "department", "backend"));
        assertEquals("Added Maya to Backend / Sally instead of Omar", history("").getFirst());
        // An administrator can switch stepping in off.
        expectChange(204, "bob", "{\"type\":\"enable_policy\",\"policy\":\"step-in\",\"enabled\":false}");
        expectChange(204, "maya", person(null, "Zoë", "backend", "{}"));
        assertEquals(List.of(), requests("sally"));
    }

    @Test
    void requestsFollowTheCompany() throws Exception {
        // Nobody manages Backend.
        startWithVacancies(c -> c.removeRole("omar", new RoleAssignment("manager", ScopeType.DEPARTMENT, Optional.of("backend"))));
        expectChange(204, "maya", joins("maya", "[\"backend\"]", "[]"));
        // Leaving Operations took effect at once. Only joining waits.
        assertEquals("[]", send("GET", simulation + "/profile", "maya", null).body().get("departments").toString());
        // The nearest manager is Sally, two levels up. Without her training, only Bob is left.
        assertEquals(List.of("Maya joining Backend [\"Sally\"]*"), requests("sally"));
        expectChange(204, "maya", "{\"type\":\"save_person\",\"person\":\"sally\",\"name\":\"Sally\",\"departments\":[\"engineering\"],"
                + "\"projects\":[\"banana\",\"hermes\"],\"attributes\":{\"training_completed\":null}}");
        assertEquals(List.of("Maya joining Backend []"), requests("maya"));
        expectChange(403, "sally", answer("approve", "maya", null, "department", "backend"));
        // Bob adds her himself, which settles the request. Someone new can also wait, and removing them removes the request.
        expectChange(204, "bob", joins("maya", "[\"backend\"]", "[]"));
        assertEquals(List.of(), requests("bob"));
        expectChange(204, "maya", person(null, "Zoë", "backend", "{}"));
        assertEquals(List.of("Zoë joining Backend []*", "Zoë joining Hermes []*"), requests("bob"));
        for (var p : send("GET", simulation + "/people", null, null).body())
            if (p.get("name").stringValue().equals("Zoë")) expectChange(204, "maya", "{\"type\":\"remove_person\",\"person\":\"" + p.get("id").stringValue() + "\"}");
        assertEquals(List.of(), requests("bob"));
    }

    private static String reading(String type, String person, String document) {
        return "{\"type\":\"" + type + "\"" + (person == null ? "" : ",\"employee\":\"" + person + "\"") + ",\"document\":\"" + document + "\"}";
    }

    private JsonNode found(String viewAs, String document) throws Exception {
        for (var d : send("GET", simulation + "/documents", viewAs, null).body()) if (d.get("id").stringValue().equals(document)) return d;
        throw new AssertionError(document + " is hidden");
    }

    /** Step 25. Sally works on Hermes and does not lead it, so a required rule keeps its budget from her. */
    @Test
    void anExceptionOpensOneDocument() throws Exception {
        var ask = reading("request_access", null, "hermes-budget");
        var approve = reading("approve", "sally", "hermes-budget");
        var shown = preview("sally", ask).body();
        assertEquals("[]", shown.get("effects").toString());
        assertEquals("[\"Only project leads use budgets\"]", shown.get("bypassed").toString());
        assertEquals("[{\"request\":\"Sally reading Hermes Budget\",\"approvers\":[]}]", shown.get("waiting").toString());
        assertTrue(found("sally", "hermes-budget").get("request").isNull());
        expectChange(204, "sally", ask);
        expectChange(400, "sally", ask);
        assertEquals("DENY", decision("sally", "sally", "read", "hermes-budget"));
        assertEquals("Sally reading Hermes Budget", found("sally", "hermes-budget").get("request").get("text").stringValue());
        assertEquals(List.of("Sally reading Hermes Budget []"), requests("sally"));
        assertEquals(List.of("Sally reading Hermes Budget []*"), requests("bob"));

        // Neither she nor a colleague can answer. Omar cannot even see it, and learns nothing from trying.
        for (var type : List.of("approve", "decline")) expectChange(403, "henry", reading(type, "sally", "hermes-budget"));
        expectChange(403, "sally", approve);
        assertEquals(preview("omar", approve.replace("hermes-budget", "nonsense")).body().toString().replace("nonsense", "hermes-budget"),
                preview("omar", approve).body().toString());

        var effects = preview("bob", approve).body();
        assertEquals("[\"Only project leads use budgets\"]", effects.get("bypassed").toString());
        assertEquals(1, effects.get("effects").size());
        assertEquals("[\"read\"]", effects.get("effects").get(0).get("gained").toString());
        expectChange(204, "bob", approve);
        expectChange(409, "bob", approve);
        assertTrue(documents("sally").contains("hermes-budget[read]"));
        assertTrue(!documents("henry").contains("hermes-budget[read]"));
        expectChange(400, "sally", ask);
        var trace = send("POST", simulation + "/decisions", "sally",
                "{\"employee\":\"sally\",\"action\":\"read\",\"resource\":\"hermes-budget\",\"mode\":\"explain\"}").body().get("trace").toString();
        assertTrue(trace.contains("WAIVED") && trace.contains("Approved exception"), trace);

        // Policies can still be added. The preview names whom the rules refuse, as it would without the exception.
        var policy = preview("bob", sentence(false, "\"type\":\"EVERYONE\"", "\"read\",\"approve\"", "\"type\":\"DOCUMENT\",\"value\":\"hermes-budget\""));
        assertEquals(200, policy.status(), policy.body().toString());
        var blocked = policy.body().get("blocked").toString();
        assertTrue(blocked.contains("Only project leads use budgets") && blocked.contains("Henry"), blocked);

        // It is listed for whoever can end it and in the overview, until someone does.
        assertEquals(1, send("GET", simulation + "/administration", "bob", null).body().get("exceptions").size());
        assertEquals(0, send("GET", simulation + "/administration", "omar", null).body().get("exceptions").size());
        assertTrue(send("GET", simulation + "/access", "bob", null).body().toString().contains("Hermes Budget, past “Only project leads use budgets”"));
        var end = reading("end_exception", "sally", "hermes-budget");
        expectChange(403, "henry", end);
        expectChange(204, "bob", end);
        expectChange(409, "bob", end);
        assertEquals("DENY", decision("sally", "sally", "read", "hermes-budget"));
        assertEquals(List.of("Ended the exception that let Sally read Hermes Budget / Bob",
                "Made an exception that lets Sally read Hermes Budget, past “Only project leads use budgets” / Bob for Sally",
                "Asked for Sally reading Hermes Budget / Sally"), history(""));
    }

    /** What someone agrees to bypass is one rule with its logic, and not whatever has its name by the time they confirm. */
    @Test
    void anApprovalIsForExactlyTheRulesItNames() throws Exception {
        expectChange(204, "bob", person("henry", "Henry", "sales", "{\"training_completed\":true}"));
        expectChange(204, "bob", role("assign_role", "henry", "lead", "project", "hermes"));
        expectChange(204, "bob", allow("Henry can bypass", "henry", "bypass_rules"));
        expectChange(204, "sally", reading("request_access", null, "hermes-budget"));
        var budget = """
                {"name": "Only project leads use budgets", "kind": "requirement", "enabled": true,
                 "applies": {"type": "compare", "left": {"attribute": "resource.type"}, "operator": "equal", "right": {"value": "budget"}},
                 "condition": {"type": "compare", "left": {"attribute": "user.id"}, "operator": "OPERATOR", "right": {"value": "PERSON"}}}""";
        var first = budget.replace("OPERATOR", "equal").replace("PERSON", "henry");
        var other = budget.replace("OPERATOR", "not_equal").replace("PERSON", "sally");
        expectChange(204, "bob", policy("budget", first));
        var approve = reading("approve", "sally", "hermes-budget");
        for (var approver : List.of("bob", "henry")) {
            var shown = preview(approver, approve).body();
            assertEquals(approver.equals("henry"), shown.get("partial").booleanValue());
            assertEquals("[\"Only project leads use budgets\"]", shown.get("bypassed").toString());
            // The same policy with other logic.
            expectChange(204, "bob", policy("budget", other));
            assertEquals(shown.get("bypassed"), preview(approver, approve).body().get("bypassed"));
            assertEquals(409, confirm(approver, approve, shown).status());
            // Another policy with the same name and logic. One of them stays on, because the request would end without any.
            expectChange(204, "bob", policy("budget-2", first));
            expectChange(204, "bob", policy("budget", first.replace("true", "false")));
            assertEquals(shown.get("bypassed"), preview(approver, approve).body().get("bypassed"));
            assertEquals(409, confirm(approver, approve, shown).status());
            expectChange(204, "bob", policy("budget", first));
            expectChange(204, "bob", policy("budget-2", first.replace("true", "false")));
            assertEquals(shown.get("token"), preview(approver, approve).body().get("token"));
        }
        expectChange(204, "henry", approve);
        assertEquals("PERMIT", decision("sally", "sally", "read", "hermes-budget"));
    }

    /** The preview says who has to approve. Someone else with the same name is someone else. */
    @Test
    void aConfirmationTellsPeopleWithOneNameApart() throws Exception {
        expectChange(204, "bob", person(null, "Omar", "sales", "{\"training_completed\":true}"));
        var second = send("GET", simulation + "/people", null, null).body().valueStream()
                .filter(p -> p.get("name").stringValue().equals("Omar") && !p.get("id").stringValue().equals("omar")).findFirst().orElseThrow().get("id").stringValue();
        var join = joins("hana", "[\"hardware\"]", "[\"kiwi\"]");
        var shown = preview("maya", join).body();
        assertEquals("[\"Omar\"]", shown.get("waiting").get(0).get("approvers").toString());
        expectChange(204, "bob", role("assign_role", second, "lead", "project", "kiwi"));
        expectChange(204, "bob", role("remove_role", "omar", "lead", "project", "kiwi"));
        assertEquals(shown.get("waiting"), preview("maya", join).body().get("waiting"));
        assertEquals(409, confirm("maya", join, shown).status());
    }

    /** Being in charge is enough until a required rule stands in the way. Then it also takes the right to bypass it. */
    @Test
    void bypassingARuleTakesARightOfItsOwn() throws Exception {
        // Henry leads Hermes and could now approve its members.
        expectChange(204, "bob", person("henry", "Henry", "sales", "{\"training_completed\":true}"));
        expectChange(204, "bob", role("assign_role", "henry", "lead", "project", "hermes"));
        expectChange(204, "sally", reading("request_access", null, "hermes-budget"));
        assertEquals(List.of(), requests("henry"));
        assertEquals(List.of("Sally reading Hermes Budget []*"), requests("bob"));
        for (var type : List.of("approve", "decline")) expectChange(409, "henry", reading(type, "sally", "hermes-budget"));

        var bypass = policy("henry-bypass", """
                {"name": "Henry can bypass", "kind": "grant", "enabled": true,
                 "applies": {"type": "compare", "left": {"attribute": "request.action"}, "operator": "equal", "right": {"value": "bypass_rules"}},
                 "condition": {"type": "compare", "left": {"attribute": "user.id"}, "operator": "equal", "right": {"value": "henry"}}}""");
        var given = preview("bob", bypass).body().get("effects");
        assertEquals("[\"bypass_rules\"]", given.get(0).get("gained").toString());
        expectChange(204, "bob", bypass);
        assertEquals(List.of("Sally reading Hermes Budget [\"Henry\"]*"), requests("henry"));
        assertEquals(List.of("Sally reading Hermes Budget [\"Henry\"]~"), requests("bob"));
        expectChange(204, "henry", reading("approve", "sally", "hermes-budget"));
        assertEquals("PERMIT", decision("sally", "sally", "read", "hermes-budget"));
        // Giving up your own exception needs nobody.
        expectChange(204, "sally", reading("end_exception", "sally", "hermes-budget"));

        // Without a rule in the way, whoever is in charge is enough. Sally leads Banana.
        expectChange(204, "omar", reading("request_access", null, "banana-plan"));
        assertEquals(List.of("Omar reading Banana Plan [\"Sally\"]*"), requests("sally"));
        expectChange(204, "sally", reading("approve", "omar", "banana-plan"));
        assertTrue(documents("omar").contains("banana-plan[read]"));
        // Asking can be taken back, even after losing sight of the document.
        expectChange(204, "sally", reading("request_access", null, "prototype"));
        expectChange(204, "bob", move("backend", "operations"));
        assertTrue(!documents("sally").contains("prototype[]"));
        expectChange(204, "sally", reading("decline", "sally", "prototype"));
        assertEquals("Took back the request for Sally reading Kiwi Prototype / Sally", history("").getFirst());
        // An administrator can read everything already.
        refused(400, "bob", reading("request_access", null, "hermes-plan"), "You can already read this document");
        expectChange(400, "hana", reading("request_access", null, "forecast"));
        assertEquals(preview("hana", reading("request_access", null, "nonsense")).body().toString().replace("nonsense", "forecast"),
                preview("hana", reading("request_access", null, "forecast")).body().toString());
        expectChange(400, "bob", "{\"type\":\"approve\",\"employee\":\"sally\",\"document\":\"api\",\"scopeType\":\"project\",\"scope\":\"kiwi\"}");
    }

    /** Step 21. The right covers everyone, so whoever gives it out must be able to see it and withhold it. */
    @Test
    void recordingTrainingIsARightOfItsOwn() throws Exception {
        var trained = "{\"training_completed\":true}";
        var cleared = "{\"training_completed\":null}";
        // An edit that does not mention a record leaves it alone.
        expectChange(204, "maya", joins("maya", "[\"operations\"]", "[]").replace(trained, "{}"));
        assertEquals("true", send("GET", simulation + "/profile", "maya", null).body().get("attributes").get(0).get("value").toString());
        expectChange(204, "maya", joins("maya", "[\"operations\"]", "[]").replace(trained, cleared));
        // Her own rights need training too. Without a record she cannot restore it, so someone else has to.
        expectChange(403, "maya", joins("maya", "[\"operations\"]", "[]"));
        expectChange(204, "bob", "{\"type\":\"enable_policy\",\"policy\":\"training\",\"enabled\":false}");
        expectChange(204, "maya", joins("maya", "[\"operations\"]", "[]"));
        assertEquals("Changed “Training completed” for Maya from no record to yes / Maya", history("").getFirst());
        expectChange(204, "bob", "{\"type\":\"enable_policy\",\"policy\":\"training\",\"enabled\":true}");

        // Without it she still manages people, and cannot slip a record in with another edit or a new person.
        expectChange(204, "bob", "{\"type\":\"enable_policy\",\"policy\":\"hr-attributes\",\"enabled\":false}");
        assertEquals("[\"edit_people\"]", send("GET", simulation + "/permissions", "maya", null).body().toString());
        expectChange(403, "maya", person("henry", "Henry", "sales", trained));
        expectChange(403, "maya", person("henry", "Hank", "sales", trained));
        expectChange(403, "maya", person(null, "Zoë", "sales", trained));
        expectChange(403, "maya", joins("maya", "[\"operations\"]", "[]").replace(trained, cleared));
        expectChange(204, "maya", person("henry", "Hank", "sales", "{}"));
        expectChange(204, "maya", person(null, "Zoë", "sales", "{}"));

        // The other way around, as an automatic training system would have it.
        expectChange(204, "bob", policy("hana-records", """
                {"name": "Hana records training", "kind": "grant", "enabled": true,
                 "applies": {"type": "compare", "left": {"attribute": "request.action"}, "operator": "equal", "right": {"value": "edit_attributes"}},
                 "condition": {"type": "compare", "left": {"attribute": "user.id"}, "operator": "equal", "right": {"value": "hana"}}}"""));
        expectChange(204, "hana", person("henry", "Hank", "sales", trained));
        for (var change : List.of(person("henry", "Henry", "sales", trained), person("henry", "Hank", "backend", trained), person("henry", "Hank", "backend", "{}"),
                person(null, "Yan", "sales", trained), "{\"type\":\"remove_person\",\"person\":\"henry\"}")) expectChange(403, "hana", change);
    }

    private static String fact(String id, String label, String type, String options, String recorders) {
        return "{\"type\":\"save_fact\"" + (id == null ? "" : ",\"fact\":\"" + id + "\"") + ",\"label\":\"" + label + "\",\"valueType\":\"" + type
                + "\",\"options\":" + options + ",\"recorders\":" + recorders + "}";
    }

    private String factId(String label) throws Exception {
        for (var e : send("GET", simulation + "/administration", "bob", null).body().get("attributes").properties())
            if (e.getValue().get("label").stringValue().equals(label)) return e.getKey();
        throw new AssertionError("No fact " + label);
    }

    /** Step 26. A new fact belongs to administrators and whoever they choose, and not to everyone who records training. */
    @Test
    void eachFactHasItsOwnRecorders() throws Exception {
        var levels = "[\"Public Trust\",\"Secret\",\"Top Secret\"]";
        var add = fact(null, "Security clearance", "ENUMERATION", levels, "[\"hana\"]");
        for (var other : List.of("maya", "sally", "hana")) expectChange(403, other, add);
        var gained = preview("bob", add).body().get("effects");
        assertEquals("[\"record_fact:Security clearance\"]", gained.get(0).get("gained").toString());
        assertEquals(List.of("Bob", "Hana"), List.of(gained.get(0).get("name").stringValue(), gained.get(1).get("name").stringValue()));
        expectChange(204, "bob", add);
        var id = factId("Security clearance");
        var secret = "{\"" + id + "\":\"Secret\"}";

        // Maya records training. She can neither record this nor see it, and what she saves leaves it alone.
        var refused = preview("maya", person("henry", "Henry", "sales", secret));
        assertEquals(403, refused.status());
        assertEquals("Maya may not record “Security clearance”", refused.body().get("message").stringValue());
        expectChange(403, "maya", person("maya", "Maya", "operations", secret));
        expectChange(403, "maya", person(null, "Zoë", "sales", secret));
        expectChange(204, "hana", person("henry", "Henry", "sales", secret));
        assertTrue(!send("GET", simulation + "/administration", "maya", null).body().toString().contains("ecre"));
        expectChange(204, "maya", person("henry", "Hank", "sales", "{\"training_completed\":true}"));
        assertTrue(send("GET", simulation + "/profile", "henry", null).body().get("attributes").toString().contains("\"Secret\""));
        expectChange(403, "maya", person("henry", "Hank", "sales", "{\"" + id + "\":null}"));
        // Hana records this for anyone, herself included, and no training and no names.
        assertEquals("[\"edit_attributes\"]", send("GET", simulation + "/permissions", "hana", null).body().toString());
        expectChange(403, "hana", person("henry", "Hank", "sales", "{\"training_completed\":false}"));
        expectChange(403, "hana", person("henry", "Henry", "sales", secret));
        expectChange(400, "hana", person("henry", "Hank", "sales", "{\"" + id + "\":\"Cosmic\"}"));

        // A policy can use it at once. Nobody has a record yet, so it refuses Omar until Hana makes one.
        var only = sentence(true, "\"type\":\"ATTRIBUTE\",\"id\":\"" + id + "\",\"values\":[\"Top Secret\",\"Secret\"]", "\"read\"", "\"type\":\"SENSITIVITY\",\"value\":\"restricted\"");
        var shown = preview("bob", only).body();
        assertEquals("Only people whose “Security clearance” is Secret or Top Secret can read restricted documents", shown.get("policy").get("name").stringValue());
        assertEquals("the person’s “Security clearance” is one of Secret, Top Secret", shown.get("policy").get("condition").stringValue());
        assertEquals("PERMIT", decision("omar", "omar", "read", "prototype"));
        expectChange(204, "bob", only);
        assertEquals("DENY", decision("omar", "omar", "read", "prototype"));
        var omar = "{\"type\":\"save_person\",\"person\":\"omar\",\"name\":\"Omar\",\"departments\":[\"backend\"],\"projects\":[\"kiwi\"],\"attributes\":" + secret + "}";
        expectChange(204, "hana", omar);
        assertEquals("PERMIT", decision("omar", "omar", "read", "prototype"));

        // The choices someone or some policy still uses cannot disappear. Others can, and the name is free to change.
        expectChange(409, "bob", fact(id, "Clearance", "ENUMERATION", "[\"Public Trust\"]", "[]"));
        expectChange(409, "bob", fact(id, "Clearance", "ENUMERATION", "[\"Secret\"]", "[]"));
        expectChange(400, "bob", fact(id, "Clearance", "BOOLEAN", "[]", "[]"));
        var changed = preview("bob", fact(id, "Clearance", "ENUMERATION", "[\"Secret\",\"Top Secret\"]", "[]")).body().get("effects");
        assertEquals(1, changed.size());
        assertEquals("[\"record_fact:Clearance\"]", changed.get(0).get("lost").toString());
        expectChange(204, "bob", fact(id, "Clearance", "ENUMERATION", "[\"Secret\",\"Top Secret\"]", "[]"));
        expectChange(403, "hana", omar.replace("Secret", "Top Secret"));
        assertEquals(List.of("Stopped Hana from recording “Clearance” / Bob", "Changed the choices for “Clearance” from “Public Trust”, “Secret”, “Top Secret” to “Secret”, “Top Secret” / Bob",
                "Renamed the fact “Security clearance” to “Clearance” / Bob"), history("learance").subList(0, 3).stream()
                .sorted((a, b) -> Boolean.compare(b.startsWith("Stopped"), a.startsWith("Stopped"))).toList());

        // An active policy keeps the fact. Once it is off, both go together, and nobody's access changes.
        var remove = "{\"type\":\"remove_fact\",\"fact\":\"" + id + "\"}";
        assertTrue(preview("bob", remove).body().get("message").stringValue().contains("Turn off “Only people whose “Clearance”"));
        String policy = null;
        for (var p : send("GET", simulation + "/administration", "bob", null).body().get("policies"))
            if (p.get("text").get("name").stringValue().contains("“Clearance”")) policy = p.get("id").stringValue();
        expectChange(204, "bob", "{\"type\":\"enable_policy\",\"policy\":\"" + policy + "\",\"enabled\":false}");
        // Defining facts is not enough to remove a policy along with one.
        expectChange(204, "bob", policy("sally-facts", """
                {"name": "Sally defines facts", "kind": "grant", "enabled": true,
                 "applies": {"type": "compare", "left": {"attribute": "request.action"}, "operator": "equal", "right": {"value": "define_facts"}},
                 "condition": {"type": "compare", "left": {"attribute": "user.id"}, "operator": "equal", "right": {"value": "sally"}}}"""));
        expectChange(403, "sally", remove);
        var removal = preview("bob", remove).body();
        assertEquals("{\"records\":2,\"policies\":[\"Only people whose “Clearance” is Secret or Top Secret can read restricted documents\"]}", removal.get("removal").toString());
        assertEquals("[{\"employee\":\"bob\",\"name\":\"Bob\",\"document\":null,\"documentName\":null,\"gained\":[],\"lost\":[\"record_fact:Clearance\"]}]", removal.get("effects").toString());
        expectChange(204, "bob", remove);
        expectChange(400, "bob", remove);
        assertTrue(!send("GET", simulation + "/profile", "omar", null).body().toString().contains("learance"));
        assertEquals("Removed the fact “Clearance” and 2 records of it / Bob", history("Removed the fact").getFirst());
        assertEquals(1, history("Removed the policy").size());
        expectChange(204, "sally", fact(null, "Badge", "NUMBER", "[]", "[]"));
        expectChange(403, "sally", person("henry", "Hank", "sales", "{\"" + factId("Badge") + "\":4}"));
    }

    @Test
    void factsAreChecked() throws Exception {
        for (var wrong : List.of(fact(null, " ", "BOOLEAN", "[]", "[]"), fact(null, "training COMPLETED", "BOOLEAN", "[]", "[]"), fact(null, "A", "ENUMERATION", "[]", "[]"),
                fact(null, "A", "ENUMERATION", "[\"x\",\" x\"]", "[]"), fact(null, "A", "ENUMERATION", "[\"\"]", "[]"), fact(null, "A", "BOOLEAN", "[\"x\"]", "[]"),
                fact(null, "A", "STRING", "[]", "[]"), fact(null, "A", "LIST", "[]", "[]"), fact(null, "A", "DATE", "[]", "[\"nobody\"]"), fact("nope", "A", "DATE", "[]", "[]"),
                fact(null, "A", "DATE", "[null]", "[]"), "{\"type\":\"remove_fact\",\"fact\":\"nope\"}", "{\"type\":\"remove_fact\"}")) expectChange(400, "bob", wrong);
        expectChange(204, "bob", fact(null, "Level", "NUMBER", "[]", "[]"));
        expectChange(204, "bob", fact(null, "Expires", "DATE", "[]", "[]"));
        var level = factId("Level");
        var expires = factId("Expires");
        for (var value : List.of("\"3\"", "true", "1e999999", "1234567890123456", "123456789012.3456", "0.0000001")) expectChange(400, "bob", person("henry", "Henry", "sales", "{\"" + level + "\":" + value + "}"));
        for (var value : List.of("\"2027-02-30\"", "2027")) expectChange(400, "bob", person("henry", "Henry", "sales", "{\"" + expires + "\":" + value + "}"));
        expectChange(204, "bob", person("henry", "Henry", "sales", "{\"" + level + "\":3.5,\"" + expires + "\":\"2027-01-31\"}"));
        assertEquals("[\"2027-01-31\",3.5,null]", "[" + String.join(",", java.util.stream.StreamSupport.stream(send("GET", simulation + "/profile", "henry", null).body()
                .get("attributes").spliterator(), false).map(a -> a.get("value").toString()).sorted().toList()) + "]");
        for (var values : List.of("[]", "[\"x\"]", "[\"1\",\"2\"]", "[\"1e99\"]"))
            expectChange(400, "bob", sentence(false, "\"type\":\"ATTRIBUTE\",\"id\":\"" + level + "\",\"values\":" + values, "\"read\"", "\"type\":\"ALL\""));
        for (int i = 0; i < 17; i++) expectChange(204, "bob", fact(null, "Extra " + i, "BOOLEAN", "[]", "[]"));
        expectChange(409, "bob", fact(null, "One more", "BOOLEAN", "[]", "[]"));
    }

    private static String sentence(boolean only, String who, String actions, String documents) {
        return "{\"type\":\"write_policy\",\"only\":" + only + ",\"who\":{" + who + "},\"actions\":[" + actions + "],\"documents\":{" + documents + "}}";
    }

    /** Step 22. The confirmation shows the words and the logic, and nothing applies before it. */
    @Test
    void policiesAreWrittenAsSentences() throws Exception {
        var omarReads = sentence(false, "\"type\":\"PROJECT\",\"id\":\"kiwi\"", "\"read\"", "\"type\":\"DOCUMENT\",\"value\":\"forecast\"");
        // Without the right to edit policies. She cannot see the forecast either, and is told only that.
        expectChange(403, "sally", omarReads.replace("forecast", "handbook"));
        expectChange(400, "sally", omarReads);
        var shown = preview("bob", omarReads).body();
        assertEquals("Members of Kiwi can read the document Sales Forecast", shown.get("policy").get("name").stringValue());
        assertEquals("GRANT", shown.get("policy").get("kind").stringValue());
        assertEquals("the action is read\nAND the document is Sales Forecast", shown.get("policy").get("applies").stringValue());
        assertEquals("the person’s projects include Kiwi", shown.get("policy").get("condition").stringValue());
        assertEquals(1, shown.get("effects").size());
        assertEquals("[\"discover\",\"read\"]", shown.get("effects").get(0).get("gained").toString());
        assertEquals("DENY", decision("bob", "omar", "read", "forecast"));
        assertEquals(204, confirm("bob", omarReads, shown).status());
        assertEquals("PERMIT", decision("bob", "omar", "read", "forecast"));
        assertEquals(List.of("Added the policy “Members of Kiwi can read the document Sales Forecast” / Bob"), history("Added the policy"));
        var again = preview("bob", omarReads);
        assertEquals(400, again.status());
        assertTrue(again.body().toString().contains("already exists as “Members of Kiwi"), again.body()::toString);

        // A limit takes away. It cannot give Hana anything, although she has the training.
        var limit = sentence(true, "\"type\":\"DEPARTMENT\",\"id\":\"sales\"", "\"discover\"", "\"type\":\"DOCUMENT\",\"value\":\"forecast\"");
        assertEquals("REQUIREMENT", preview("bob", limit).body().get("policy").get("kind").stringValue());
        expectChange(204, "bob", limit);
        assertTrue(!documents("omar").toString().contains("forecast"), "hidden again");

        // Turning a policy on or off shows its logic too. Other changes have none.
        var policies = send("GET", simulation + "/administration", "bob", null).body().get("policies");
        var last = policies.get(policies.size() - 1);
        assertEquals("Only members of Sales, or of a department below it, can see, read or approve the document Sales Forecast", last.get("text").get("name").stringValue());
        var off = "{\"type\":\"enable_policy\",\"policy\":\"" + last.get("id").stringValue() + "\",\"enabled\":false}";
        assertEquals(last.get("text"), preview("bob", off).body().get("policy"));
        expectChange(204, "bob", off);
        assertEquals("PERMIT", decision("bob", "omar", "read", "forecast"));
        assertTrue(preview("bob", move("backend", "sales")).body().get("policy").isNull());

        expectChange(400, "bob", omarReads.replace("kiwi", "kiwis"));
        expectChange(400, "bob", omarReads.replace("[\"read\"]", "[]"));
        expectChange(400, "bob", omarReads.replace("\"PROJECT\"", "\"PROJECTS\""));
        expectChange(400, "bob", omarReads.replace(",\"id\":\"kiwi\"", ""));
        expectChange(400, "bob", "{\"type\":\"write_policy\"}");
    }

    /** The prediction from Step 22. Hana is trained and fits the policy, and she still cannot read the document. */
    @Test
    void aPolicyWithoutEffectSaysWhatStopsIt() throws Exception {
        var everyone = sentence(false, "\"type\":\"EVERYONE\"", "\"read\"", "\"type\":\"SENSITIVITY\",\"value\":\"restricted\"");
        var shown = preview("bob", everyone).body();
        assertEquals("[]", shown.get("effects").toString());
        assertEquals("[{\"policy\":\"Restricted documents need project membership\",\"people\":[\"Hana\",\"Henry\",\"Maya\",\"Nora\",\"Priya\",\"Sally\",\"Victor\"]},"
                + "{\"policy\":\"Training completed\",\"people\":[\"Henry\"]}]", shown.get("blocked").toString());
        expectChange(204, "bob", everyone);
        assertEquals("DENY", decision("bob", "hana", "read", "prototype"));

        // Nobody is blocked when the policy reaches only people who meet every rule, and a limit blocks nobody by itself.
        assertEquals("[]", preview("bob", everyone.replace("\"EVERYONE\"", "\"PROJECT\",\"id\":\"kiwi\"")).body().get("blocked").toString());
        assertEquals("[]", preview("bob", sentence(true, "\"type\":\"PROJECT\",\"id\":\"kiwi\"", "\"read\"", "\"type\":\"ALL\"")).body().get("blocked").toString());

        // The reason would tell Maya who lacks training or membership, which she may not inspect.
        expectChange(204, "bob", policy("policies", """
                {"name": "HR edits policies", "kind": "grant", "enabled": true,
                 "applies": {"type": "compare", "left": {"attribute": "request.action"}, "operator": "equal", "right": {"value": "edit_policies"}},
                 "condition": {"type": "compare", "left": {"attribute": "user.id"}, "operator": "equal", "right": {"value": "maya"}}}"""));
        assertEquals("[]", preview("maya", everyone.replace("\"read\"", "\"approve\"")).body().get("blocked").toString());
    }

    @Test
    void theChartShowsTheCompanyAndNamesNoDocument() throws Exception {
        var chart = send("GET", simulation + "/chart", null, null).body();
        assertEquals("software", chart.get("departments").get("backend").get("parent").stringValue());
        assertEquals("backend", chart.get("projects").get("kiwi").get("department").stringValue());
        assertEquals("{\"id\":\"omar\",\"name\":\"Omar\",\"departments\":[\"backend\"],\"projects\":[\"kiwi\"],"
                + "\"roles\":[{\"name\":\"Manager\",\"type\":\"DEPARTMENT\",\"scope\":\"backend\",\"head\":true},"
                + "{\"name\":\"Lead\",\"type\":\"PROJECT\",\"scope\":\"kiwi\",\"head\":true}]}", chart.get("people").get(5).toString());
        assertEquals("8 17", chart.get("documents") + " " + chart.get("policies"));
        for (var hidden : List.of("Forecast", "Budget", "raining")) assertTrue(!chart.toString().contains(hidden), hidden);
    }

    /** Someone trusted with policies, and not with inspecting access, learns no name of a hidden document from them. */
    @Test
    void policiesDoNotGiveAwayHiddenDocuments() throws Exception {
        var hidden = sentence(false, "\"type\":\"PROJECT\",\"id\":\"kiwi\"", "\"read\"", "\"type\":\"DOCUMENT\",\"value\":\"forecast\"");
        expectChange(204, "bob", hidden);
        expectChange(204, "bob", policy("policies", """
                {"name": "HR edits policies", "kind": "grant", "enabled": true,
                 "applies": {"type": "compare", "left": {"attribute": "request.action"}, "operator": "equal", "right": {"value": "edit_policies"}},
                 "condition": {"type": "compare", "left": {"attribute": "user.id"}, "operator": "equal", "right": {"value": "maya"}}}"""));
        var maya = send("GET", simulation + "/administration", "maya", null).body();
        assertEquals("{\"handbook\":\"Employee Handbook\"}", maya.get("documentNames").toString());
        assertTrue(!maya.toString().contains("Forecast"), "in the list");
        assertTrue(maya.toString().contains("hidden from you or does not exist"));
        var refused = preview("maya", hidden.replace("kiwi", "banana"));
        assertEquals(400, refused.status());
        assertEquals(preview("maya", hidden.replace("forecast", "nonsense")).body().toString().replace("nonsense", "forecast"), refused.body().toString());
        // Writing the logic directly is no way around it either.
        var direct = policy("guess", """
                {"name": "Guess", "kind": "grant", "enabled": true,
                 "applies": {"type": "compare", "left": {"attribute": "resource.id"}, "operator": "equal", "right": {"value": "forecast"}},
                 "condition": {"type": "has_items", "list": {"value": [true]}}}""");
        assertEquals(preview("maya", direct.replace("forecast", "nonsense")).body().get("policy"), preview("maya", direct).body().get("policy"));
        expectChange(204, "maya", hidden.replace("forecast", "handbook"));

        // Replacing it with one that would let her see everything does not tell her what it was about.
        String id = null;
        for (var p : send("GET", simulation + "/administration", "bob", null).body().get("policies"))
            if (p.get("text").get("name").stringValue().contains("Forecast")) id = p.get("id").stringValue();
        for (var action : List.of("inspect_access", "discover")) {
            var shown = preview("maya", allow("Peek", "maya", action).replace("maya-" + action, id));
            assertEquals(200, shown.status(), shown.body()::toString);
            assertEquals("[\"Changed the policy “A policy about a document that is hidden from you or does not exist”, now called “Peek”\"]", shown.body().get("edits").toString());
            assertTrue(!shown.body().toString().toLowerCase().contains("forecast"), shown.body()::toString);
        }
        // She is told when a document that she can see is swapped in such a policy, and not when a hidden one is.
        for (int i = 0; i < 2; i++) expectChange(204, "bob", document(null, "Notes", "public"));
        var notes = send("GET", simulation + "/administration", "maya", null).body().get("documentNames").properties().stream()
                .filter(e -> e.getValue().stringValue().equals("Notes")).map(Map.Entry::getKey).toList();
        var both = """
                {"name": "Both", "kind": "grant", "enabled": false,
                 "applies": {"type": "compare", "left": {"attribute": "resource.id"}, "operator": "in", "right": {"value": ["HIDDEN", "SEEN"]}},
                 "condition": {"type": "has_items", "list": {"value": [true]}}}""";
        expectChange(204, "bob", policy("both", both.replace("HIDDEN", "forecast").replace("SEEN", notes.get(0))));
        var replaces = allow("Peek", "nobody", "discover").replace("nobody-discover", "both");
        var token = preview("maya", replaces).body().get("token");
        for (var other : List.of("hermes-plan", "nonsense")) {
            expectChange(204, "bob", policy("both", both.replace("HIDDEN", other).replace("SEEN", notes.get(0))));
            assertEquals(token, preview("maya", replaces).body().get("token"), other);
        }
        expectChange(204, "bob", policy("both", both.replace("HIDDEN", "forecast").replace("SEEN", notes.get(1))));
        assertEquals(409, confirm("maya", replaces, token.stringValue()).status());

        // A written list hides its documents too.
        var list = """
                {"name": "About the Sales Forecast", "kind": "grant", "enabled": false,
                 "applies": {"type": "TYPE", "list": {"value": ["forecast"]}, "condition": {"type": "compare", "left": LEFT, "operator": "equal", "right": RIGHT}},
                 "condition": {"type": "has_items", "list": {"value": [true]}}}""";
        for (var type : List.of("any_item", "every_item")) for (var sides : List.of(List.of("{\"item\": true}", "{\"attribute\": \"resource.id\"}"), List.of("{\"attribute\": \"resource.id\"}", "{\"item\": true}")))
            expectChange(204, "bob", policy("list", list.replace("TYPE", type).replace("LEFT", sides.get(0)).replace("RIGHT", sides.get(1))).replace("\"list\",\"name\"", "\"list-" + type + sides.get(0).length() + "\",\"name\""));
        // Also when the same list is compared with something else first.
        expectChange(204, "bob", policy("list-both", list.replace("TYPE", "any_item").replace("\"condition\": {\"type\": \"compare\", \"left\": LEFT, \"operator\": \"equal\", \"right\": RIGHT}",
                "\"condition\": {\"type\": \"or\", \"conditions\": [{\"type\": \"compare\", \"left\": {\"item\": true}, \"operator\": \"equal\", \"right\": {\"attribute\": \"user.id\"}},"
                        + " {\"type\": \"compare\", \"left\": {\"item\": true}, \"operator\": \"equal\", \"right\": {\"attribute\": \"resource.id\"}}]}")));
        for (var p : send("GET", simulation + "/administration", "maya", null).body().get("policies")) if (p.get("id").stringValue().startsWith("list"))
            assertTrue(!p.get("text").toString().toLowerCase().contains("forecast"), p::toString);
    }

    /** With limited rights, the words are not enough to recognize the policy again. Two that differ can read the same. */
    @Test
    void aPartialConfirmationIsForExactlyThatLogic() throws Exception {
        expectChange(204, "bob", policy("policies", """
                {"name": "HR edits policies", "kind": "grant", "enabled": true,
                 "applies": {"type": "compare", "left": {"attribute": "request.action"}, "operator": "equal", "right": {"value": "edit_policies"}},
                 "condition": {"type": "compare", "left": {"attribute": "user.id"}, "operator": "equal", "right": {"value": "maya"}}}"""));
        var yes = "{\"type\": \"compare\", \"left\": {\"value\": true}, \"operator\": \"in\", \"right\": {\"value\": [true]}}";
        var nobody = "{\"type\": \"not\", \"condition\": " + yes + "}";
        var inspect = """
                {"name": "Inspect", "kind": "grant", "enabled": false,
                 "applies": {"type": "compare", "left": {"attribute": "request.action"}, "operator": "equal", "right": {"value": "inspect_access"}},
                 "condition": CONDITION}""";
        var on = "{\"type\":\"enable_policy\",\"policy\":\"inspect\",\"enabled\":true}";
        expectChange(204, "bob", policy("inspect", inspect.replace("CONDITION", nobody)));
        var shown = preview("maya", on).body();
        assertTrue(shown.get("partial").booleanValue());
        // For everybody, and then for nobody in other words that mean the same.
        for (var other : List.of(yes, nobody.replace("\"in\", \"right\": {\"value\": [true]}", "\"equal\", \"right\": {\"value\": true}"))) {
            expectChange(204, "bob", policy("inspect", inspect.replace("CONDITION", other)));
            assertEquals(409, confirm("maya", on, shown).status(), other);
        }
        expectChange(204, "bob", policy("inspect", inspect.replace("CONDITION", nobody)));
        assertEquals(204, confirm("maya", on, shown).status());
        assertEquals(403, send("GET", simulation + "/access", "sally", null).status());
    }

    /** Step 29. The visitor edits the company from outside, so nobody's limits apply and nothing waits for approval. */
    @Test
    void theVisitorCanChangeEverything() throws Exception {
        assertEquals(Company.ADMINISTRATIVE_ACTIONS.size(), send("GET", simulation + "/permissions", "visitor", null).body().size());
        var administration = send("GET", simulation + "/administration", "visitor", null).body();
        assertEquals(8, administration.get("documents").size());
        assertEquals(8, administration.get("assignableRoles").size());
        for (var part : List.of("attributes", "policies", "documentNames")) assertTrue(!administration.get(part).isNull(), part);
        for (var path : List.of("/access", "/history", "/map/sally")) expect(200, "GET", path, "visitor", null);

        // Omar answers for Kiwi, so Maya would have to ask him.
        var join = joins("hana", "[\"hardware\"]", "[\"kiwi\"]");
        assertEquals(1, preview("maya", join).body().get("waiting").size());
        assertEquals("[]", preview("visitor", join).body().get("waiting").toString());
        expectChange(204, "visitor", join);
        assertTrue(documents("hana").toString().contains("prototype[read"));
        expectChange(204, "visitor", role("assign_role", "henry", "administrator", "company", null));
        expectChange(204, "visitor", move("backend", "operations"));
        expectChange(204, "visitor", document("forecast", "Forecast", "public"));
        assertEquals("PERMIT", decision("visitor", "hana", "read", "forecast"));
        assertTrue(history("").stream().allMatch(line -> line.contains(" / You")), history("")::toString);

        // Answering a request that is normally Omar's replaces nobody.
        expectChange(204, "maya", joins("henry", "[\"sales\"]", "[\"hermes\",\"kiwi\"]"));
        assertEquals(List.of("Maya joining Kiwi [\"Omar\"]*"), requests("visitor"));
        expectChange(204, "visitor", answer("approve", "henry", null, "project", "kiwi"));
        assertTrue(history("Kiwi").getFirst().endsWith(" / You for Maya"), history("Kiwi")::toString);
        expectChange(204, "sally", reading("request_access", null, "hermes-budget"));
        assertEquals(List.of("Sally reading Hermes Budget []*"), requests("visitor"));
        expectChange(204, "visitor", reading("approve", "sally", "hermes-budget"));
        assertEquals("PERMIT", decision("sally", "sally", "read", "hermes-budget"));
    }

    /** One request instead of five must not show anyone more, or anything different. */
    @Test
    void aPageOpensWithTheSameAsItsParts() throws Exception {
        for (var person : List.of("bob", "sally", "maya", "omar", "henry", "hana", "visitor")) {
            var page = send("GET", simulation + "/workspace", person, null).body();
            boolean visitor = person.equals("visitor");
            for (var part : List.of("people", "permissions")) assertEquals(send("GET", simulation + "/" + part, person, null).body(), page.get(part), person + " " + part);
            if (visitor) assertEquals("null []", page.get("profile") + " " + page.get("documents"));
            else for (var part : List.of("profile", "documents")) assertEquals(send("GET", simulation + "/" + part, person, null).body(), page.get(part), person + " " + part);
            if (page.get("permissions").isEmpty()) assertTrue(page.get("company").isNull(), person);
            else assertEquals(send("GET", simulation + "/administration", person, null).body(), page.get("company"), person);
        }
        var nobody = send("GET", simulation + "/workspace", "nobody", null).body();
        assertEquals("null [] [] null", nobody.get("profile") + " " + nobody.get("permissions") + " " + nobody.get("documents") + " " + nobody.get("company"));
        assertEquals(404, send("GET", "/" + UUID.randomUUID() + "/workspace", "bob", null).status());
    }

    /** The visitor does not work there, and the company still has to make sense afterwards. */
    @Test
    void theVisitorIsNotAnEmployee() throws Exception {
        for (var path : List.of("/profile", "/documents", "/map/visitor")) expect(400, "GET", path, "visitor", null);
        assertEquals("400", decision("visitor", "visitor", "read", "handbook"));
        assertEquals("400", decision("visitor", "visitor", "discover", "nonsense"));
        expectChange(400, "visitor", reading("request_access", null, "handbook"));
        expectChange(409, "visitor", role("remove_role", "bob", "administrator", "company", null));
        expectChange(400, "visitor", move("backend", "backend"));
        expectChange(400, "visitor", role("assign_role", "nobody", "lead", "project", "kiwi"));
        assertTrue(!send("GET", simulation + "/people", null, null).body().toString().toLowerCase().contains("visitor"));
        expect(403, "GET", "/map/visitor", "sally", null);
    }

    /** Step 27. An explanation lists the policies that do not apply, and a policy's name can contain a hidden document's. */
    @Test
    void explanationsDoNotNameHiddenDocuments() throws Exception {
        expectChange(204, "bob", sentence(false, "\"type\":\"PROJECT\",\"id\":\"kiwi\"", "\"read\"", "\"type\":\"DOCUMENT\",\"value\":\"forecast\""));
        var question = "{\"employee\":\"hana\",\"action\":\"read\",\"resource\":\"handbook\"}";
        assertTrue(!send("POST", simulation + "/decisions", "hana", question).body().toString().contains("Forecast"), "own decision");
        assertTrue(!send("POST", simulation + "/decisions", "hana", "{\"employee\":\"hana\",\"action\":\"edit_people\"}").body().toString().contains("Forecast"), "own right");
        assertTrue(!send("GET", simulation + "/access", "hana", null).body().toString().contains("Forecast"), "refusal");
        assertTrue(!preview("hana", person("henry", "Henry", "sales", "{}")).body().toString().contains("Forecast"), "refused change");
        // Someone who can see it, and someone who may inspect access, still get the whole explanation.
        assertTrue(send("POST", simulation + "/decisions", "omar", question.replace("hana", "omar")).body().toString().contains("Forecast"));
        assertTrue(send("POST", simulation + "/decisions", "bob", question).body().toString().contains("Forecast"));
    }

    /** Step 27. The map answers like the documents screen, and shows nothing that the person cannot see there. */
    @Test
    void theMapShowsOnlyWhatThePersonMaySee() throws Exception {
        for (var person : List.of("bob", "sally", "omar", "hana", "henry", "maya")) {
            var own = send("GET", simulation + "/map/" + person, person, null).body();
            var documents = send("GET", simulation + "/documents", person, null).body();
            assertEquals(documents.size(), own.get("documents").size());
            for (int i = 0; i < documents.size(); i++) for (var field : List.of("id", "name", "access"))
                assertEquals(documents.get(i).get(field), own.get("documents").get(i).get(field));
            assertEquals(!person.equals("bob"), own.get("hidden").isNull());
            // Being inspected changes nothing except for the number of hidden documents.
            var inspected = send("GET", simulation + "/map/" + person, "bob", null).body();
            assertEquals(own.get("documents"), inspected.get("documents"));
            assertEquals(8 - documents.size(), inspected.get("hidden").intValue());
            if (!person.equals("hana")) expect(403, "GET", "/map/" + person, "hana", null);
        }
        expect(403, "GET", "/map/nobody", "sally", null);
        expect(400, "GET", "/map/nobody", "bob", null);
        expect(400, "GET", "/map/nobody", "nobody", null);

        // One policy about a document she sees and one she does not. She learns about the line and not the name.
        expectChange(204, "bob", policy("both", """
                {"name": "Handbook and Sales Forecast", "kind": "grant", "enabled": true,
                 "applies": {"type": "compare", "left": {"attribute": "resource.id"}, "operator": "in", "right": {"value": ["handbook", "forecast"]}},
                 "condition": {"type": "compare", "left": {"attribute": "user.id"}, "operator": "equal", "right": {"value": "maya"}}}"""));
        expectChange(204, "bob", policy("both-required", """
                {"name": "Banana Plan needs Sales Forecast", "kind": "requirement", "enabled": true,
                 "applies": {"type": "compare", "left": {"attribute": "resource.id"}, "operator": "in", "right": {"value": ["banana-plan", "forecast"]}},
                 "condition": {"type": "compare", "left": {"attribute": "request.action"}, "operator": "equal", "right": {"value": "discover"}}}"""));
        for (var person : List.of("sally", "maya")) {
            var map = send("GET", simulation + "/map/" + person, person, null).body().toString();
            if (person.equals("sally")) {
                assertTrue(!map.contains("Forecast") && map.contains("hidden from you"), map);
                var asked = preview("sally", reading("request_access", null, "banana-plan")).body().toString();
                assertTrue(!asked.contains("Forecast") && asked.contains("hidden from you"), asked);
                expectChange(204, "sally", reading("request_access", null, "banana-plan"));
                assertTrue(!send("GET", simulation + "/documents", "sally", null).body().toString().contains("Forecast"));
                assertTrue(!send("GET", simulation + "/administration", "sally", null).body().toString().contains("Forecast"));
            } else assertTrue(map.contains("Handbook and Sales Forecast"), map);
            assertTrue(send("GET", simulation + "/map/" + person, "bob", null).body().toString().contains("Sales Forecast"));
        }
    }

    @Test
    void previewShowsTheEffectsAndSavesNothing() throws Exception {
        var shown = preview("bob", move("backend", "operations")).body();
        var effects = new ArrayList<String>();
        for (var e : shown.get("effects")) effects.add(e.get("name").stringValue() + " " + e.get("documentName") + " +" + e.get("gained") + " -" + e.get("lost"));
        assertEquals(List.of(
                // Nora manages Operations, so everything below it becomes hers.
                "Nora null +[\"approve_members:Backend\",\"approve_members:Banana\",\"approve_members:Kiwi\"] -[]",
                "Nora \"API Design\" +[\"discover\",\"read\",\"approve\"] -[]",
                "Nora \"Banana Plan\" +[\"discover\"] -[]",
                "Nora \"Kiwi Prototype\" +[\"discover\"] -[]",
                "Omar \"Engineering Manual\" +[] -[\"discover\",\"read\"]",
                // She could step in there, and leads Banana herself.
                "Sally null +[] -[\"approve_members:Backend\",\"approve_members:Kiwi\"]",
                "Sally \"API Design\" +[] -[\"discover\",\"read\",\"approve\"]",
                "Sally \"Kiwi Prototype\" +[] -[\"discover\"]"), effects);
        assertEquals("PERMIT", decision("sally", "sally", "approve", "api"));

        // Administration is part of the effects.
        var promoted = preview("bob", role("assign_role", "hana", "administrator", "company", null)).body().get("effects");
        // Every document has something she could not do before.
        assertEquals(1 + 8, promoted.size());
        assertTrue(promoted.get(0).get("document").isNull());
        // Eight other rights, each of the eight roles, and new members of nine departments and projects.
        assertEquals(25, promoted.get(0).get("gained").size());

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

    /** A public server cannot let one visitor fill it up. */
    @Test
    void aVisitorCanOnlyAddSoMuch() throws Exception {
        var sample = SampleCompany.create();
        var documents = new HashMap<>(sample.resources());
        for (int i = documents.size(); i < 60; i++) documents.put("extra-" + i, sample.resources().get("handbook"));
        var id = UUID.randomUUID();
        started.add(id);
        store.create(id, new Company(sample.name(), sample.departments(), sample.projects(), sample.roles(), sample.attributes(), sample.employees(), documents, sample.rules()));
        simulation = "/" + id;
        var full = preview("bob", document(null, "One more", "public"));
        assertEquals(409, full.status());
        assertEquals("The demo allows at most 60 documents", full.body().get("message").stringValue());
        expectChange(204, "bob", document("extra-9", "Renamed", "public"));
        expectChange(204, "bob", "{\"type\":\"remove_document\",\"document\":\"extra-9\"}");
        expectChange(204, "bob", document(null, "One more", "public"));

        var entry = new History.Entry(History.Kind.OTHER, "Something", Optional.empty(), Optional.empty());
        for (int i = 0; i < 1000; i++) store.addHistory(id, new History.Source("bob", "Bob", Optional.empty(), Optional.empty(), List.of()), entry);
        expectChange(409, "bob", move("backend", "sales"));
        expect(204, "POST", "/reset", null, null);
        expectChange(204, "bob", move("backend", "sales"));
        assertEquals(400, preview("bob", document(null, "x".repeat(60_000), "public")).status());
    }

    @Test
    void thePageIsProtected() throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + environment.getProperty("local.server.port") + "/")).build();
        var headers = http.send(request, HttpResponse.BodyHandlers.discarding()).headers();
        assertTrue(headers.firstValue("Content-Security-Policy").orElse("").contains("frame-ancestors 'none'"));
        assertEquals("nosniff", headers.firstValue("X-Content-Type-Options").orElse(""));
        var answer = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + environment.getProperty("local.server.port") + "/api/simulations" + simulation + "/workspace"))
                .header("View-As", "sally").build(), HttpResponse.BodyHandlers.ofString());
        assertEquals("no-store", answer.headers().firstValue("Cache-Control").orElse("missing"));
    }

    /** The database refuses some of these, and the others would leave nothing to see or click. */
    @Test
    void namesCanBeStoredAndSeen() throws Exception {
        for (var name : List.of("a\\u0000b", "a\\nb", "\\ud800", "\\u200b", "\\u00a0", " ", ""))
            for (var change : List.of("{'type':'rename_company','name':'%s'}",
                    "{'type':'save_person','name':'%s','departments':[],'projects':[],'attributes':{}}",
                    "{'type':'save_place','placeType':'project','name':'%s','head':'sally'}",
                    "{'type':'save_fact','label':'%s','valueType':'number','options':[],'recorders':[]}",
                    "{'type':'save_fact','label':'Level','valueType':'enumeration','options':['%s'],'recorders':[]}",
                    "{'type':'save_document','name':'%s','documentType':'plan','sensitivity':'internal','ownerType':'department','owner':'sales','projects':[]}"))
                assertEquals(400, preview("bob", change.replace('\'', '"').formatted(name)).status(), name + " in " + change);
        for (var name : List.of("李小龙", "👩‍🚀 Ada", "O’Brien"))
            assertEquals(200, preview("bob", "{\"type\":\"rename_company\",\"name\":\"" + name + "\"}").status(), name);
    }

    /** A person who mistypes the address gets the first page, and a program still gets an error. */
    @Test
    void anUnknownAddressLeadsToTheFirstPage() throws Exception {
        var address = URI.create("http://localhost:" + environment.getProperty("local.server.port") + "/nowhere");
        var person = http.send(HttpRequest.newBuilder(address).header("Accept", "text/html,*/*;q=0.8").build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(302, person.statusCode());
        assertTrue(person.headers().firstValue("Location").orElse("").endsWith("/"));
        assertEquals(404, http.send(HttpRequest.newBuilder(address).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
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

    private static String allow(String name, String person, String action) {
        return policy(person + "-" + action, """
                {"name": "NAME", "kind": "grant", "enabled": true,
                 "applies": {"type": "compare", "left": {"attribute": "request.action"}, "operator": "equal", "right": {"value": "ACTION"}},
                 "condition": {"type": "compare", "left": {"attribute": "user.id"}, "operator": "equal", "right": {"value": "PERSON"}}}"""
                .replace("NAME", name).replace("ACTION", action).replace("PERSON", person));
    }

    private static List<String> texts(JsonNode list) { return list.valueStream().map(JsonNode::stringValue).toList(); }

    /** Someone opens a form, and another change is saved before they confirm. An old form must not undo it unseen. */
    @Test
    void aConfirmationShowsWhatItWritesOver() throws Exception {
        var hana = "{\"type\":\"save_person\",\"person\":\"hana\",\"name\":\"Hannah\",\"departments\":[\"hardware\"],\"projects\":[],\"attributes\":{}}";
        var old = preview("maya", hana).body();
        assertEquals(List.of("Renamed Hana to Hannah"), texts(old.get("edits")));
        expectChange(204, "bob", rename("Something else"));
        assertEquals(old, preview("maya", hana).body());
        expectChange(204, "bob", hana.replace("Hannah", "Hana").replace("\"projects\":[]", "\"projects\":[\"hermes\"]"));
        assertEquals(409, confirm("maya", hana, old).status());
        assertEquals(List.of("Renamed Hana to Hannah", "Took Hannah out of Hermes"), texts(preview("maya", hana).body().get("edits")));

        // The choices of a fact that nobody has on record change nobody's access.
        expectChange(204, "bob", fact(null, "Badge", "ENUMERATION", "[\"Red\",\"Blue\"]", "[]"));
        var badge = factId("Badge");
        var green = fact(badge, "Badge", "ENUMERATION", "[\"Red\",\"Blue\",\"Green\"]", "[]");
        old = preview("bob", green).body();
        expectChange(204, "bob", fact(badge, "Badge", "ENUMERATION", "[\"Red\",\"Blue\",\"Gold\"]", "[]"));
        assertEquals(409, confirm("bob", green, old).status());
        assertEquals(List.of("Changed the choices for “Badge” from “Red”, “Blue”, “Gold” to “Red”, “Blue”, “Green”"), texts(preview("bob", green).body().get("edits")));

        // One choice with a comma is not two choices.
        expectChange(204, "bob", fact(badge, "Badge", "ENUMERATION", "[\"Red\",\"Blue\"]", "[]"));
        old = preview("bob", green).body();
        expectChange(204, "bob", fact(badge, "Badge", "ENUMERATION", "[\"Red, Blue\"]", "[]"));
        assertEquals(409, confirm("bob", green, old).status());
        var added = preview("bob", fact(null, "Color", "ENUMERATION", "[\"Red\",\"Blue\"]", "[]")).body();
        assertEquals(409, confirm("bob", fact(null, "Color", "ENUMERATION", "[\"Red, Blue\"]", "[]"), added).status());

        // The same for a document and for a policy that is replaced.
        var public_ = document("handbook", "Employee Handbook", "public");
        old = preview("bob", public_.replace("plan", "design")).body();
        assertEquals(List.of("Changed the document Employee Handbook: type from manual to design"), texts(old.get("edits")));
        expectChange(204, "bob", public_);
        assertEquals(409, confirm("bob", public_.replace("plan", "design"), old).status());
        assertEquals(List.of("Changed the document Employee Handbook: type from plan to design"), texts(preview("bob", public_.replace("plan", "design")).body().get("edits")));
        var moved = public_.replace("plan\",", "design\",").replace("department\",\"owner\":\"operations", "employee\",\"owner\":\"omar").replace("[]", "[\"kiwi\"]");
        assertEquals(List.of("Changed the document Employee Handbook: type from plan to design, owner from Operations to Omar, added to Kiwi"), texts(preview("bob", moved).body().get("edits")));
        expectChange(204, "bob", moved);
        // Two people can share a name, and the owner is only one of them.
        expectChange(204, "bob", person(null, "Omar", "sales", "{}"));
        old = preview("bob", public_).body();
        var other = send("GET", simulation + "/people", null, null).body().valueStream().filter(p -> p.get("name").stringValue().equals("Omar") && !p.get("id").stringValue().equals("omar"))
                .findFirst().orElseThrow().get("id").stringValue();
        expectChange(204, "bob", moved.replace("\"omar\"", "\"" + other + "\""));
        assertEquals(409, confirm("bob", public_, old).status());
        expectChange(204, "bob", allow("Nobody inspects", "nobody", "inspect_access"));
        var renamed = allow("Still nobody", "nobody", "inspect_access");
        old = preview("bob", renamed).body();
        assertEquals(List.of("Changed the policy “Nobody inspects”, now called “Still nobody”"), texts(old.get("edits")));
        expectChange(204, "bob", policy("nobody-inspect_access", BLOCK_EVERYTHING).replace("\"enabled\": true", "\"enabled\": false").replace("Everyone needs training", "Nobody inspects"));
        assertEquals(409, confirm("bob", renamed, old).status());

        // Two documents called Notes look the same in the words of a policy, and it can be about only one of them.
        for (int i = 0; i < 2; i++) expectChange(204, "bob", document(null, "Notes", "public"));
        var notes = send("GET", simulation + "/administration", "bob", null).body().get("documentNames").properties().stream()
                .filter(e -> e.getValue().stringValue().equals("Notes")).map(Map.Entry::getKey).toList();
        var about = policy("about-notes", """
                {"name": "About notes", "kind": "grant", "enabled": false,
                 "applies": {"type": "compare", "left": {"attribute": "resource.id"}, "operator": "equal", "right": {"value": "NOTES"}},
                 "condition": {"type": "has_items", "list": {"value": [true]}}}""");
        expectChange(204, "bob", about.replace("NOTES", notes.get(0)));
        var replaced = about.replace("resource.id", "user.id").replace("NOTES", "hana");
        var on = "{\"type\":\"enable_policy\",\"policy\":\"about-notes\",\"enabled\":true}";
        old = preview("bob", replaced).body();
        var oldOn = preview("bob", on).body();
        expectChange(204, "bob", about.replace("NOTES", notes.get(1)));
        assertEquals(old.get("edits"), preview("bob", replaced).body().get("edits"));
        assertEquals(409, confirm("bob", replaced, old).status());
        assertEquals(409, confirm("bob", on, oldOn).status());
    }

    /** Adding something a second time with an old confirmation works after it was removed, and only if it still does the same. */
    @Test
    void anOldConfirmationCannotGiveMoreThanItShowed() throws Exception {
        var zoe = person(null, "Zoë", "sales", "{\"training_completed\":true}");
        var shown = preview("bob", zoe).body();
        for (int round = 0; round < 2; round++) {
            assertEquals(204, confirm("bob", zoe, shown).status());
            var id = send("GET", simulation + "/people", null, null).body().valueStream().filter(p -> p.get("name").stringValue().equals("Zoë")).findFirst().orElseThrow().get("id").stringValue();
            // In the second round, a policy names the person who is about to go.
            if (round == 1) expectChange(204, "bob", allow("Zoë inspects", id, "inspect_access"));
            expectChange(204, "bob", "{\"type\":\"remove_person\",\"person\":\"" + id + "\"}");
        }
        assertEquals(409, confirm("bob", zoe, shown).status());
        // Whatever is added, and wherever its id comes in the order, the token of a fresh preview is right.
        for (int i = 0; i < 6; i++) for (var add : List.of(person(null, "Yan", "sales", "{\"training_completed\":true}"), document(null, "Notes", "internal"), place("department", null, "Place " + i, "engineering", "hana"),
                fact(null, "Fact " + i, "NUMBER", "[]", "[\"hana\",\"omar\"]"))) expectChange(204, "bob", add);
    }

    /** What a preview calls a new thing is also a possible id of something that exists. */
    @Test
    void nothingIsMistakenForWhatIsBeingAdded() throws Exception {
        expectChange(204, "bob", allow("Maya inspects", "maya", "inspect_access").replace("maya-inspect_access", "new"));
        expectChange(204, "bob", policy("names-new", """
                {"name": "Names new", "kind": "grant", "enabled": true,
                 "applies": {"type": "compare", "left": {"attribute": "resource.id"}, "operator": "equal", "right": {"value": "new"}},
                 "condition": {"type": "has_items", "list": {"value": [true]}}}"""));
        var more = sentence(false, "\"type\":\"EVERYONE\"", "\"read\"", "\"type\":\"SENSITIVITY\",\"value\":\"public\"");
        assertEquals("[]", preview("bob", more).body().get("effects").toString());
        expectChange(204, "bob", more);
        assertTrue(send("GET", simulation + "/permissions", "maya", null).body().toString().contains("inspect_access"));
        // Only the department that owns it sees this, and not everyone that the policy about "new" would let in.
        var seen = preview("bob", document(null, "Plan", "internal")).body().get("effects");
        assertEquals("[\"Bob\",\"Maya\",\"Nora\"]", "[" + String.join(",", seen.valueStream().map(e -> e.get("name").toString()).toList()) + "]");
        assertEquals("new", seen.get(0).get("document").stringValue());
    }

    /** The answer to a confirmation can get lost, so the page sends it again. */
    @Test
    void confirmingTwiceAddsOneThing() throws Exception {
        for (var e : Map.of("Added the document Notes /", document(null, "Notes", "public"), "Added Zoë /", person(null, "Zoë", "sales", "{\"training_completed\":true}"),
                "Added the department Robotics under", place("department", null, "Robotics", "engineering", "hana"), "Added the fact “Badge”", fact(null, "Badge", "NUMBER", "[]", "[]"),
                "Added the policy “Members", sentence(false, "\"type\":\"PROJECT\",\"id\":\"kiwi\"", "\"read\"", "\"type\":\"DOCUMENT\",\"value\":\"forecast\"")).entrySet()) {
            var shown = preview("bob", e.getValue()).body();
            for (int i = 0; i < 3; i++) assertEquals(204, confirm("bob", e.getValue(), shown).status(), e.getKey());
            assertEquals(1, history(e.getKey()).size(), e.getKey());
        }

        var notes = document(null, "Notes", "public");
        var shown = preview("bob", notes).body();
        var nonce = shown.get("nonce").stringValue();
        assertEquals(204, confirm("bob", notes, shown).status());
        assertEquals(2, history("Added the document Notes").size());
        // Anything else about it makes it another confirmation, which gets no answer that a repeat would get.
        assertEquals(409, confirm("bob", notes, JsonMapper.shared().readTree("{\"nonce\":\"" + nonce + "\",\"token\":\"guess\"}")).status());
        assertEquals(409, confirm("bob", notes, JsonMapper.shared().readTree("{\"nonce\":\"" + UUID.randomUUID() + "\",\"token\":" + shown.get("token") + "}")).status());
        assertEquals(409, confirm("bob", notes.replace("Notes", "Minutes"), shown).status());
        assertEquals(403, confirm("sally", notes, shown).status());
        assertEquals(204, confirm("visitor", notes, shown).status());
        assertEquals(List.of("Added the document Notes / You", "Added the document Notes / Bob", "Added the document Notes / Bob"), history("Added the document Notes"));

        // Only an addition has a number, and it must be there.
        assertEquals(400, confirm("bob", notes, shown.get("token").stringValue()).status());
        assertEquals(400, confirm("bob", notes, JsonMapper.shared().readTree("{\"nonce\":\"new\",\"token\":" + shown.get("token") + "}")).status());
        var move = move("backend", "operations");
        var edit = preview("bob", move).body();
        assertTrue(edit.get("nonce").isNull());
        assertEquals(400, confirm("bob", move, JsonMapper.shared().readTree("{\"nonce\":\"" + nonce + "\",\"token\":" + edit.get("token") + "}")).status());

        // Whoever lost the right since is refused, also for a repeat.
        expectChange(204, "bob", role("assign_role", "sally", "administrator", "company", null));
        expectChange(204, "sally", role("remove_role", "bob", "administrator", "company", null));
        assertEquals(403, confirm("bob", notes, shown).status());
        // Nobody can take an id that the server could give to something else.
        refused(400, "sally", policy(UUID.randomUUID().toString(), BLOCK_EVERYTHING), "Choose another id. Ids like this one are given by the server");
        for (var id : List.of("", "a b", "x".repeat(101), "a\\u0000")) expectChange(400, "sally", policy("ID", BLOCK_EVERYTHING).replace("\"ID\"", "\"" + id + "\""));
        for (var name : List.of("", "a\\u0000b", "x".repeat(101))) expectChange(400, "sally", policy("named", BLOCK_EVERYTHING.replace("Everyone needs training", name)));
    }

    /** Every page that is open keeps working while the company starts over. */
    @Test
    void aResetNeverLosesTheCompany() throws Exception {
        var id = UUID.fromString(simulation.substring(1));
        expectChange(204, "bob", fact(null, "Badge", "ENUMERATION", "[\"Red\"]", "[\"hana\"]"));
        expectChange(204, "bob", person(null, "Zoë", "sales", "{\"" + factId("Badge") + "\":\"Red\"}"));
        expectChange(204, "bob", place("project", null, "Apollo", "sales", "hana"));
        expectChange(204, "bob", document("handbook", "Notes", "restricted"));
        expectChange(204, "bob", policy("everyone", BLOCK_EVERYTHING));
        expectChange(204, "bob", "{\"type\":\"enable_policy\",\"policy\":\"training\",\"enabled\":false}");
        expectChange(204, "sally", reading("request_access", null, "hermes-budget"));
        letMayaGiveOut("lead");
        expect(204, "POST", "/reset", null, null);
        assertEquals(SampleCompany.create(), store.load(id));
        assertEquals(0, store.countHistory(id));

        var together = new CyclicBarrier(6);
        try (var threads = Executors.newFixedThreadPool(6)) {
            var work = new ArrayList<Callable<Set<Integer>>>();
            for (int i = 0; i < 6; i++) {
                int kind = i % 3;
                work.add(() -> {
                    together.await();
                    var statuses = new java.util.TreeSet<Integer>();
                    for (int n = 0; n < 12; n++) statuses.add(switch (kind) {
                        case 0 -> send("POST", simulation + "/reset", null, null).status();
                        case 1 -> send("GET", simulation + "/workspace", "bob", null).status();
                        default -> confirm("bob", move("backend", "operations"), preview("bob", move("backend", "operations")).body()).status();
                    });
                    return statuses;
                });
            }
            var results = new ArrayList<Set<Integer>>();
            for (var result : threads.invokeAll(work)) results.add(result.get());
            for (int i = 0; i < 6; i++) assertTrue((i % 3 == 0 ? Set.of(204) : i % 3 == 1 ? Set.of(200) : Set.of(204, 400, 409)).containsAll(results.get(i)), results::toString);
        }
    }

    /** What a request is about can be hidden after it was made. Its current name would tell. */
    @Test
    void ownRequestsDoNotNameWhatIsHiddenNow() throws Exception {
        expectChange(204, "sally", reading("request_access", null, "prototype"));
        assertEquals(List.of("Sally reading Kiwi Prototype []"), requests("sally"));
        expectChange(204, "bob", move("backend", "operations"));
        expectChange(204, "bob", document("prototype", "Layoff Plan", "restricted"));
        assertEquals(List.of("Sally reading a document that is hidden from you now []"), requests("sally"));
        for (var path : List.of("/administration", "/workspace")) {
            var all = send("GET", simulation + path, "sally", null).body().toString();
            for (var secret : List.of("Layoff", "Prototype", "project membership")) assertTrue(!all.contains(secret), path + " " + secret);
        }
        var shown = preview("sally", reading("decline", "sally", "prototype")).body();
        assertTrue(!shown.toString().contains("Layoff"), shown::toString);
        expectChange(204, "sally", reading("decline", "sally", "prototype"));
        assertEquals(List.of(), requests("sally"));
    }

    /** One number has one form, whoever wrote it and wherever it is kept. */
    @Test
    void numbersStayExact() throws Exception {
        expectChange(204, "bob", fact(null, "Level", "NUMBER", "[]", "[]"));
        var level = factId("Level");
        for (var e : Map.of("5.0", "5", "1E+2", "100", "0.000001", "0.000001", "0.10", "0.1", "-0.0", "0", "123456789012.345", "123456789012.345").entrySet()) {
            expectChange(204, "bob", person("henry", "Henry", "sales", "{\"" + level + "\":" + e.getKey() + "}"));
            assertTrue(history("").getFirst().endsWith(" to " + e.getValue() + " / Bob"), history("")::toString);
            assertEquals(0, new java.math.BigDecimal(e.getValue()).compareTo(send("GET", simulation + "/profile", "henry", null).body().get("attributes").valueStream()
                    .filter(a -> a.get("label").stringValue().equals("Level")).findFirst().orElseThrow().get("value").decimalValue()), e.getKey());
            expectChange(204, "bob", person("henry", "Henry", "sales", "{\"" + level + "\":null}"));
        }
        expectChange(204, "bob", sentence(false, "\"type\":\"ATTRIBUTE\",\"id\":\"" + level + "\",\"values\":[\"5.0\"]", "\"read\"", "\"type\":\"SENSITIVITY\",\"value\":\"public\""));
        assertEquals(400, preview("bob", sentence(false, "\"type\":\"ATTRIBUTE\",\"id\":\"" + level + "\",\"values\":[\"5\"]", "\"read\"", "\"type\":\"SENSITIVITY\",\"value\":\"public\"")).status());

        // An exception outlasts a policy that is written differently and says the same, and no other.
        var rule = policy("level", """
                {"name": "Level", "kind": "requirement", "enabled": true,
                 "applies": {"type": "compare", "left": {"attribute": "request.action"}, "operator": "equal", "right": {"value": "read"}},
                 "condition": {"type": "compare", "left": {"attribute": "user.custom.LEVEL"}, "operator": "greater_or_equal", "right": {"value": NUMBER}}}""".replace("LEVEL", level));
        for (var wrong : List.of("1e999999", "1e-999999", "1e400", "\"a\\u0000b\"")) expectChange(400, "bob", rule.replace("NUMBER", wrong));
        expectChange(204, "bob", rule.replace("NUMBER", "3.0"));
        expectChange(204, "sally", reading("request_access", null, "api"));
        expectChange(204, "bob", reading("approve", "sally", "api"));
        expectChange(204, "bob", rule.replace("NUMBER", "3").replace("\"Level\"", "\"Levels\""));
        assertEquals("PERMIT", decision("sally", "sally", "read", "api"));
        expectChange(204, "bob", rule.replace("NUMBER", "3.1"));
        assertEquals("DENY", decision("sally", "sally", "read", "api"));
    }

    /** Names of policies and documents are not unique, so nothing may be looked up by one. */
    @Test
    void twoThingsMayShareAName() throws Exception {
        var one = """
                {"name": "Same", "kind": "requirement", "enabled": true,
                 "applies": {"type": "compare", "left": {"attribute": "resource.id"}, "operator": "equal", "right": {"value": "handbook"}},
                 "condition": {"type": "compare", "left": {"attribute": "user.id"}, "operator": "not_equal", "right": {"value": "PERSON"}}}""";
        for (var person : List.of("hana", "henry")) expectChange(204, "bob", policy("no-" + person, one.replace("PERSON", person)));
        var checks = send("POST", simulation + "/decisions", "bob", "{\"employee\":\"henry\",\"action\":\"read\",\"resource\":\"handbook\"}").body().get("trace").valueStream()
                .filter(c -> c.get("name").stringValue().equals("Same")).map(c -> c.get("outcome").stringValue()).toList();
        assertEquals(List.of("PASSED", "FAILED"), checks);
        assertEquals("[{\"policy\":\"Same\",\"people\":[\"Hana\"]},{\"policy\":\"Same\",\"people\":[\"Henry\"]}]",
                preview("bob", sentence(false, "\"type\":\"EVERYONE\"", "\"read\"", "\"type\":\"DOCUMENT\",\"value\":\"handbook\"")).body().get("blocked").toString());

        // Bob answers for both, and losing one of them is a loss.
        var notes = document(null, "Notes", "internal").replace("department\",\"owner\":\"operations", "employee\",\"owner\":\"maya").replace("[]", "[\"kiwi\"]");
        for (int i = 0; i < 2; i++) expectChange(204, "bob", notes);
        var id = send("GET", simulation + "/administration", "bob", null).body().get("documents").properties().stream()
                .filter(d -> d.getValue().get("name").stringValue().equals("Notes")).findFirst().orElseThrow().getKey();
        var lost = preview("bob", "{\"type\":\"remove_document\",\"document\":\"" + id + "\"}").body().get("effects").toString();
        assertTrue(lost.contains("\"name\":\"Bob\",\"document\":null,\"documentName\":null,\"gained\":[],\"lost\":[\"approve_access:Notes\"]"), lost);
    }

    /** A policy about something that is gone would stay and do nothing, or something else. */
    @Test
    void whatAPolicyNamesCannotJustDisappear() throws Exception {
        expectChange(204, "bob", place("department", null, "Robotics", "engineering", "hana"));
        expectChange(204, "bob", place("project", null, "Apollo", null, "hana"));
        expectChange(204, "bob", fact(null, "Badge", "NUMBER", "[]", "[]"));
        var badge = factId("Badge");
        expectChange(204, "bob", allow("Edits the structure", "sally", "edit_organization"));
        expectChange(204, "bob", allow("Edits documents", "sally", "edit_documents"));
        var robotics = placeCalled("departments", "Robotics");
        var apollo = placeCalled("projects", "Apollo");
        var handbook = "\"type\":\"DOCUMENT\",\"value\":\"handbook\"";
        expectChange(204, "bob", sentence(false, "\"type\":\"DEPARTMENT\",\"id\":\"" + robotics + "\"", "\"approve\"", "\"type\":\"ALL\""));
        expectChange(204, "bob", sentence(false, "\"type\":\"PROJECT\",\"id\":\"" + apollo + "\"", "\"approve\"", handbook));
        expectChange(204, "bob", policy("badge", """
                {"name": "Hana records badges", "kind": "grant", "enabled": true,
                 "applies": {"type": "compare", "left": {"attribute": "request.fact"}, "operator": "equal", "right": {"value": "BADGE"}},
                 "condition": {"type": "compare", "left": {"attribute": "user.id"}, "operator": "equal", "right": {"value": "hana"}}}""".replace("BADGE", badge)));

        var members = "Members of Robotics, or of a department below it, can approve all documents";
        var removals = List.of(removePlace("department", robotics), removePlace("project", apollo), "{\"type\":\"remove_document\",\"document\":\"handbook\"}", "{\"type\":\"remove_fact\",\"fact\":\"" + badge + "\"}");
        var policies = List.of(members, "Members of Apollo can approve the document Employee Handbook", "Members of Apollo can approve the document Employee Handbook", "Hana records badges");
        var words = List.of("department", "project", "document", "fact");
        for (int i = 0; i < 4; i++) refused(409, "bob", removals.get(i), "Turn off “" + policies.get(i) + "” first. It names this " + words.get(i));
        for (var p : send("GET", simulation + "/administration", "bob", null).body().get("policies")) if (policies.contains(p.get("text").get("name").stringValue()))
            expectChange(204, "bob", "{\"type\":\"enable_policy\",\"policy\":\"" + p.get("id").stringValue() + "\",\"enabled\":false}");
        // They go together now, which takes the right to edit policies as well.
        for (int i = 0; i < 3; i++) expectChange(403, "sally", removals.get(i));
        for (int i : List.of(0, 2, 3)) {
            assertEquals("{\"records\":0,\"policies\":[\"" + policies.get(i) + "\"]}", preview("bob", removals.get(i)).body().get("removal").toString());
            expectChange(204, "bob", removals.get(i));
            assertEquals(1, history("Removed the policy “" + policies.get(i) + "”").size());
        }
        // The policy about Apollo went with the handbook, so nothing else is left to remove, and her own right is enough.
        assertTrue(preview("sally", removals.get(1)).body().get("removal").isNull());
        expectChange(204, "sally", removals.get(1));
    }

    /** A policy written as a sentence keeps saying what it does. */
    @Test
    void policiesFollowNewNames() throws Exception {
        var member = sentence(false, "\"type\":\"PROJECT\",\"id\":\"kiwi\"", "\"read\"", "\"type\":\"DOCUMENT\",\"value\":\"forecast\"");
        expectChange(204, "bob", member);
        expectChange(204, "bob", policy("own", BLOCK_EVERYTHING.replace("Everyone needs training", "Kiwi and Training completed").replace("\"enabled\": true", "\"enabled\": false")));
        expectChange(204, "bob", place("project", "kiwi", "Mango", "backend", null));
        expectChange(204, "bob", fact("training_completed", "Course done", "BOOLEAN", "[]", "[]"));
        var names = new ArrayList<String>();
        for (var p : send("GET", simulation + "/administration", "bob", null).body().get("policies")) names.add(p.get("text").get("name").stringValue());
        for (var name : List.of("Members of Mango can read the document Sales Forecast", "Course done", "Human Resources records “Course done”", "Kiwi and Training completed"))
            assertTrue(names.contains(name), names::toString);
        assertEquals(Map.of("Course done", "[Henry has no record of “Course done”.]"), missing("henry", "henry", "read", "hermes-plan"));
        assertTrue(preview("bob", member).body().get("message").stringValue().contains("already exists as “Members of Mango"));
        // The history keeps what was true, and has no entries for policies that nobody edited.
        assertEquals(List.of("Renamed the fact “Training completed” to “Course done” / Bob", "Renamed the project Kiwi to Mango / Bob",
                "Added the policy “Kiwi and Training completed” / Bob", "Added the policy “Members of Kiwi can read the document Sales Forecast” / Bob"), history(""));
        // A name that someone writes takes the place of the sentence.
        expectChange(204, "bob", policy("training", BLOCK_EVERYTHING));
        expectChange(204, "bob", fact("training_completed", "Lessons", "BOOLEAN", "[]", "[]"));
        assertTrue(send("GET", simulation + "/administration", "bob", null).body().get("policies").toString().contains("\"Everyone needs training\""));
    }

    /** Henry asks for an exception because his training is missing. Recording it is what he really needed. */
    @Test
    void aRequestEndsOnceItIsNotNeeded() throws Exception {
        expectChange(204, "henry", reading("request_access", null, "hermes-plan"));
        expectChange(204, "henry", reading("request_access", null, "hermes-budget"));
        var train = person("henry", "Henry", "sales", "{\"training_completed\":true}");
        var bob = preview("bob", train).body();
        assertEquals(List.of("Henry reading Hermes Plan"), texts(bob.get("settled")));
        // Maya may not know that anyone asked for a document she cannot see.
        var maya = preview("maya", train).body();
        assertEquals("[\"Changed “Training completed” for Henry from no record to yes\"] []", maya.get("edits") + " " + maya.get("settled"));
        assertTrue(!maya.toString().contains("Hermes"), maya::toString);
        assertEquals(204, confirm("maya", train, maya).status());
        assertEquals(List.of("Henry reading Hermes Budget []*"), requests("bob"));
        assertEquals("Closed the request for Henry reading Hermes Plan, because Henry can read it now / Maya", history("").getFirst());
        assertEquals(0, send("GET", simulation + "/administration", "bob", null).body().get("exceptions").size());

        // Henry has no rights at all. He still sees what he waits for and can take it back, and learns nothing else.
        var page = send("GET", simulation + "/workspace", "henry", null).body();
        assertEquals("[]", page.get("permissions").toString());
        var company = page.get("company");
        assertEquals(1, company.get("requests").size());
        assertTrue(company.get("requests").get(0).get("canTakeBack").booleanValue());
        for (var part : List.of("departments", "projects", "roles", "people", "exceptions")) assertTrue(company.get(part).isEmpty(), part);
        for (var part : List.of("attributes", "documents", "policies", "documentNames")) assertTrue(company.get(part).isNull(), part);
        expectChange(204, "henry", reading("decline", "henry", "hermes-budget"));
        assertTrue(send("GET", simulation + "/workspace", "henry", null).body().get("company").isNull());
        expect(403, "GET", "/administration", "henry", null);
        // Being able to go past rules gives him nothing to answer by itself.
        expectChange(204, "bob", allow("Henry goes past rules", "henry", "bypass_rules"));
        page = send("GET", simulation + "/workspace", "henry", null).body();
        assertEquals("[\"bypass_rules\"] null", page.get("permissions") + " " + page.get("company"));

        // A date can make a request needless without any change. Then it can only be taken back, until the next change ends it.
        var company2 = SampleCompany.create().requestReading("henry", "hermes-plan", LocalDate.now());
        var old = company2.employees().get("henry");
        var id = UUID.randomUUID();
        started.add(id);
        store.create(id, company2.savePerson("henry", new Company.Employee(old.name(), old.departments(), old.projects(), old.roles(), Map.of("training_completed", true))));
        simulation = "/" + id;
        assertTrue(send("GET", simulation + "/administration", "bob", null).body().get("requests").get(0).get("needless").booleanValue());
        expectChange(204, "bob", move("backend", "operations"));
        assertEquals(List.of(), requests("bob"));
    }

    /** Undo is offered to whoever may do it, and names with a comma stay one name. */
    @Test
    void theHistoryOffersUndoOnlyToWhoeverMayDoIt() throws Exception {
        expectChange(204, "bob", allow("Maya inspects", "maya", "inspect_access"));
        letMayaGiveOut("lead");
        expectChange(204, "bob", role("assign_role", "hana", "lead", "project", "banana"));
        expectChange(204, "bob", role("assign_role", "hana", "manager", "department", "hardware"));
        var offered = new HashMap<String, String>();
        for (var viewer : List.of("bob", "maya")) for (var e : send("GET", simulation + "/history", viewer, null).body())
            if (e.get("inEffect").booleanValue()) offered.merge(viewer, e.get("text").stringValue() + " " + e.get("canUndo"), (a, b) -> a + "; " + b);
        assertEquals("Made Hana Manager of Hardware true; Made Hana Lead of Banana true; Let Maya give out the role Lead true", offered.get("bob"));
        assertEquals("Made Hana Manager of Hardware false; Made Hana Lead of Banana true; Let Maya give out the role Lead true", offered.get("maya"));

        expectChange(204, "bob", "{\"type\":\"save_person\",\"person\":\"omar\",\"name\":\"Omar, Jr.\",\"departments\":[\"backend\"],\"projects\":[\"kiwi\"],\"attributes\":{}}");
        expectChange(204, "maya", role("assign_role", "hana", "lead", "project", "kiwi"));
        expectChange(204, "sally", answer("approve", "hana", "lead", "project", "kiwi"));
        assertEquals("[\"Omar, Jr.\"]", send("GET", simulation + "/history", "bob", null).body().get(0).get("steppedInFor").toString());
    }

    /** Nothing may depend on the names, the size or the shape of the sample company. */
    @Test
    void everyPageWorksForOtherCompanies() throws Exception {
        for (var entry : OtherCompanies.all().entrySet()) {
            var company = entry.getValue();
            var id = UUID.randomUUID();
            store.create(id, company);
            started.add(id);
            assertEquals(company, store.load(id), entry.getKey());
            simulation = "/" + id;
            assertEquals(company.employees().size(), send("GET", simulation + "/chart", null, null).body().get("people").size());
            for (var path : List.of("/administration", "/access", "/history")) expect(200, "GET", path, "visitor", null);
            var today = LocalDate.now();
            for (var person : company.employees().keySet()) {
                for (var path : List.of("/people", "/permissions", "/profile", "/workspace")) expect(200, "GET", path, person, null);
                var documents = send("GET", simulation + "/documents", person, null);
                assertEquals(200, documents.status(), entry.getKey() + " " + person);
                var map = send("GET", simulation + "/map/" + person, person, null);
                assertEquals(200, map.status(), entry.getKey() + " " + person);
                // The list, the map and the engine agree on what is open.
                var open = company.resources().keySet().stream().filter(d -> company.allowed(person, "read", d, today).isPresent()).sorted().toList();
                assertEquals(open, open(documents.body()), entry.getKey() + " " + person);
                assertEquals(open, open(map.body().get("documents")), entry.getKey() + " " + person);
            }
            // A preview compares the whole company before and after, so a few of each kind are enough.
            for (var person : company.employees().keySet().stream().sorted().limit(3).toList())
                assertEquals(200, preview("visitor", "{\"type\":\"save_person\",\"person\":\"" + person + "\",\"name\":\"New\",\"departments\":[],\"projects\":[],\"attributes\":{}}").status(), entry.getKey() + " " + person);
            for (var document : company.resources().keySet().stream().sorted().limit(3).toList())
                assertEquals(200, preview("visitor", "{\"type\":\"remove_document\",\"document\":\"" + document + "\"}").status(), entry.getKey() + " " + document);
        }
    }

    private static List<String> open(JsonNode documents) {
        var open = new ArrayList<String>();
        for (var document : documents) for (var access : document.get("access"))
            if (access.get("action").stringValue().equals("read") && access.get("allowed").booleanValue()) open.add(document.get("id").stringValue());
        return open.stream().sorted().toList();
    }
}
