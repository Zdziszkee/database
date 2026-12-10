-- @setup
CREATE TABLE t (id INT);

-- @rolled-back
BEGIN; INSERT INTO t VALUES (1); ROLLBACK;

-- @empty
SELECT * FROM t;

-- @committed
BEGIN; INSERT INTO t VALUES (2); COMMIT;

-- @one-row
SELECT * FROM t;
