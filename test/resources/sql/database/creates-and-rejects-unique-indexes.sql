-- @setup
CREATE TABLE t (id INT PRIMARY KEY, code TEXT);
INSERT INTO t VALUES (1, 'x'), (2, 'y');
CREATE TABLE d (v INT);
INSERT INTO d VALUES (1), (1);

-- @create-over-duplicates
CREATE UNIQUE INDEX idx_d ON d (v);

-- @create
CREATE UNIQUE INDEX idx_t ON t (code);

-- @insert-duplicate
INSERT INTO t VALUES (3, 'x');

-- @insert-nulls
INSERT INTO t VALUES (3, NULL), (4, NULL);

-- @update-to-duplicate
UPDATE t SET code = 'y' WHERE id = 1;

-- @select
SELECT id, code FROM t ORDER BY id;
