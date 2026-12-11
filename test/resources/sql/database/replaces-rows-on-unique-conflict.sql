-- @setup
CREATE TABLE t (id INT PRIMARY KEY, code TEXT UNIQUE);
INSERT INTO t VALUES (1, 'x'), (2, 'y');

-- @multi-conflict
REPLACE INTO t VALUES (1, 'y');

-- @select-after-multi-conflict
SELECT id, code FROM t;

-- @intra-batch
REPLACE INTO t VALUES (3, 'z'), (3, 'w');

-- @select
SELECT id, code FROM t ORDER BY id;
