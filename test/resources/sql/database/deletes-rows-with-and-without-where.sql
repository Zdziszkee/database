-- @setup
CREATE TABLE t (id INT); INSERT INTO t VALUES (1), (2), (3);

-- @delete-some
DELETE FROM t WHERE id > 1;

-- @delete-rest
DELETE FROM t;

-- @select
SELECT * FROM t;
