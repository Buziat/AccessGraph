# AccessGraph

AccessGraph is a simulator for enterprise access management in development. A visitor selects an employee from a fictional company, sees what that employee can do, and explores why individual requests succeed or fail.

**Status** — The [Java engine](engine/src/main/java/accessgraph/AuthorizationEngine.java) combines requirements and grants and reports a trace in Standard and Explain modes. The Apollo demo uses three Java rules and one fixed read request. Its offline page lets you select any of 24 precomputed traces. The [expression evaluator](engine/src/main/java/accessgraph/Expression.java) runs policy conditions stored as data, including nested AND, OR and NOT groups. A [fictional company](app/src/main/java/accessgraph/company/SampleCompany.java) runs real requests through default policies. Spring Boot saves the company in PostgreSQL and loads it back. Policies are stored as JSON and checked on every save, so changing one needs no Java. A [web API](app/src/main/java/accessgraph/app/CompanyController.java) serves decisions and administrative changes. A [React page](web/src/App.tsx) opens with the [employees where they work](web/src/Employees.tsx). Choosing one opens [their page](web/src/Workspace.tsx), with a menu of everything they can view and change, and an explanation for every decision. The top menu belongs to the visitor, who can also edit the company directly. An administrator can manage people and documents, define new facts about people and choose who records each one, move departments, assign roles, choose who else may give out which roles, [write policies by filling in a sentence](app/src/main/java/accessgraph/company/PolicySentence.java), and switch them on or off, and [previews](app/src/main/java/accessgraph/company/Preview.java) who gains or loses access before each change. Before a new policy applies, the administrator sees the sentence and the [logic the engine will run](app/src/main/java/accessgraph/company/PolicyText.java). Someone with limited rights gets only the screens and effects they are allowed to see. Joining a department or project, or receiving a role, waits for someone in charge. An employee can ask to read a locked document, and approval makes an exception for that person and that document only. A [map](web/src/AccessMap.tsx) shows every way a person reaches each document, and [the server works it out](app/src/main/java/accessgraph/company/AccessMap.java) by asking the engine. An administrator can review everyone’s access and a [history](app/src/main/java/accessgraph/company/History.java) of every change.

## Build and run

You need JDK 21, Node.js 22 or later and PostgreSQL 15 or later. Create a role named accessgraph that owns two databases, accessgraph and accessgraph_test. Put its password in `local.properties` in this folder. Git ignores that file.

```properties
spring.datasource.password=your-password
```

Then run the following from this folder. On macOS or Linux, use `./mvnw`.

```powershell
cd web
npm ci
npm test
npm run build
cd ..
.\mvnw.cmd verify
java -jar app/target/app-0.1.0.jar
```

The web commands build the page, which Maven then packs into the application. Maven also builds and tests the Java code. The last command creates the tables on first use and serves the page and the API on http://localhost:8080. It accepts connections from the same computer only.

The engine folder is plain Java with no dependencies. The app folder holds the company model, database access and Spring Boot application. The web folder holds the React and TypeScript page. To work on the page, keep the application running and use `npm run dev` in the web folder.

## API

Start a simulation, then use its id in every other request. The `View-As` header names the employee the visitor is acting as, or `visitor` to edit the company from outside.

| Request under `/api/simulations` | Purpose |
| --- | --- |
| `POST` with nothing after the address | Start a new simulation |
| `POST /{id}/reset` | Restore the original company |
| `GET /{id}/people` | List the employees |
| `GET /{id}/chart` | Show the departments, projects and people for the first page, without naming any document |
| `GET /{id}/profile` | Show what the company records about this person |
| `GET /{id}/permissions` | List what this person can administer |
| `GET /{id}/documents` | List the documents this person can see, and whether each action is allowed |
| `POST /{id}/decisions` | Explain one decision, and what was missing where a policy could not be checked |
| `GET /{id}/map/{employee}` | Show how this person reaches each document they can see. Someone else’s map needs the right to inspect access |
| `GET /{id}/administration` | Load what this person needs for the changes they may make |
| `GET /{id}/access` | Show everyone’s roles, rights and access |
| `GET /{id}/history` | List every change and who made it |
| `POST /{id}/changes/preview` | Show who would gain or lose access |
| `POST /{id}/changes` | Make a change, using the token from its preview |

A change is one of `rename_company`, `save_place`, `remove_place`, `assign_role`, `remove_role`, `set_giving`, `write_policy`, `save_policy`, `enable_policy`, `save_person`, `approve`, `decline`, `request_access`, `end_exception`, `save_fact`, `remove_fact`, `remove_person`, `save_document` and `remove_document`. `write_policy` takes a filled-in sentence, and `save_policy` takes any logic. In `save_person`, the attributes name only what changes, and null clears a record. A refused change returns 403 with the full explanation. An invalid one returns 400 with the location of the mistake. A confirmation returns 409 and saves nothing if the effects differ from the preview. A question about a hidden document gets the same answer as one about a document that does not exist.

## First prototype

Open AccessGraph-Apollo.html beside this project folder. The page works offline. To regenerate it after a build, run the following.

```powershell
javac -cp engine/target/classes -d build engine/demo/ApolloDemo.java
java -cp "engine/target/classes;build" accessgraph.ApolloDemo engine/demo/apollo.template.html ../AccessGraph-Apollo.html
```

## Tests

The [tests](engine/src/test/java/accessgraph/EngineTest.java) enumerate all 81 truth combinations of two applicable requirements and two applicable grants in each mode. Separate checks cover unknown targets, inapplicable policies, default denial, evaluation order and skipped conditions.

The [expression tests](engine/src/test/java/accessgraph/ExpressionTest.java) check 20,000 random policies with missing fields. For each one, a separate two-valued evaluator fills the gaps in every possible way. The real evaluator must return true or false when all versions agree and unknown when they do not.

