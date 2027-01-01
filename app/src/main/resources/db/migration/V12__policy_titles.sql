-- What a policy's name is made from, so that it can follow a rename. Empty for a name that someone wrote. Those stay as they are.
ALTER TABLE policies ADD COLUMN title jsonb;

-- Was one text with commas. Old entries keep that text as a single name, because a name can contain a comma too.
ALTER TABLE history ALTER COLUMN stepped_in_for TYPE text[] USING CASE WHEN stepped_in_for IS NOT NULL THEN ARRAY[stepped_in_for] END;
