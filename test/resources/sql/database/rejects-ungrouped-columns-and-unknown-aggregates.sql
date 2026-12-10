-- @setup
CREATE TABLE t (k TEXT, v INT); INSERT INTO t VALUES ('a', 1);

-- @ungrouped-column
SELECT k, COUNT(*) FROM t;

-- @unknown-aggregate
SELECT MEDIAN(v) FROM t;

-- @nested-aggregate
SELECT SUM(COUNT(v)) FROM t;
