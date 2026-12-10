-- @setup
CREATE TABLE t (id INT, n INT);
INSERT INTO t VALUES (1, 5);

-- @set-default
ALTER TABLE t ALTER COLUMN n SET DEFAULT 9;

-- @insert-with-default
INSERT INTO t VALUES (2, DEFAULT);

-- @select-with-default
SELECT * FROM t ORDER BY id;

-- @drop-default
ALTER TABLE t ALTER COLUMN n DROP DEFAULT;

-- @insert-after-drop
INSERT INTO t (id) VALUES (3);

-- @select
SELECT * FROM t ORDER BY id;
