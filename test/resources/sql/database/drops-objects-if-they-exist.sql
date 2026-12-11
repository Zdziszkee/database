-- @setup
CREATE TABLE t (id INT PRIMARY KEY); CREATE INDEX idx ON t (id DESC); CREATE VIEW v AS SELECT id FROM t;

-- @missing-table
DROP TABLE IF EXISTS missing;

-- @missing-index
DROP INDEX IF EXISTS missing;

-- @missing-view
DROP VIEW IF EXISTS missing;

-- @existing-table
DROP TABLE IF EXISTS t;

-- @existing-index
DROP INDEX IF EXISTS idx;

-- @existing-view
DROP VIEW IF EXISTS v;
