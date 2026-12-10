-- @setup
CREATE TABLE t (id INT, name TEXT NOT NULL);
INSERT INTO t VALUES (1, 'a');

-- @explicit-null
INSERT INTO t VALUES (2, NULL);

-- @omitted-null
INSERT INTO t (id) VALUES (2);
