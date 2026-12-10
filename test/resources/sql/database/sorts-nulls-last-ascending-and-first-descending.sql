-- @setup
CREATE TABLE t (id INT); INSERT INTO t VALUES (2), (NULL), (1);

-- @ascending
SELECT id FROM t ORDER BY id;

-- @descending
SELECT id FROM t ORDER BY id DESC;
