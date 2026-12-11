-- @setup
CREATE TABLE t (x INT); INSERT INTO t VALUES (1), (2);

-- @literal
SELECT x'303132';

-- @cast-to-text
SELECT CAST(x'303132' AS TEXT);

-- @in-list
SELECT x'303132' IN (SELECT x FROM t), x'303132' NOT IN (SELECT x FROM t);

-- @equals-blob
SELECT x'303132' = x'303132', x'303132' = x'303133';
