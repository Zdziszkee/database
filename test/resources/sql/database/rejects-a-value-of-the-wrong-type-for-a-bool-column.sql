-- @setup
CREATE TABLE t (active BOOL);

-- @invalid
INSERT INTO t VALUES ('yes');
