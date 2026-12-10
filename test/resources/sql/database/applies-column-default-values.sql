-- @setup
CREATE TABLE t (id INT PRIMARY KEY, status TEXT DEFAULT 'new', n INT DEFAULT 7);

-- @omitted
INSERT INTO t (id) VALUES (1);

-- @default-keyword
INSERT INTO t VALUES (2, DEFAULT, DEFAULT);

-- @explicit
INSERT INTO t VALUES (3, 'old', 1);

-- @select
SELECT * FROM t ORDER BY id;
