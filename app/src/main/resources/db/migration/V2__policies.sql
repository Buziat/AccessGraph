-- The expressions are authoritative. The dependency table is derived from them on every save,
-- in the same transaction, so finding the policies that use an attribute needs no search through JSON.

CREATE TABLE policies (
    simulation_id uuid NOT NULL REFERENCES simulations ON DELETE CASCADE,
    policy_id text NOT NULL,
    name text NOT NULL,
    kind text NOT NULL CHECK (kind IN ('requirement', 'grant')),
    enabled boolean NOT NULL,
    -- Keeps the evaluation order, and so the explanation, the same every time.
    position integer NOT NULL,
    applies jsonb NOT NULL CHECK (jsonb_typeof(applies) = 'object'),
    condition jsonb NOT NULL CHECK (jsonb_typeof(condition) = 'object'),
    PRIMARY KEY (simulation_id, policy_id),
    UNIQUE (simulation_id, position)
);

CREATE TABLE policy_attribute_dependencies (
    simulation_id uuid NOT NULL,
    policy_id text NOT NULL,
    attribute_key text NOT NULL,
    PRIMARY KEY (simulation_id, policy_id, attribute_key),
    FOREIGN KEY (simulation_id, policy_id) REFERENCES policies ON DELETE CASCADE,
    -- No cascade. An attribute that a policy uses cannot be deleted.
    FOREIGN KEY (simulation_id, attribute_key) REFERENCES user_attribute_definitions
);

CREATE INDEX policies_using_an_attribute ON policy_attribute_dependencies (simulation_id, attribute_key);
