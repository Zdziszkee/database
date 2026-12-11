-- @setup
CREATE TABLE t (id INT, name TEXT);
INSERT INTO t VALUES (1, 'a'), (2, 'b'), (3, 'c');

-- @simple
WITH x AS (SELECT id FROM t WHERE id > 1) SELECT id FROM x ORDER BY id;

-- @chained
WITH x AS (SELECT id FROM t WHERE id > 1), y AS (SELECT id FROM x WHERE id > 2) SELECT id FROM y;

-- @columns
WITH x (a) AS (SELECT id FROM t) SELECT a FROM x ORDER BY a;

-- @shadow
WITH t AS (SELECT 1 AS id) SELECT id FROM t;

-- @in-subquery
SELECT id FROM t WHERE id IN (WITH x AS (SELECT 2 AS id) SELECT id FROM x);

-- @recursive
WITH RECURSIVE x AS (SELECT 1 AS id) SELECT id FROM x;
