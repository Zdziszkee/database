-- @setup
CREATE TABLE t (amount DECIMAL(5, 2));

-- @rounded
INSERT INTO t VALUES (1.005), (2.5);

-- @select-rounded
SELECT amount FROM t ORDER BY amount;

-- @invalid-overflow
INSERT INTO t VALUES (1234.56);
