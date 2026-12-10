-- @setup
CREATE TABLE t (id INT, code TEXT UNIQUE);
INSERT INTO t VALUES (1, NULL), (2, 'x');

-- @second-null
INSERT INTO t VALUES (3, NULL);

-- @duplicate
INSERT INTO t VALUES (4, 'x');

-- @select
SELECT id, code FROM t ORDER BY id;
