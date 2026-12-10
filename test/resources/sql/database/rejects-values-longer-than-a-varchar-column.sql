-- @setup
CREATE TABLE t (code VARCHAR(3), label CHAR(3));
INSERT INTO t VALUES ('ab', 'xy');

-- @select-valid
SELECT * FROM t;

-- @invalid-varchar
INSERT INTO t VALUES ('abcd', 'x');

-- @invalid-char
INSERT INTO t VALUES ('ok', 'wxyz');
