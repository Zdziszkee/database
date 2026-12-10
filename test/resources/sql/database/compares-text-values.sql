-- @setup
CREATE TABLE t (name TEXT);
INSERT INTO t VALUES ('anna'), ('bob');

-- @filtered
SELECT name FROM t WHERE name < 'bob';
