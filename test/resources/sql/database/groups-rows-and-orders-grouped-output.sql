-- @setup
CREATE TABLE t (k TEXT, v INT); INSERT INTO t VALUES ('a', 1), ('b', 2), ('a', 3);

-- @grouped
SELECT k, COUNT(*) AS n, SUM(v) FROM t GROUP BY k ORDER BY n DESC;
