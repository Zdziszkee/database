-- @setup
CREATE TABLE t (id INT, name TEXT);
INSERT INTO t VALUES (1, 'a'), (2, 'b'), (3, 'c');

-- @filtered
SELECT name FROM t WHERE id > 1 AND name <> 'c';
