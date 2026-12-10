-- @setup
CREATE TABLE t (id INT PRIMARY KEY, name TEXT);
INSERT INTO t VALUES (1, 'a');

-- @duplicate
INSERT INTO t VALUES (1, 'b');
