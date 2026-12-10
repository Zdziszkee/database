-- @setup
CREATE TABLE t (id INT); INSERT INTO t VALUES (1), (2), (NULL);

-- @equals-null
SELECT id FROM t WHERE id = NULL;

-- @not-equals-one
SELECT id FROM t WHERE id <> 1;

-- @or-null
SELECT id FROM t WHERE id = 1 OR id = NULL;

-- @not-equals-null
SELECT id FROM t WHERE NOT id = NULL;
