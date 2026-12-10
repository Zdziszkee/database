-- @setup
CREATE TABLE t (id INT);
INSERT INTO t VALUES (1);

-- @invalid
SELECT * FROM t WHERE id;
