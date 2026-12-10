-- @setup
CREATE TABLE t (id INT); INSERT INTO t VALUES (1), (2);

-- @select
SELECT * FROM t;

-- @mutate
DELETE FROM t WHERE id = 1; INSERT INTO t VALUES (3);
