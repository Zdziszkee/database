-- @setup
CREATE TABLE t (id INT); INSERT INTO t VALUES (1);

-- @unknown-column
UPDATE t SET missing = 1;

-- @wrong-type
UPDATE t SET id = 'x';
