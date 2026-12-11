-- @setup
CREATE TABLE t (a INT, b INT);
INSERT INTO t VALUES (1, 10), (1, 20), (2, 30);

-- @select
SELECT * FROM t GROUP BY a, b ORDER BY a, b;
