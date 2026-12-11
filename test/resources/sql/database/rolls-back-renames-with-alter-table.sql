-- @setup
CREATE TABLE t (id INT PRIMARY KEY, name TEXT);
INSERT INTO t VALUES (1, 'ann');

-- @begin
BEGIN;

-- @rename-table
ALTER TABLE t RENAME TO u;

-- @rename-column
ALTER TABLE u RENAME COLUMN name TO title;

-- @rollback
ROLLBACK;

-- @select-original
SELECT id, name FROM t;

-- @select-renamed
SELECT * FROM u;
