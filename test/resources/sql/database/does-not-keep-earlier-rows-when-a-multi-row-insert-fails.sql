-- @setup
CREATE TABLE t (id INT);

-- @invalid
INSERT INTO t VALUES (1), ('x');

-- @select
SELECT * FROM t;
