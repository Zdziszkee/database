-- @setup
CREATE TABLE t (id INT); INSERT INTO t VALUES (1);

-- @unknown-in-select
SELECT missing FROM t;

-- @unknown-with-limit-zero
SELECT missing FROM t LIMIT 0;

-- @unknown-in-update
UPDATE t SET id = missing WHERE FALSE;

-- @count-without-argument
SELECT COUNT() FROM t GROUP BY id;
