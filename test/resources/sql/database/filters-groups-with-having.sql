-- @setup
CREATE TABLE t (dept TEXT, v INT);
INSERT INTO t VALUES ('a', 1), ('a', 2), ('b', 5), ('b', 6), ('b', 7), ('c', 9);

-- @having
SELECT dept, COUNT(*) AS n FROM t GROUP BY dept HAVING COUNT(*) > 2 ORDER BY dept;

-- @having-sum
SELECT dept FROM t GROUP BY dept HAVING SUM(v) > 10 ORDER BY dept;
