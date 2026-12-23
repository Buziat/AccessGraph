-- Every key starts with simulation_id, so a row can only reference rows in its own simulation.
-- A department, project or role that is still in use cannot be deleted, so nothing disappears silently.

CREATE TABLE simulations (
    simulation_id uuid PRIMARY KEY,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE departments (
    simulation_id uuid NOT NULL REFERENCES simulations ON DELETE CASCADE,
    department_id text NOT NULL,
    name text NOT NULL,
    parent_id text,
    PRIMARY KEY (simulation_id, department_id),
    FOREIGN KEY (simulation_id, parent_id) REFERENCES departments,
    -- Longer cycles are rejected by the application while it holds a lock on the simulation.
    CONSTRAINT department_is_not_its_own_parent CHECK (parent_id <> department_id)
);

CREATE TABLE projects (
    simulation_id uuid NOT NULL REFERENCES simulations ON DELETE CASCADE,
    project_id text NOT NULL,
    name text NOT NULL,
    PRIMARY KEY (simulation_id, project_id)
);

CREATE TABLE roles (
    simulation_id uuid NOT NULL REFERENCES simulations ON DELETE CASCADE,
    role_id text NOT NULL,
    name text NOT NULL,
    PRIMARY KEY (simulation_id, role_id)
);

CREATE TABLE user_attribute_definitions (
    simulation_id uuid NOT NULL REFERENCES simulations ON DELETE CASCADE,
    attribute_key text NOT NULL,
    label text NOT NULL,
    value_type text NOT NULL
        CHECK (value_type IN ('boolean', 'string', 'number', 'date', 'enumeration', 'list')),
    item_type text CHECK (item_type IN ('boolean', 'string', 'number', 'date', 'enumeration')),
    options text[] NOT NULL DEFAULT '{}',
    PRIMARY KEY (simulation_id, attribute_key),
    CONSTRAINT only_lists_have_an_item_type CHECK ((value_type = 'list') = (item_type IS NOT NULL)),
    CONSTRAINT only_enumerations_have_options
        CHECK ((coalesce(item_type, value_type) = 'enumeration') = (cardinality(options) > 0))
);

CREATE TABLE users (
    simulation_id uuid NOT NULL REFERENCES simulations ON DELETE CASCADE,
    user_id text NOT NULL,
    display_name text NOT NULL,
    attributes jsonb NOT NULL DEFAULT '{}' CHECK (jsonb_typeof(attributes) = 'object'),
    PRIMARY KEY (simulation_id, user_id)
);

CREATE TABLE user_departments (
    simulation_id uuid NOT NULL,
    user_id text NOT NULL,
    department_id text NOT NULL,
    PRIMARY KEY (simulation_id, user_id, department_id),
    FOREIGN KEY (simulation_id, user_id) REFERENCES users ON DELETE CASCADE,
    FOREIGN KEY (simulation_id, department_id) REFERENCES departments
);

CREATE TABLE user_projects (
    simulation_id uuid NOT NULL,
    user_id text NOT NULL,
    project_id text NOT NULL,
    PRIMARY KEY (simulation_id, user_id, project_id),
    FOREIGN KEY (simulation_id, user_id) REFERENCES users ON DELETE CASCADE,
    FOREIGN KEY (simulation_id, project_id) REFERENCES projects
);

-- A role with neither a department nor a project applies to the whole company.
CREATE TABLE role_assignments (
    assignment_id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    simulation_id uuid NOT NULL,
    user_id text NOT NULL,
    role_id text NOT NULL,
    department_id text,
    project_id text,
    FOREIGN KEY (simulation_id, user_id) REFERENCES users ON DELETE CASCADE,
    FOREIGN KEY (simulation_id, role_id) REFERENCES roles,
    FOREIGN KEY (simulation_id, department_id) REFERENCES departments,
    FOREIGN KEY (simulation_id, project_id) REFERENCES projects,
    CONSTRAINT role_has_one_scope CHECK (num_nonnulls(department_id, project_id) <= 1),
    UNIQUE NULLS NOT DISTINCT (simulation_id, user_id, role_id, department_id, project_id)
);

CREATE TABLE resources (
    simulation_id uuid NOT NULL REFERENCES simulations ON DELETE CASCADE,
    resource_id text NOT NULL,
    name text NOT NULL,
    resource_type text NOT NULL,
    sensitivity text NOT NULL CHECK (sensitivity IN ('public', 'internal', 'restricted')),
    owner_user_id text,
    owner_department_id text,
    owner_project_id text,
    PRIMARY KEY (simulation_id, resource_id),
    FOREIGN KEY (simulation_id, owner_user_id) REFERENCES users,
    FOREIGN KEY (simulation_id, owner_department_id) REFERENCES departments,
    FOREIGN KEY (simulation_id, owner_project_id) REFERENCES projects,
    CONSTRAINT resource_has_exactly_one_owner
        CHECK (num_nonnulls(owner_user_id, owner_department_id, owner_project_id) = 1)
);

CREATE TABLE resource_projects (
    simulation_id uuid NOT NULL,
    resource_id text NOT NULL,
    project_id text NOT NULL,
    PRIMARY KEY (simulation_id, resource_id, project_id),
    FOREIGN KEY (simulation_id, resource_id) REFERENCES resources ON DELETE CASCADE,
    FOREIGN KEY (simulation_id, project_id) REFERENCES projects
);
