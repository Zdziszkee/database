-- @setup
CREATE TABLE t (id INT PRIMARY KEY, name TEXT); INSERT INTO t VALUES (1, 'a');

-- @replace
REPLACE INTO t VALUES (1, 'b');

-- @select-after-replace
SELECT id, name FROM t;

-- @insert-or-replace
INSERT OR REPLACE INTO t VALUES (2, 'c'), (1, 'd');

-- @select
SELECT id, name FROM t ORDER BY id;
