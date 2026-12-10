-- @setup
CREATE TABLE t (id INT, name TEXT);

-- @insert
INSERT INTO t (name) VALUES ('zoe');

-- @select
SELECT * FROM t;
