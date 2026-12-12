-- @setup
CREATE TABLE t (id INT);
CREATE INDEX idx_id ON t (id);
CREATE VIEW v AS SELECT id FROM t;

-- @drop-missing
DROP TABLE IF EXISTS missing;
DROP INDEX IF EXISTS missing;
DROP VIEW IF EXISTS missing;

-- @drop-again
DROP INDEX IF EXISTS idx_id;
DROP TABLE IF EXISTS t;
DROP VIEW IF EXISTS v;
