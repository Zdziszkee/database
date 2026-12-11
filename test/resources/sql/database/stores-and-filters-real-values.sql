-- @setup
CREATE TABLE t (id INT PRIMARY KEY, amount REAL, alt FLOAT);
INSERT INTO t VALUES (1, 1.5, 2), (2, 2.25, 3.5), (3, 3, 4.25);

-- @select
SELECT id, amount, alt FROM t ORDER BY id;

-- @arithmetic
SELECT amount + 1, amount * 2 FROM t WHERE id = 1;

-- @filtered
SELECT id FROM t WHERE amount > 2 ORDER BY id;

-- @aggregates
SELECT SUM(amount), AVG(amount) FROM t;

-- @casts
SELECT CAST(1 AS REAL), CAST('2.5' AS FLOAT), CAST(2.5 AS DOUBLE);
