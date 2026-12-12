-- @setup
CREATE TABLE t (id INT PRIMARY KEY, name TEXT);
INSERT INTO t VALUES (1, 'alice');
CREATE INDEX idx_name ON t (name);
CREATE VIEW v AS SELECT id, name FROM t;

-- @create-table-again
CREATE TABLE IF NOT EXISTS t (other TEXT);

-- @create-index-again
CREATE INDEX IF NOT EXISTS idx_name ON t (name);

-- @create-view-again
CREATE VIEW IF NOT EXISTS v AS SELECT id FROM t;

-- @select
SELECT * FROM t;
