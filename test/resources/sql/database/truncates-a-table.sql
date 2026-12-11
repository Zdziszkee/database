-- @setup
CREATE TABLE t (id INT PRIMARY KEY);
INSERT INTO t VALUES (1), (2);
CREATE TABLE c (id INT PRIMARY KEY, t_id INT REFERENCES t (id));
INSERT INTO c VALUES (1, 1);

-- @truncate-referenced
TRUNCATE TABLE t;

-- @truncate-child
TRUNCATE TABLE c;

-- @select-child
SELECT id FROM c;

-- @drop-child
DROP TABLE c;

-- @truncate
TRUNCATE t;

-- @select
SELECT id FROM t;
