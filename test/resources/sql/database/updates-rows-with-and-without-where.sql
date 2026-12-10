-- @setup
CREATE TABLE t (id INT, name TEXT); INSERT INTO t VALUES (1, 'a'), (2, 'b');

-- @update-by-id
UPDATE t SET name = 'x' WHERE id = 2;

-- @update-all
UPDATE t SET name = 'y';

-- @select
SELECT * FROM t ORDER BY id;
