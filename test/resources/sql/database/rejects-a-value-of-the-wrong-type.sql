-- @setup
CREATE TABLE t (id INT);

-- @invalid
INSERT INTO t VALUES ('oops');
