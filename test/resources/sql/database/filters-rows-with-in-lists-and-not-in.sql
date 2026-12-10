-- @setup
CREATE TABLE t (id INT);
INSERT INTO t VALUES (1), (2), (3), (4);

-- @in-list
SELECT id FROM t WHERE id IN (1, 3) ORDER BY id;

-- @not-in-list
SELECT id FROM t WHERE id NOT IN (1, 3) ORDER BY id;
