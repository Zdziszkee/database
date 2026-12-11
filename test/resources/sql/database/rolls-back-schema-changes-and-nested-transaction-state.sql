-- @rollback-schema-changes
BEGIN; CREATE TABLE t (id INT); INSERT INTO t VALUES (1); ROLLBACK;

-- @select-dropped
SELECT * FROM t;
