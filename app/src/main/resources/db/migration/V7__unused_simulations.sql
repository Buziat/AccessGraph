-- Lets a public server delete companies that nobody has opened for a while.
ALTER TABLE simulations ADD COLUMN last_used_at timestamptz NOT NULL DEFAULT now();
CREATE INDEX simulations_by_last_use ON simulations (last_used_at);
