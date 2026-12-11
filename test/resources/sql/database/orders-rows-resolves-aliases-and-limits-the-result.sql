-- @setup
CREATE TABLE t (id INT, name TEXT); INSERT INTO t VALUES (2, 'b'), (1, 'c'), (3, 'a');

-- @ascending
SELECT id FROM t ORDER BY id;

-- @descending
SELECT id FROM t ORDER BY id DESC;

-- @alias-and-limit
SELECT id + 10 AS n FROM t ORDER BY n DESC LIMIT 2;

-- @two-keys
SELECT id FROM t ORDER BY name, id DESC;

-- @ordinal
SELECT id + 10 AS n FROM t ORDER BY 1 DESC;

-- @ordinal-out-of-range
SELECT id FROM t ORDER BY 5;

-- @offset
SELECT id FROM t ORDER BY id LIMIT 1 OFFSET 1;

-- @offset-only
SELECT id FROM t ORDER BY id OFFSET 2;
