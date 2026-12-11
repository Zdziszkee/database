-- @unknown-in-projection
SELECT missing;

-- @unknown-in-where
SELECT 1 WHERE missing = 1;

-- @unknown-qualified
SELECT t.missing;

-- @unknown-in-group-by
SELECT 1 GROUP BY missing;

-- @unknown-in-order-by
SELECT 1 AS one ORDER BY missing;

-- @unknown-with-limit-zero
SELECT missing LIMIT 0;
