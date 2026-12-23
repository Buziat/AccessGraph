# Policy storage and validation

## Step 7B.3 decisions

Store policy expressions as JSONB. Keep an automatically derived relational index of references for dependency review. The JSONB is authoritative. The policy model has no fixed nesting depth. Reject empty logical groups when saving a policy, including a disabled policy. An editor can show unfinished work while the administrator edits.

The [expression evaluator](../engine/src/main/java/accessgraph/Expression.java) runs policy conditions held as a tree of data. The application stores them as JSONB, checks them on every save and derives the dependency index.

## Step 9 decisions: missing information

Every comparison is true, false or unknown.

| Situation | Result | Reason |
| --- | --- | --- |
| One part of a group is unknown | Unknown only if it could change the group's result. False decides an AND and true decides an OR. | An irrelevant gap should not block someone. |
| NOT applied to unknown | Unknown | A missing record cannot become permission. |
| "Every item" over an empty list | Unknown, reported as an empty list | Neither the rule nor its opposite can grant access from an empty list. |
| "Any item" over an empty list, or asking whether a list has items | False | No item matches. A policy can ask whether someone has any certification at all. |
| Values of different types, or ordering applied to text | Unknown, reported as a type mismatch | Saving should reject these. If one gets through, it cannot grant access. |

The accepted cost of the first rule is that a policy can pass while some data is missing. Explain mode evaluates every condition, so it still shows the gap.

Each condition is judged alone. "A or not A" is therefore unknown when A is missing, although it would be true either way.

The rules for "any" and "every" differ on an empty list. "No certification is expired" is true for someone with none, while "every certification is unexpired" is unknown. A grant that needs at least one certification must also check that the list has items. The policy builder should point this out when a rule negates "any".

## Step 10 decision: scoped roles

A role assignment keeps its role, scope type and scope together as one record. "Any item" and "every item" apply a whole condition to one record at a time. A project lead rule reads as follows.

> Any role assignment where role = Lead AND scope type = project AND scope = the request's project

Keeping separate lists of roles and projects would let Sally, who leads Banana and contributes to Hermes, approve Hermes documents. Checking the scope type prevents a department from matching a project with the same identifier. One rule covers every current and future project. Role and project membership can also be checked alone.

The accepted cost is a more complex evaluator, policy builder and explanation. Explain mode reports a result for each assignment, so an administrator can see which one matched.

| Alternative | Why it was not chosen |
| --- | --- |
| Java works out the relevant roles before evaluation | Policies are shorter, but the scope rule is hidden from the administrator. |
| Combined labels such as Lead:Banana | Each project needs its own policy, and a policy cannot refer to leads in general. |

The caller supplies the project in a request. The application rejects a project that the document does not belong to. Otherwise a Banana lead could approve a Hermes document by claiming to act for Banana.

The operator IN tests whether a list contains a value, such as whether an assignment's project is among a document's projects. Records in lists come from relational tables. Custom employee attributes still allow lists of single values only. A list check inside another list check multiplies the work, so include it in the resource limits set before public hosting.
## Step 13: storing and checking policies

A condition is JSON in which every part names its type. This one means "training is complete".

```json
{"type": "compare", "left": {"attribute": "user.custom.training_completed"}, "operator": "equal", "right": {"value": true}}
```

Groups use `and`, `or` and `not`. List checks use `any_item`, `every_item` and `has_items`. A date is written as `{"date": "2027-01-05"}`, because JSON would otherwise return it as text.

Reading is strict, so an unexpected field is an error. Saving then checks every branch of the target and the condition, including parts that evaluation would skip and policies that are disabled. It rejects unknown attributes, comparisons between different types, ordering of values that have no order, and values that are not an option of an enumeration. The error names the exact place.

**Why the check matters.** Suppose a requirement targets documents whose sensitivity is "restrcted". It would never apply, and access it should block would be allowed with no error. A typo in a grant only denies access, which someone would notice.

**Known gap.** The check does not know which roles, departments and projects exist, so a misspelled role id is accepted and never matches. A policy written as a sentence cannot have this problem, because its blanks are choices and the server checks them again. It remains for logic sent directly to the API. The confirmation then says that the role does not exist.

Policies can be nested 200 levels deep. The logic has no limit, but JSON parsers do. Saving reports the limit and never shortens a policy.

## Relational keys

| Table | Primary key | Purpose |
| --- | --- | --- |
| policies | simulation_id, policy_id | Store name, kind, enabled state, applicability and condition expressions. |
| policy_attribute_dependencies | simulation_id, policy_id, attribute_key | Locate policies using a custom employee attribute. |

Use composite foreign keys to the policy and employee attribute definition within the same simulation. Index dependencies by simulation and attribute for lookup. Keep explicit resource links relational. Reject deletion of a referenced field until the administrator resolves every dependency. Disabled policies still count.

## Keeping the index accurate

Use a single write path for creates, edits, imports and migrations. Validate each expression, scan all branches of the applicability and condition trees, and inspect both sides of every comparison. Replace the policy's dependency rows in the same transaction as the JSONB update. Roll back both on failure. Never accept an independently edited dependency list. Foreign keys alone cannot detect a reference omitted from the index.

Store one row per distinct attribute per policy. During migration review, traverse the affected policies to show every occurrence. For example, two branches using training_completed produce one dependency row and two locations to review. Removing one branch leaves the row intact. Removing the last reference removes that row.

## Expression structure

AND and OR require at least one child. NOT requires exactly one. Removing the last child leaves an invalid group. Show the error at the group and keep the prior saved rule unchanged. Never silently delete the group or supply a truth value.

There is no product-defined maximum number of nested groups. Use explicit traversal stacks for deep inputs. Parser, storage, memory and processing limits still apply. Report unsupported input before saving and never truncate an expression. Before public hosting, test deep and wide trees separately and document practical limits.

## Acceptance checks for persistence

- Compare the derived references to a full traversal after create, edit and import.
- Check both operands, disabled policies, duplicate occurrences and identical field names in different simulations.
- Reject empty groups and malformed NOT expressions, including in branches that evaluation would skip.
- Force a validation failure during migration. Verify that the old rule and its dependencies remain intact.
