-- @setup
CREATE TABLE t (id INT, name TEXT);
INSERT INTO t VALUES (1, 'a'), (2, 'b');

-- @create-view
CREATE VIEW v AS SELECT id, name FROM t WHERE id > 1;

-- @select-view
SELECT * FROM v;

-- @drop-view
DROP VIEW v;

-- @select-dropped
SELECT * FROM v;
