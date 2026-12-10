-- @setup
CREATE TABLE t (id INT, active BOOL);
INSERT INTO t VALUES (1, TRUE), (2, FALSE), (3, NULL);

-- @active
SELECT id FROM t WHERE active;

-- @inactive
SELECT id FROM t WHERE NOT active;
