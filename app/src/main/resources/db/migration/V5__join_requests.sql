-- Someone was proposed for a department or project, and the person in charge of it has not answered yet.
-- An answered request is deleted.
CREATE TABLE join_requests (
    simulation_id uuid NOT NULL,
    user_id text NOT NULL,
    department_id text,
    project_id text,
    requested_by text NOT NULL,
    FOREIGN KEY (simulation_id, user_id) REFERENCES users ON DELETE CASCADE,
    FOREIGN KEY (simulation_id, requested_by) REFERENCES users ON DELETE CASCADE,
    FOREIGN KEY (simulation_id, department_id) REFERENCES departments,
    FOREIGN KEY (simulation_id, project_id) REFERENCES projects,
    CONSTRAINT request_names_one_place CHECK (num_nonnulls(department_id, project_id) = 1),
    UNIQUE NULLS NOT DISTINCT (simulation_id, user_id, department_id, project_id)
);
