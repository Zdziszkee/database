-- @setup
CREATE TABLE t (dept TEXT, v INT);
INSERT INTO t VALUES ('a', 10), ('a', 20), ('a', 20), ('b', 30);

-- @aggregates
SELECT CAST(AVG(v) AS INT), COUNT(DISTINCT dept), COUNT(DISTINCT v), COUNT(*) FROM t;
