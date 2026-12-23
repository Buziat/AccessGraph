-- Which roles the holders of a role may give out and take away. Nobody receives the right to make administrators.
CREATE TABLE role_delegations (
    simulation_id uuid NOT NULL,
    role_id text NOT NULL,
    assignable_role_id text NOT NULL CHECK (assignable_role_id <> 'administrator'),
    PRIMARY KEY (simulation_id, role_id, assignable_role_id),
    FOREIGN KEY (simulation_id, role_id) REFERENCES roles ON DELETE CASCADE,
    FOREIGN KEY (simulation_id, assignable_role_id) REFERENCES roles ON DELETE CASCADE
);
