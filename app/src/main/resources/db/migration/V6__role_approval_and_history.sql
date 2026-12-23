-- The right to give out a role now belongs to a person, who can pass it on.
CREATE TABLE role_givers (
    simulation_id uuid NOT NULL,
    user_id text NOT NULL,
    role_id text NOT NULL CHECK (role_id <> 'administrator'),
    PRIMARY KEY (simulation_id, user_id, role_id),
    FOREIGN KEY (simulation_id, user_id) REFERENCES users ON DELETE CASCADE,
    FOREIGN KEY (simulation_id, role_id) REFERENCES roles
);
DROP TABLE role_delegations;

-- A request is about joining a place, or about a role when it names one.
CREATE TABLE pending_requests (
    simulation_id uuid NOT NULL,
    user_id text NOT NULL,
    role_id text,
    department_id text,
    project_id text,
    requested_by text NOT NULL,
    FOREIGN KEY (simulation_id, user_id) REFERENCES users ON DELETE CASCADE,
    FOREIGN KEY (simulation_id, requested_by) REFERENCES users ON DELETE CASCADE,
    FOREIGN KEY (simulation_id, role_id) REFERENCES roles,
    FOREIGN KEY (simulation_id, department_id) REFERENCES departments,
    FOREIGN KEY (simulation_id, project_id) REFERENCES projects,
    CONSTRAINT request_names_one_thing CHECK (num_nonnulls(department_id, project_id) = 1
        OR (role_id IS NOT NULL AND num_nonnulls(department_id, project_id) = 0)),
    UNIQUE NULLS NOT DISTINCT (simulation_id, user_id, role_id, department_id, project_id)
);
INSERT INTO pending_requests (simulation_id, user_id, department_id, project_id, requested_by)
    SELECT simulation_id, user_id, department_id, project_id, requested_by FROM join_requests;
DROP TABLE join_requests;

-- What happened, in order. Names are copied and nothing is a foreign key, so an entry outlives what it mentions.
CREATE TABLE history (
    event_id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    simulation_id uuid NOT NULL REFERENCES simulations ON DELETE CASCADE,
    happened_at timestamptz NOT NULL DEFAULT now(),
    actor_id text NOT NULL,
    actor_name text NOT NULL,
    asked_by_id text,
    asked_by_name text,
    -- Whose answer it normally was, when someone higher up or an administrator answered instead.
    stepped_in_for text,
    kind text NOT NULL CHECK (kind IN ('role_given', 'role_taken', 'right_given', 'right_taken', 'other')),
    description text NOT NULL,
    subject_id text,
    role_id text,
    department_id text,
    project_id text
);
CREATE INDEX history_of_a_simulation ON history (simulation_id, event_id);
