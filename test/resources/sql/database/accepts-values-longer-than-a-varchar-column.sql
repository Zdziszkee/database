-- @setup
CREATE TABLE t (code VARCHAR(3), label CHAR(3));
INSERT INTO t VALUES ('ab', 'xy');

-- @select-valid
SELECT * FROM t;

-- @long-values
INSERT INTO t VALUES ('abcd', 'wxyz');

-- @select-long
SELECT * FROM t ORDER BY code;
