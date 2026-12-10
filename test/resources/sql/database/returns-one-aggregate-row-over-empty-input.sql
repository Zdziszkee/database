-- @setup
CREATE TABLE t (v INT);

-- @aggregates
SELECT COUNT(*), SUM(v) FROM t;
