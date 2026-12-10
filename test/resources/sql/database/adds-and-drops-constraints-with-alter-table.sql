-- @setup
CREATE TABLE t (id INT, code TEXT);
INSERT INTO t VALUES (1, 'x'), (2, 'x');

-- @add-constraint
ALTER TABLE t ADD CONSTRAINT uq_code UNIQUE (code);

-- @duplicate-rejected
INSERT INTO t VALUES (3, 'x');

-- @drop-constraint
ALTER TABLE t DROP CONSTRAINT uq_code;

-- @duplicate-allowed
INSERT INTO t VALUES (3, 'x');

-- @select
SELECT * FROM t ORDER BY id;
