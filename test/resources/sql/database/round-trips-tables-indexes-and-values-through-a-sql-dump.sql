-- @create
CREATE TABLE t (id INT, name TEXT, active BOOL);

-- @insert
INSERT INTO t VALUES (1, 'it''s', TRUE), (2, NULL, FALSE);

-- @index
CREATE INDEX idx ON t (id);

-- @select
SELECT * FROM t ORDER BY id;

-- @lookup
SELECT name FROM t WHERE id = 1;
