-- @setup
CREATE TABLE t (id INT PRIMARY KEY, name TEXT);
INSERT INTO t VALUES (1, 'ann');

-- @insert-bad
INSERT INTO t VALUES (2, 'bob') RETURNING missing;

-- @update-bad
UPDATE t SET name = 'x' WHERE id = 1 RETURNING absent;

-- @delete-bad
DELETE FROM t WHERE id = 1 RETURNING gone;

-- @select
SELECT * FROM t;
