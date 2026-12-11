-- @setup
CREATE TABLE t (id INT);
INSERT INTO t VALUES (1);

-- @select
SELECT id + 10 AS next_id FROM t;

-- @bare-alias
SELECT id + 10 next_id, -id negated FROM t;