The [company tests](app/src/test/java/accessgraph/company/CompanyTest.java) cover department moves, restricted documents, project roles and invalid data. They make every possible exception in the sample company and check that each changes one decision and no other. They also compare 19,200 decisions in random department hierarchies with a separate search.

The [map tests](app/src/test/java/accessgraph/company/AccessMapTest.java) compare every line in 60 random companies with the engine’s own explanation, and check that taking away the connections on the lines takes away the access.

The [policy tests](app/src/test/java/accessgraph/company/PolicyTest.java) cover the JSON format and the mistakes that saving rejects. The [sentence tests](app/src/test/java/accessgraph/company/PolicySentenceTest.java) fill in the blanks in all 11,305 ways for the sample company with a few additions. For each one, they compare the engine with a separate check that works from the company records, for every person, document and action.

The [API tests](app/src/test/java/accessgraph/app/ApiTest.java) send real requests to a running server. They also open every page of [four other companies](app/src/test/java/accessgraph/company/OtherCompanies.java): one person alone, a clinic with its own facts and rules, names that are hard to display, and the most that the site allows. Run that class to look at them in a browser. They cover lockout, privilege escalation, approvals, the history, hidden documents, partial and outdated previews and simultaneous changes.

The page tests check how a [decision](web/src/explain.test.ts), the [effects of a change](web/src/effects.test.ts) and the [lines of a map](web/src/map.test.ts) are put into words. They also draw 150 random maps and check that no boxes overlap.

The [measurements](docs/measurements.md) compare the two modes with up to 1,000 policies.

The [store tests](app/src/test/java/accessgraph/company/CompanyStoreTest.java) run against PostgreSQL. They check that a loaded company equals the saved one, that simulations stay separate and that the database rejects invalid rows written without Java. Two of them use competing connections, described in the [data model](docs/data-model.md).

## Design notes

The [conceptual model](docs/data-model.md) defines ownership and department inheritance. The [department model](docs/department-model.md) uses an adjacency list. The [attribute model](docs/attribute-model.md) uses JSONB for employee attributes and fixed columns for resources. The [policy model](docs/policy-model.md) pairs JSONB expressions with relational dependency tracking.

## Backend architecture

Deploy the Java backend as one application. Organize it into modules by responsibility. Modules communicate through explicit Java interfaces within the same process.

The authorization engine is a plain Java module. The application gathers the current facts and policies for one simulation, calls the engine and handles any database updates or audit records. The engine can run in unit tests and benchmarks without a database or web server.

## Platform and hosting

Develop locally at no hosting cost. The React frontend uses TypeScript to display the simulated company and send requests to the Java backend. Java code evaluates policies, enforces simulated actions and manages the data. The browser application and backend can be deployed together as one service.

Run PostgreSQL and performance benchmarks locally. The public demo must cost $0. It runs at [accessgraph.onrender.com](https://accessgraph.onrender.com), with the application on Render and the database on Neon. In December 2026 both had a free plan that pauses at its limits, as long as no payment card is added.

- **[render.yaml](render.yaml)** describes the server. Render builds the [Dockerfile](Dockerfile) after every push.
- **The database address is one secret**, `DATABASE_URL`, entered at Render and never stored here. The connection is always encrypted and the server's certificate is always checked.
- **The free server sleeps after 15 minutes without visitors.** It has a tenth of a processor, so waking it is slow. Unpacking the application, recording the classes it loads and using the simple compiler cut the processor time to start from 17.2 to 3.6 seconds on the development computer.
- **One visitor cannot fill it up.** A company can hold 40 people, 60 documents, 60 policies, 20 facts and 1,000 changes, and a request can hold 50,000 characters. The server keeps at most 500 companies and deletes any that nobody opened for 30 days.
- **The page loads only its own files** and cannot be shown inside another site.

Each visitor gets an independent, temporary simulation initialized from the same fictional company. Switching personas keeps that visitor’s changes. Reset Demo restores the original company for that visitor alone. A visitor can also start fresh when the simulation expires.

**Acceptance example** — In one browser session, Bob changes Sally’s department. Switching to Sally in that session shows the change. A second visitor still sees Sally’s original department. Resetting the first simulation leaves the second untouched.

## A first demonstration

1. Select Sally, an engineer assigned to Project Apollo. Open the engineering manual and inspect the policy that grants read access.
2. Switch to Bob, an administrator, and change Sally’s department. Keep her project membership unchanged.
3. Switch back to Sally. If Apollo membership independently grants access to the manual, she can still read it. Explain mode shows which grant remains.
4. Remove her Apollo membership. With no remaining grant, access is denied. The interface and the simulated action must agree.

These names and rules are examples for a fictional dataset. The interface must work with any employee in that dataset.

## Product scope

| Priority | Capabilities |
| --- | --- |
| Must | Manage employees and resources, define policies, evaluate requests, and inspect decisions in Access Explorer. |
| Should | Dashboard, organizational management, visual policy builder, relationship graph, audit logs, access requests and approvals, basic performance benchmarks. |
| Could | Preview hypothetical changes, version policies, reconstruct historical states, use policy templates, export reports, support multiple companies, and display interactive benchmarks. |
| Out of initial scope | Temporary permissions, a user-facing company generator, sign-in, and a guided tour. |

**Seeing the company as one of its employees** is an agreed part of the demonstration. It uses employee records and policies to determine the interface. The initial dataset and internal test-data scripts support repeatable demonstrations and measurements.

## Project priorities

Enterprise administration comes first, followed by visual explanations and then performance research. The first working version should prove that the engine makes correct decisions before adding a visual policy editor or interactive graph.

See [Authorization decisions and acceptance examples](docs/authorization.md) for the rules the implementation must follow.
