-- @setup
CREATE TABLE t (a INT);

-- @duplicate-column
INSERT INTO t (a, a) VALUES (1, 2);

-- @maximum-integer
INSERT INTO t VALUES (9223372036854775807);

-- @overflow
SELECT a + 1 FROM t;
