-- @setup
CREATE TABLE t (id INT); CREATE INDEX idx ON t (id);

-- @duplicate
CREATE INDEX idx ON t (id);

-- @unknown-column
CREATE INDEX other ON t (missing);

-- @drop
DROP INDEX idx;

-- @drop-again
DROP INDEX idx;
