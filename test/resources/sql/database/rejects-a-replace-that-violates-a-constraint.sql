-- @setup
CREATE TABLE p (id INT PRIMARY KEY); INSERT INTO p VALUES (1);
CREATE TABLE t (id INT PRIMARY KEY, code TEXT UNIQUE, name TEXT NOT NULL CHECK (name <> 'bad'), parent INT REFERENCES p (id));
INSERT INTO t VALUES (1, 'x', 'a', 1);
CREATE TABLE c (id INT PRIMARY KEY, t_id INT REFERENCES t (id)); INSERT INTO c VALUES (1, 1);

-- @check
REPLACE INTO t VALUES (1, 'x', 'bad', 1);

-- @not-null
REPLACE INTO t VALUES (1, 'x', NULL, 1);

-- @foreign-key-child
REPLACE INTO t VALUES (1, 'x', 'b', 99);

-- @foreign-key-parent
REPLACE INTO t VALUES (2, 'x', 'b', 1);

-- @atomic-batch
REPLACE INTO t VALUES (2, 'y', 'ok', 1), (1, 'x', 'bad', 1);

-- @select
SELECT id, code, name, parent FROM t;
