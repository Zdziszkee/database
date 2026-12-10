-- @setup
CREATE TABLE t (id INT); BEGIN; INSERT INTO t VALUES (1);

-- @rollback
ROLLBACK;
