-- @setup
CREATE TABLE t (v INT);
INSERT INTO t VALUES (0), (1), (2), (3), (4);

-- @between
SELECT v FROM t WHERE v BETWEEN 1 AND 3 ORDER BY v;

-- @not-between
SELECT v FROM t WHERE v NOT BETWEEN 1 AND 3 ORDER BY v;
