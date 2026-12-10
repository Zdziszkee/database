-- @setup
CREATE TABLE t (a INT); INSERT INTO t VALUES (1);

-- @by-column
SELECT A FROM t GROUP BY a;

-- @by-expression
SELECT a + 1 FROM t GROUP BY a + 1;
