-- The sample company no longer has this policy. It was always off at first. Where a visitor turned it on, it stays,
-- because removing it would change what people in that company can do.
DELETE FROM policies WHERE policy_id = 'managers-bypass' AND NOT enabled;
