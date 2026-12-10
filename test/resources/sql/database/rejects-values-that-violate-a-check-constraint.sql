-- @setup
CREATE TABLE t (id INT, v INT CHECK (v >= 0));
INSERT INTO t VALUES (1, 0);
CREATE TABLE u (v INT, CHECK (v < 10));
INSERT INTO u VALUES (9);

-- @invalid-column-check
INSERT INTO t VALUES (2, -1);

-- @invalid-table-check
INSERT INTO u VALUES (10);
