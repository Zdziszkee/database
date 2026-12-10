-- @setup
CREATE TABLE t (v INT, price DECIMAL(10, 2));
INSERT INTO t VALUES (2, 1.25), (7, 2.50);
CREATE TABLE people (first TEXT, last TEXT);
INSERT INTO people VALUES ('ann', 'lee'), ('bob', NULL);

-- @multiplication
SELECT v * 3 FROM t ORDER BY v;

-- @truncating-division
SELECT v / 2 FROM t ORDER BY v;

-- @unary-minus
SELECT -v, v + 1 FROM t ORDER BY v;

-- @decimal-arithmetic
SELECT price * 2, price + 1.25 FROM t ORDER BY v;

-- @decimal-division
SELECT CAST(price / 2 AS DECIMAL(10, 2)) FROM t ORDER BY v;

-- @decimal-literal
SELECT 1.50 + 2.25 FROM t WHERE v = 7;

-- @concatenation
SELECT first || ' ' || last FROM people ORDER BY first;
