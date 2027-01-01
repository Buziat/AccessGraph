# Conceptual data model

![Entities and relationship counts in one simulation](conceptual-erd.svg)

Each simulation contains its own fictional company. Each relationship stays within that simulation, even when two visitors see the same employee names. The diagram shows conceptual relationships. We will choose tables and keys in the logical model.

## Decisions

| Relationship | Meaning |
| --- | --- |
| User and department | A user can belong to zero or more departments. A department can include many users. No membership has primary status. |
| User and project | A user can join zero or more projects. A project can include many users. Project membership is independent of department membership. |
| Project and department | A project can be run by one department, or by none. People from other departments can still join. This decides who sees that the project’s documents exist, and does not let anyone read them. Added in Step 15, after the diagram. |
| Request | A user can wait to join a department or project, or to receive a role. A request remembers who asked. It is deleted when answered, and gives no access. Added in Steps 19 and 20, after the diagram. |
| History entry | Records one effect of one change, who made it, who had asked and who was replaced. It copies names and refers to nothing, so it survives deletions. Added in Step 20, after the diagram. |
| User and role | A user can hold several roles. Each assignment connects one user and one role to exactly one scope, either the company, a specific department or a specific project. |
| Right to give out a role | A person can be trusted to give out any number of roles, which is separate from holding them. The administrator role is never one of them. Added in Step 20, after the diagram. |
| Resource and owner | Every resource has exactly one owner within the simulation. The owner may be a user, department or project. Ownership supplies a fact to policies and does not grant access by itself. A resource can still be shared across projects. |
| Resource and project | A resource can belong to zero or more projects. A project can contain many resources. The employee handbook can exist outside any project. |
| Policy and resource | A policy can target resources by attributes or by explicit links. Multiple policies may apply to a resource. Default policies should be editable. |
| Department and parent | A department has zero or one parent and any number of children. Multiple roots are possible. Reject cycles, including a department becoming its own parent. |

## Department membership

Working choice for version one: automatic upward inheritance. A department membership check uses the union of a user's direct departments and their ancestors. Membership does not spread to descendants or siblings. This rule applies to both mandatory requirements and permission grants. It does not copy role assignments, project memberships or ownership.

Sally joins Backend under Software Engineering under Engineering. Explain mode can show the path Backend → Software Engineering → Engineering when an Engineering policy matches. If Sally also joins Hardware under Engineering, removing Backend leaves her Engineering membership intact through Hardware.

## Example for review

Sally belongs to Engineering and Finance. She is a Software Engineer across the company, leads Banana and contributes to Hermes. Her lead assignment contains both the role and its scope. Evaluating a request for Hermes must preserve that pairing.

Assume that mandatory checks pass and the only grant permits a lead to approve documents for a project they lead.

| Request | Expected result |
| --- | --- |
| Approve a Banana document for Banana | Permit under the Banana role assignment. |
| Approve a Hermes document for Hermes | Deny. No Hermes lead assignment exists. |
| Approve a shared document specifically for Hermes | Deny. The Banana assignment does not grant approval on behalf of Hermes. |
| Approve a shared document globally | A future policy must specify whether one or all projects must approve. Association with two projects alone does not settle this question. |

## Draft interpretations

- Treat default policies as editable rules that select matching resources dynamically. An explicit link makes a policy relevant. Its conditions still apply. Evaluate each policy once even when both targeting methods select it. Retain all applicable mandatory checks.
- A request concerns one user, resource and action. An audit event can reference a request or describe an unrelated change. The diagram assumes each policy has at least one condition. These supporting relationships are preliminary.

## Logical model

The [department model](department-model.md) stores each department’s immediate parent and each user’s direct memberships. The application derives inherited memberships from those links.

The [attribute model](attribute-model.md) stores employee attributes in JSONB and resource attributes in fixed columns. Administrators can define six employee attribute types per simulation. Changes to a type and deletions require a review of affected values and policies.

The [policy model](policy-model.md) stores expressions as JSONB and derives relational dependencies for change review.

## Physical model

The [first migration](../app/src/main/resources/db/migration/V1__company.sql) creates the tables for one company per simulation. Flyway applies numbered migrations in order. Never edit a migration after it has run anywhere that matters. Add a new one.

- Every key starts with the simulation, so a foreign key cannot point into another visitor's company.
- A resource has three optional owner columns and a check that exactly one is filled. Each column is a real foreign key, which a single owner column with a type could not be.
- A role assignment refers to a role's id. Renaming a role does not affect policies.
- The database refuses to delete a department, project or role that is in use. Deleting a simulation removes resources first, then users, then the rest. Resetting one replaces what belongs to it and keeps its own row, so a page that is open never finds the company missing.
- A policy written as a sentence also stores the sentence. Its name is made from that whenever the company is loaded.
- Java decides which exceptions and requests a change ends, and the database saves the result. The rule exists once.

## Consistency under concurrent changes

**Loading.** A company comes from several queries. At PostgreSQL's default level, each query can see a different moment, so a load could combine old departments with new employees. Loads run at repeatable read, where every query sees the same moment.

**Moving a department.** Two moves can each be valid alone and form a cycle together, such as Sales under Operations and Operations under Sales. A move locks its simulation row before checking. The second move waits, then checks against the first one's result. Moves in different simulations do not wait for each other.

Removing either protection makes its test fail.
