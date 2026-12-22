# Conceptual data model

![Entities and relationship counts in one simulation](conceptual-erd.svg)

Each simulation contains its own fictional company. Each relationship stays within that simulation, even when two visitors see the same employee names. The diagram shows conceptual relationships. We will choose tables and keys in the logical model.

## Decisions

| Relationship | Meaning |
| --- | --- |
| User and department | A user can belong to zero or more departments. A department can include many users. No membership has primary status. |
| User and project | A user can join zero or more projects. A project can include many users. Project membership is independent of department membership. |
| User and role | A user can hold several roles. Each assignment connects one user and one role to exactly one scope, either the company, a specific department or a specific project. |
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
