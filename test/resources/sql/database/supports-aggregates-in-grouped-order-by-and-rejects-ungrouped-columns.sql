-- @setup
CREATE TABLE t (k TEXT, v INT); INSERT INTO t VALUES ('a', 5), ('a', 1), ('b', 2);

-- @ordered
SELECT k, COUNT(*) FROM t GROUP BY k ORDER BY COUNT(*) DESC;

-- @invalid-order
SELECT k, COUNT(*) FROM t GROUP BY k ORDER BY v DESC;
