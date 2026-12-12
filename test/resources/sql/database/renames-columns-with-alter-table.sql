-- @setup
CREATE TABLE t (id INT PRIMARY KEY, name TEXT UNIQUE, city TEXT CHECK (city != 'nowhere'));
INSERT INTO t VALUES (1, 'ann', 'paris');

-- @rename-id
ALTER TABLE t RENAME COLUMN id TO key;

-- @rename-name
ALTER TABLE t RENAME COLUMN name TO title;

-- @rename-city
ALTER TABLE t RENAME COLUMN city TO town;

-- @select-all
SELECT * FROM t;

-- @duplicate-primary-key
INSERT INTO t VALUES (1, 'bob', 'lyon');

-- @duplicate-unique
INSERT INTO t VALUES (2, 'ann', 'lyon');

-- @check-violation
INSERT INTO t VALUES (3, 'bob', 'nowhere');

-- @select-old-name
SELECT name FROM t;
