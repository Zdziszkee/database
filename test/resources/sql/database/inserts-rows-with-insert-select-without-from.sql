-- @setup
CREATE TABLE t (a INT, b TEXT);

-- @insert
INSERT INTO t SELECT 1, 'x';

-- @insert-filtered-out
INSERT INTO t SELECT 2, 'y' WHERE FALSE;

-- @select
SELECT a, b FROM t;
