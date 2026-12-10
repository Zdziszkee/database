-- @setup
CREATE TABLE t (id INT);
INSERT INTO t VALUES (1), (2), (3);

-- @disjunction
SELECT id FROM t WHERE id = 1 OR id = 3;

-- @negation
SELECT id FROM t WHERE NOT id = 2;
