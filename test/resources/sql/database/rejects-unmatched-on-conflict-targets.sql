-- @setup
CREATE TABLE t (id INT PRIMARY KEY, code TEXT UNIQUE, name TEXT);
INSERT INTO t VALUES (1, 'a', 'ann');

-- @unmatched-target
INSERT INTO t VALUES (2, 'b', 'bob') ON CONFLICT (name) DO NOTHING;

-- @unknown-target-column
INSERT INTO t VALUES (3, 'c', 'cat') ON CONFLICT (missing) DO NOTHING;

-- @select
SELECT * FROM t;
