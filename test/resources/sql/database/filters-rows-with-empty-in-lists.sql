-- @setup
CREATE TABLE t (id INT); INSERT INTO t VALUES (1), (2), (3);

-- @in-empty
SELECT id FROM t WHERE id IN ();

-- @not-in-empty
SELECT id FROM t WHERE id NOT IN () ORDER BY id;

-- @null-in-empty
SELECT NULL IN (), NULL NOT IN () FROM t ORDER BY id;
