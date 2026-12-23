-- The people besides administrators who may record a fact about anyone, such as a security clearance.
CREATE TABLE fact_recorders (
    simulation_id uuid NOT NULL,
    user_id text NOT NULL,
    attribute_key text NOT NULL,
    PRIMARY KEY (simulation_id, user_id, attribute_key),
    FOREIGN KEY (simulation_id, user_id) REFERENCES users ON DELETE CASCADE,
    FOREIGN KEY (simulation_id, attribute_key) REFERENCES user_attribute_definitions ON DELETE CASCADE
);

-- Human Resources could record every fact, which was only training until now. New facts must not go to them by themselves.
UPDATE policies SET applies = '{"type": "and", "conditions": [
        {"type": "compare", "left": {"attribute": "request.action"}, "operator": "in", "right": {"value": ["edit_attributes"]}},
        {"type": "compare", "left": {"attribute": "request.fact"}, "operator": "equal", "right": {"value": "training_completed"}}]}'
    WHERE policy_id = 'hr-attributes' AND applies =
        '{"type": "compare", "left": {"attribute": "request.action"}, "operator": "in", "right": {"value": ["edit_attributes"]}}';

INSERT INTO policies (simulation_id, policy_id, name, kind, enabled, position, applies, condition)
    SELECT simulation_id, 'fact-recorders', 'People record the facts they were chosen for', 'grant', true,
        (SELECT max(position) + 1 FROM policies p WHERE p.simulation_id = policies.simulation_id),
        '{"type": "compare", "left": {"attribute": "request.action"}, "operator": "in", "right": {"value": ["edit_attributes"]}}',
        '{"type": "compare", "left": {"attribute": "user.id"}, "operator": "in", "right": {"attribute": "request.recorders"}}'
    FROM policies WHERE policy_id = 'hr-attributes';
