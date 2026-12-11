-- @setup
CREATE TABLE t (id INT); INSERT INTO t VALUES (1), (2);

-- @union-all
SELECT 1 UNION ALL SELECT 2;

-- @scalar-subquery
SELECT (SELECT 2 + 3);

-- @exists
SELECT 1 WHERE EXISTS (SELECT 1);

-- @correlated
SELECT id FROM t WHERE EXISTS (SELECT t.id) ORDER BY id;
