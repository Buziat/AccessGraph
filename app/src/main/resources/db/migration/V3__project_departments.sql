-- The department that runs a project. Optional, because some projects belong to no single department.
ALTER TABLE projects
    ADD COLUMN department_id text,
    ADD FOREIGN KEY (simulation_id, department_id) REFERENCES departments;
