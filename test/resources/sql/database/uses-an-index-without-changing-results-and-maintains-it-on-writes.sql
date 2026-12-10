-- @setup
CREATE TABLE t (id INT, name TEXT); INSERT INTO t VALUES (1, 'a'), (2, 'b'), (3, 'c');

-- @index
CREATE INDEX idx ON t (id);

-- @lookup
SELECT name FROM t WHERE id = 2;

-- @mutate
UPDATE t SET name = 'z' WHERE id = 2; DELETE FROM t WHERE id = 1;

-- @lookup-after-update
SELECT name FROM t WHERE id = 2;

-- @all-rows
SELECT id FROM t ORDER BY id;
