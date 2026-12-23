# Department hierarchy and direct membership

Step 7B.1 decision — Use an adjacency list. Each department stores its immediate parent. Each visitor has an independent simulation. Identifiers below are local to their simulation.

## Shared structure

| Relation | Primary key | Other fields relevant here |
| --- | --- | --- |
| simulations | simulation_id | |
| users | simulation_id, user_id | display_name |
| departments | simulation_id, department_id | name, parent_id (optional) |
| user_departments | simulation_id, user_id, department_id | Direct memberships only |

Users and departments reference their simulation. The pair (simulation_id, parent_id) references a department in the same simulation. A null parent marks a root. The membership table references users and departments using both parts of each key. Its primary key rules out duplicate direct memberships. Reject self-links and moves beneath a descendant.

## Follow parent links on demand

Start with each direct membership and follow parents to a root. Collect department IDs in a set and keep the paths for Explain mode. Resolve these memberships once per evaluation snapshot so multiple policies can reuse the result. The Java authorization engine receives the resolved facts without querying PostgreSQL.

For the expected three to six levels, short walks are a reasonable starting point. With a parent map already in memory, one direct membership takes at most one lookup per level. Measure the cost of fetching the map separately. Avoid sending a database query for every parent.

Moving an entire subtree changes one parent link after checking for cycles. This updates company data without changing the schema. A closure table would also require maintaining the affected ancestor paths. Reconsider it only if measurements justify the extra work.

## Step 11 decision: role authority reaches down

Membership reaches up and authority reaches down. Someone in Backend also belongs to Engineering. A Manager of Engineering has authority over documents owned by Backend, and a Manager of Backend has none over documents owned by Engineering.

The [company snapshot](../app/src/main/java/accessgraph/company/Company.java) supplies `resource.owner_departments`, which lists the owning department and each one above it. A policy checks whether the role's scope is in that list.

Reaching down matches how companies usually work. It costs flexibility, and one high-level assignment can cover a lot. Three points follow.

- Handle exceptions with a mandatory requirement. The sample company requires project membership for restricted documents, so a manager without it is blocked even though the manager grant matches.
- Moving a department changes who has authority over its documents. No role assignment changes, so show an administrator the effect before the move.
- Check membership against `resource.owner`, not the full list. Backend and Hardware both sit under Engineering, so comparing both full paths would let each read the other's documents.

A policy that needs less reach can compare the role's scope with `resource.owner`.

## Cache policy for a future optimization

Start without a cache shared across requests. If measurements justify caching, reuse department paths within each simulation. When a hierarchy change commits, discard the entire affected simulation's hierarchy cache. Rebuild paths on demand. Leave other simulations untouched. Subsequent evaluations must use the new hierarchy even if an earlier evaluation finishes later.

For roughly 100 departments and infrequent moves, rebuilding a few unaffected paths is an acceptable trade-off for simpler invalidation. On a direct membership change, recompute the employee's effective memberships from all remaining paths. The hierarchy itself has not changed. Never reuse a previous authorization decision based on a department alone.

## Acceptance example

| ID | Department | Parent ID |
| --- | --- | --- |
| 10 | Engineering | none |
| 11 | Software Engineering | 10 |
| 12 | Backend | 11 |
| 13 | Hardware | 10 |
| 20 | Operations | none |

Sally directly joins 12 and 13. Her effective memberships are 10, 11, 12 and 13. Move 12 under 20. Her new effective memberships are 10, 12, 13 and 20. Department 13 preserves the path to 10. The move must leave all other simulations untouched.

If memoization is added, repeat the example after populating the cache in two simulations. Check that Explain mode in the changed simulation shows 12 → 20 and 13 → 10. The other simulation must still show 12 → 11 → 10 and 13 → 10.
