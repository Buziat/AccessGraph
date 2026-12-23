# AccessGraph

AccessGraph is a simulator for enterprise access management in development. A visitor will select an employee from a fictional company, see what that employee can do, and explore why individual requests succeed or fail.

**Status** — The [Java engine](engine/src/main/java/accessgraph/AuthorizationEngine.java) combines requirements and grants and reports a trace in Standard and Explain modes. The Apollo demo uses three Java rules and one fixed read request. Its offline page lets you select any of 24 precomputed traces. The [expression evaluator](engine/src/main/java/accessgraph/Expression.java) runs policy conditions stored as data, including nested AND, OR and NOT groups. A [fictional company](app/src/main/java/accessgraph/company/SampleCompany.java) runs real requests through default policies in memory. The database, API and React application remain to be built.

## Run the first prototype

Open AccessGraph-Apollo.html beside this project folder. The exported page works offline. To regenerate it with JDK 21, run the following in PowerShell from the AccessGraph directory with java and javac on PATH.

```powershell
javac --release 21 -d build engine/src/main/java/accessgraph/*.java engine/src/test/java/accessgraph/*.java engine/demo/ApolloDemo.java app/src/main/java/accessgraph/company/*.java app/src/test/java/accessgraph/company/*.java
java -cp build accessgraph.EngineTest
java -cp build accessgraph.ExpressionTest
java -cp build accessgraph.company.CompanyTest
java -cp build accessgraph.company.SampleCompany
java -cp build accessgraph.ApolloDemo engine/demo/apollo.template.html ../AccessGraph-Apollo.html
```

The [tests](engine/src/test/java/accessgraph/EngineTest.java) enumerate all 81 truth combinations of two applicable requirements and two applicable grants in each mode. Separate checks cover unknown targets, inapplicable policies, default denial, evaluation order and skipped conditions.

The [expression tests](engine/src/test/java/accessgraph/ExpressionTest.java) check 20,000 random policies with missing fields. For each one, a separate two-valued evaluator fills the gaps in every possible way. The real evaluator must return true or false when all versions agree and unknown when they do not.

The [company tests](app/src/test/java/accessgraph/company/CompanyTest.java) cover department moves, restricted documents, project roles and invalid data. They also compare 19,200 decisions in random department hierarchies with a separate search. SampleCompany prints decisions before and after a department moves.

## Design notes

The [conceptual model](docs/data-model.md) defines ownership and department inheritance. The [department model](docs/department-model.md) uses an adjacency list. The [attribute model](docs/attribute-model.md) uses JSONB for employee attributes and fixed columns for resources. The [policy model](docs/policy-model.md) pairs JSONB expressions with relational dependency tracking.

## Backend architecture

Deploy the Java backend as one application. Organize it into modules by responsibility. Modules communicate through explicit Java interfaces within the same process.

The authorization engine is a plain Java module. The application gathers the current facts and policies for one simulation, calls the engine and handles any database updates or audit records. The engine can run in unit tests and benchmarks without a database or web server.

## Platform and hosting

Develop locally at no hosting cost. The React frontend uses TypeScript to display the simulated company and send requests to the Java backend. Java code evaluates policies, enforces simulated actions and manages the data. The browser application and backend can be deployed together as one service.

Run PostgreSQL and performance benchmarks locally. For a future public demo, target $0 in recurring costs with a small fictional dataset, free managed hosting and a provider-supplied address. Prefer plans that pause at usage limits. Leave provider selection and any paid upgrade for a separate decision.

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

**View As** is an agreed part of the demonstration. It uses employee records and policies to determine the interface. The initial dataset and internal test-data scripts support repeatable demonstrations and measurements.

## Project priorities

Enterprise administration comes first, followed by visual explanations and then performance research. The first working version should prove that the engine makes correct decisions before adding a visual policy editor or interactive graph.

See [Authorization decisions and acceptance examples](docs/authorization.md) for the rules the implementation must follow.
