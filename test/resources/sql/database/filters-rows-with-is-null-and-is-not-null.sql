-- @setup
CREATE TABLE t (id INT, name TEXT);
INSERT INTO t VALUES (1, 'a'), (2, NULL), (3, 'c');

-- @is-null
SELECT id FROM t WHERE name IS NULL ORDER BY id;

-- @is-not-null
SELECT id FROM t WHERE name IS NOT NULL ORDER BY id;
