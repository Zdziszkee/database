-- @setup
CREATE TABLE t (v INT); INSERT INTO t VALUES (1), (2), (NULL), (3);

-- @aggregates
SELECT COUNT(*), COUNT(v), SUM(v), MIN(v), MAX(v) FROM t;
