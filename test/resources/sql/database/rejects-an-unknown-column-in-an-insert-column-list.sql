-- @setup
CREATE TABLE t (id INT);

-- @invalid
INSERT INTO t (missing) VALUES (1);
