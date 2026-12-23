# Policy storage and validation

## Step 7B.3 decisions

Store policy expressions as JSONB. Keep an automatically derived relational index of references for dependency review. The JSONB is authoritative. The policy model has no fixed nesting depth. Reject empty logical groups when saving a policy, including a disabled policy. An editor can show unfinished work while the administrator edits.

The [expression evaluator](../engine/src/main/java/accessgraph/Expression.java) runs policy conditions held as a tree of data. JSONB storage, dependency extraction and validation against attribute definitions await the database work.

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

## Proposed relational keys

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
