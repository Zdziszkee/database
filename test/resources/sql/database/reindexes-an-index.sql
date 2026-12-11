-- @setup
CREATE TABLE t (id INT, name TEXT); INSERT INTO t VALUES (1, 'a'), (2, 'b'), (3, 'c');
CREATE INDEX idx ON t (id);

-- @reindex-index
REINDEX idx;

-- @reindex-table
REINDEX t;

-- @reindex-all
REINDEX;

-- @lookup
SELECT name FROM t WHERE id = 2;

-- @unknown-index
REINDEX missing;
