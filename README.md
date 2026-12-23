# AccessGraph

AccessGraph is an access control simulator. It models how a company decides who can see, read and approve each document, and explains why.

**[Try it live](https://accessgraph.onrender.com)**. There is nothing to sign up for. It runs on a free server that sleeps when nobody is using it, so the first load can be slow.

![Sally is refused a budget. The page lists each required rule and each way to get access.](docs/images/decision.png)

## What it does

- **Shows the company as any of its employees.** Each person sees only the documents and controls that the policies allow them.
- **Explains its decisions.** Every document shows which rules were met, which were not, and what would have given access.
- **Previews changes.** Before a change is saved, it shows who would gain or lose access. Someone who may not inspect everyone's access sees only the effects on documents they can see, and is told so.
- **Handles requests and approvals.** An employee can ask for one locked document, and the request goes to someone with the authority to approve it.
- **Lets you write policies as sentences.** You fill in the blanks and see the logic that will run before confirming.
- **Keeps a history** of every change since the company was started or reset, and who made it.

The access map shows how a person reaches each document they can see.

![A map from Sally through her roles, projects and department to each document she can see.](docs/images/access-map.png)

## Try this

1. Choose **Sally** and open **Hermes Budget**. She is on the project, but only project leads may use budgets, so she is refused.
2. Select **Request access** and confirm.
3. Select **AccessGraph** at the top, choose **Bob**, the administrator, and open **Requests**. Approve Sally's request. The preview names the rule it goes past.
4. Go back to Sally. She can now read that one document, and the rule is still shown as not met, with an exception.

Every visitor gets a separate copy of the fictional company. **Edit company → Reset company** restores it. Copies that nobody opens for 30 days are deleted, or sooner if the server is full.

## How it decides

AccessGraph uses attribute-based access control (ABAC). Departments, projects, roles and records such as training are facts about a person that policies can check.

1. **Every required rule that applies must pass.** If one fails, or cannot be checked because information is missing, access is denied.
2. **At least one policy must give access.** Without one, access is denied.

There are two deliberate exceptions. An administrator can do everything. An approved request can go past specific rules so that one person can read one document, if the approver has the right to bypass them.

**Edit company** is outside the simulation, so no employee's limits apply there.

The [authorization notes](docs/authorization.md) record the main design decisions, most with the alternatives and the accepted cost.

## How it is built

| Part | Technology |
| --- | --- |
| [Authorization engine](engine/src/main/java/accessgraph/AuthorizationEngine.java) | Plain Java 21 with no runtime dependencies |
| [Application and API](app/src/main/java/accessgraph) | Spring Boot |
| [Database](app/src/main/resources/db/migration) | PostgreSQL, with policies stored as JSONB |
| [Web page](web/src) | React and TypeScript |
| Hosting | Docker on Render, database on Neon |

The engine knows nothing about the database or the web, so it can be tested and measured alone. The [demo folder](engine/demo) holds the first prototype, which exported the engine's results to an offline page.

### Use of AI

I made the main design decisions, including the access model, how missing information is treated, who approves what and when exceptions are allowed. I usually chose between alternatives that AI had laid out, and sometimes accepted its proposal, such as checking required rules before anything that gives access. AI coding agents wrote essentially all of the code, tests and documentation under my direction.

## Testing

- The engine is checked on all 81 combinations of two required rules and two grants, in both of its modes.
- The policy evaluator is compared with a separate evaluator on 20,000 random policies with missing information.
- The access map is compared with the engine's own explanations in 60 random companies.
- API tests send real requests to a running server and cover privilege escalation, lockout, hidden documents and simultaneous changes.

[Benchmarks](docs/measurements.md) with up to 1,000 synthetic policies on one computer showed that, at that size, loading the company, which includes reading and checking its policies, took about three quarters of a request. The decision itself took at most 2%. Some rules have changed since then, and the benchmarks have not been repeated.

## Limits

This is a simulation for learning, not a product. All of the data is fictional. There is no sign-in: choosing an employee does not prove who you are, and anyone can act as the administrator of their own copy.

To keep the free server usable, a company can hold at most 40 people, 60 documents, 60 policies, 20 facts and 1,000 changes.

## Run it yourself

You need JDK 21, Node.js 24 (or 22.13 and later in version 22) and PostgreSQL 15 or later. Create a role named `accessgraph` that owns two databases, `accessgraph` and `accessgraph_test`. Put its password in a file named `local.properties` in this folder. Git ignores that file.

```properties
spring.datasource.password=your-password
```

Then run the following from this folder. On Windows, use `.\mvnw.cmd` instead of `./mvnw`.

```sh
cd web
npm ci
npm test
npm run build
cd ..
./mvnw verify
java -jar app/target/app-0.1.0.jar
```

The page and the API are then at http://localhost:8080, for this computer only. To work on the page, keep the application running and use `npm run dev` in the web folder.

<details>
<summary>API reference</summary>

Start a simulation, then use its id in every other request. The `View-As` header names the employee you are acting as, or `visitor` to edit the company from outside.

| Request under `/api/simulations` | Purpose |
| --- | --- |
| `POST` with nothing after the address | Start a new simulation |
| `POST /{id}/reset` | Restore the original company |
| `GET /{id}/people` | List the employees |
| `GET /{id}/chart` | Show the departments, projects and people for the first page |
| `GET /{id}/profile` | Show what the company records about this person |
| `GET /{id}/permissions` | List what this person can administer |
| `GET /{id}/documents` | List the documents this person can see, and whether each action is allowed |
| `POST /{id}/decisions` | Explain one decision |
| `GET /{id}/map/{employee}` | Show how this person reaches each document they can see |
| `GET /{id}/administration` | Load what this person needs for the changes they may make |
| `GET /{id}/access` | Show everyone's roles, rights and access |
| `GET /{id}/history` | List every change and who made it |
| `POST /{id}/changes/preview` | Show who would gain or lose access |
| `POST /{id}/changes` | Make a change, using the token from its preview |

A refused change returns 403 with the explanation, and an invalid one returns 400. A change that has to wait for another, such as removing a department's only manager, returns 409 and says what to do first. A confirmation also returns 409, and saves nothing, if the effects no longer match the preview. A hidden document gets the same answer as one that does not exist.

</details>

## Design notes

- [Authorization decisions](docs/authorization.md)
- [Data model](docs/data-model.md)
- [Department hierarchy](docs/department-model.md)
- [Attributes](docs/attribute-model.md)
- [Policies](docs/policy-model.md)
- [Measurements](docs/measurements.md)
