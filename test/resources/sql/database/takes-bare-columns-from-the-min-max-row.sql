-- @setup
CREATE TABLE t (k TEXT, v INT);
INSERT INTO t VALUES ('a', 5), ('a', 1), ('b', 2);

-- @single-min
SELECT k, v, MIN(v) FROM t;

-- @single-max
SELECT k, v, MAX(v) FROM t;

-- @min-and-max
SELECT k, v, MIN(v), MAX(v) FROM t;

-- @grouped-bare
SELECT k, v, COUNT(*) FROM t GROUP BY k ORDER BY k;

-- @order-by-aggregate
SELECT k, MAX(v) FROM t ORDER BY MAX(v);
