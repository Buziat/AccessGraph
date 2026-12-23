-- Companies made before this were all copies of the sample. New ones always say their name.
ALTER TABLE simulations ADD COLUMN name text NOT NULL DEFAULT 'Buziat Industries' CHECK (length(name) BETWEEN 1 AND 100);
ALTER TABLE simulations ALTER COLUMN name DROP DEFAULT;
