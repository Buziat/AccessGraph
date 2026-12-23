-- One person may read one document, whatever their memberships and roles say.
CREATE TABLE exceptions (
    simulation_id uuid NOT NULL,
    user_id text NOT NULL,
    resource_id text NOT NULL,
    PRIMARY KEY (simulation_id, user_id, resource_id),
    FOREIGN KEY (simulation_id, user_id) REFERENCES users ON DELETE CASCADE,
    FOREIGN KEY (simulation_id, resource_id) REFERENCES resources ON DELETE CASCADE
);

-- The required rules that the approver let them past. Every other required rule still applies.
CREATE TABLE exception_rules (
    simulation_id uuid NOT NULL,
    user_id text NOT NULL,
    resource_id text NOT NULL,
    policy_id text NOT NULL,
    PRIMARY KEY (simulation_id, user_id, resource_id, policy_id),
    FOREIGN KEY (simulation_id, user_id, resource_id) REFERENCES exceptions ON DELETE CASCADE,
    FOREIGN KEY (simulation_id, policy_id) REFERENCES policies ON DELETE CASCADE
);

-- A request can now also be about reading one document.
ALTER TABLE pending_requests ADD COLUMN resource_id text;
ALTER TABLE pending_requests ADD FOREIGN KEY (simulation_id, resource_id) REFERENCES resources ON DELETE CASCADE;
ALTER TABLE pending_requests DROP CONSTRAINT request_names_one_thing;
ALTER TABLE pending_requests ADD CONSTRAINT request_names_one_thing CHECK (
    CASE WHEN resource_id IS NOT NULL THEN num_nonnulls(role_id, department_id, project_id) = 0
    ELSE num_nonnulls(department_id, project_id) = 1 OR (role_id IS NOT NULL AND num_nonnulls(department_id, project_id) = 0) END);
ALTER TABLE pending_requests DROP CONSTRAINT pending_requests_simulation_id_user_id_role_id_department_i_key;
ALTER TABLE pending_requests ADD CONSTRAINT request_is_made_once
    UNIQUE NULLS NOT DISTINCT (simulation_id, user_id, role_id, department_id, project_id, resource_id);
