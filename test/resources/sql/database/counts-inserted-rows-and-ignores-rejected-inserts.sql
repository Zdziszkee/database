-- @setup
CREATE TABLE t (id INT); INSERT INTO t VALUES (1), (2), (3);

-- @rejected
INSERT INTO t VALUES ('oops');
