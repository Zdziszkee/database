-- @setup
CREATE TABLE t (id INT);

-- @drop
DROP TABLE t;

-- @select-dropped
SELECT * FROM t;

-- @drop-again
DROP TABLE t;
