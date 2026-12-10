-- @setup
CREATE TABLE t (id INT); CREATE TABLE u (id INT);

-- @unknown-in-join
SELECT * FROM t JOIN u ON FOO(t.id) = u.id;

-- @unknown-in-group-by
SELECT COUNT(*) FROM t GROUP BY FOO(id);

-- @unknown-in-update
UPDATE t SET id = FOO(1) WHERE FALSE;

-- @unknown-in-delete
DELETE FROM t WHERE FOO(id);

-- @aggregate-in-update
UPDATE t SET id = COUNT(*) WHERE FALSE;

-- @aggregate-in-delete
DELETE FROM t WHERE COUNT(*) > 0;
