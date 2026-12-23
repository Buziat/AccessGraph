# Employee and resource attributes

## Step 7B.2 decisions

Store employee attributes in a PostgreSQL JSONB object. Administrators can add employee attributes through the interface. Use ordinary typed columns for resource attributes in the first version. Adding another resource field will require a schema change.

Keep identifiers, department memberships, project memberships, ownership and role assignments relational. A custom attribute cannot redefine a relationship. For example, the engine derives department membership from the selected simulation's hierarchy.

## Proposed logical model

| Table | Primary key | Fields relevant to this decision |
| --- | --- | --- |
| users | simulation_id, user_id | display_name, attributes |
| user_attribute_definitions | simulation_id, attribute_key | label, value_type |
| resources | simulation_id, resource_id | name, resource_type, sensitivity |

Each table references its simulation. A definition describes a field for all employees in that simulation. Values remain in the employee's JSONB object. The key is stable, so a display label can change without breaking a saved policy. A policy referencing a custom field uses the same definition as the employee editor.

## Supported types and proposed representations

| Type | Example value | Validation |
| --- | --- | --- |
| Boolean | `false` | Accept only a JSON Boolean. |
| String | `"Engineering"` | Preserve text without converting it to a number or Boolean. |
| Number | `5000` | Accept a JSON number. |
| Date | `"2027-01-05"` | Require a real calendar date in YYYY-MM-DD format. |
| Enumeration | `"advanced"` | Require a stable option key belonging to this definition in this simulation. |
| List | `["advanced", "instructor"]` | Proposed for version one: one declared element type per list, drawn from the five scalar types above. Validate each item. Distinguish an empty list from an absent field. |

## Three layers of validation

1. React selects the input using the definition and gives immediate field-level feedback.
2. Java validates creation, update, import and migration against the definitions in the current simulation. Reject unknown keys and incorrect types.
3. PostgreSQL requires a non-null JSON object and validates dynamic fields with triggers on inserts and updates. Changing a definition must also validate affected values and policy references. A trigger on employees alone would miss edits to a definition.

Use shared input and expected-result examples for Java and PostgreSQL so their validation rules stay consistent. Include an invalid calendar date, a removed enum option, a mixed-type list and the same key defined differently in two simulations.

| Employee input for a Boolean field | Expected behavior |
| --- | --- |
| true or false | Accept the Boolean, including an explicit false. |
| Text such as "true" or number 1 | Reject and identify the field and expected type. |
| Explicit JSON null | Reject. Use an omitted key to represent unknown information. |
| Key absent from the stored object | Preserve the missing state. A mandatory rule requiring this fact is indeterminate. |

An employee may exist without a recorded certification. A policy can still require that certification for a particular action. When editing a record, distinguish leaving a field unchanged from explicitly clearing the value.

## Controlled changes and deletion

Step 26 built a smaller version of this plan. A fact's type cannot change. Removing a fact is refused while an active policy uses it, and discards its records after a preview. There are no bulk mappings or replacement fields. [Section 15](authorization.md#15-each-fact-has-its-own-recorders) describes the behavior. The rest of this section is the original plan.

Type changes and deletions start with a dependency review. The administrator chooses what to do with each affected value and policy reference. No automatic conversion or silent cascade.

1. Preview affected employee records, including distinct values and counts. List each affected policy, its status and every condition that references the field, including nested groups. Include disabled policies. Scope the preview to the current simulation.
2. Offer bulk mappings for identical values, individual overrides and a way to clear an unknown value explicitly. A deletion can move a value to a compatible replacement field or discard it with confirmation. Show conflicts with existing replacement values.
3. For each affected policy, allow the administrator to revise the condition, replace its field or explicitly retire the policy from live evaluation. Show any change to the rule's meaning. An unresolved reference blocks completion. Preserve historical audit entries.
4. Show a final preview. Recheck dependencies before applying the plan. If records or rules changed during review, request an updated review. Canceling leaves the original state intact.
5. Apply the reviewed definitions, values, policies and audit entry in one transaction. Validate against the destination definitions and roll back on failure. Never expose a mixture of old and new data to the engine.

### Acceptance example

Changing a training flag into a level cannot reveal whether a trained employee was a beginner or an expert. Never infer a level from `true`. If the administrator explicitly clears an unverified value, a mandatory check for that level becomes indeterminate. A known `false` and an absent record remain distinct unless an administrator explicitly maps them together.

To delete the field, require a resolution for every employee value and policy reference. Test cancellation, stale previews, rollback after a failed write, and an unrelated simulation with the same field key.
