-- @setup
CREATE TABLE t (id INT, name TEXT);
INSERT INTO t VALUES (1, 'a');

-- @add-column
ALTER TABLE t ADD COLUMN city TEXT;

-- @select-after-add
SELECT * FROM t ORDER BY id;

-- @insert-with-new-column
INSERT INTO t VALUES (2, 'b', 'paris');

-- @select-all
SELECT * FROM t ORDER BY id;

-- @drop-column
ALTER TABLE t DROP COLUMN city;

-- @select-after-drop
SELECT * FROM t ORDER BY id;

-- @select-dropped-column
SELECT city FROM t;
