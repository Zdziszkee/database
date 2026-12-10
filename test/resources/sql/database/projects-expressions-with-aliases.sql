-- @setup
CREATE TABLE t (id INT);
INSERT INTO t VALUES (1);

-- @select
SELECT id + 10 AS next_id FROM t;
