-- @setup
CREATE TABLE t (name TEXT, v INT);
INSERT INTO t VALUES (' Ann ', -4), (NULL, NULL);

-- @functions
SELECT UPPER(name), LOWER(TRIM(BOTH ' ' FROM name)), LENGTH(name), ABS(v), COALESCE(v, 9), NULLIF(v, -4), SUBSTRING(name FROM 2 FOR 3), TRIM(BOTH ' ' FROM name), POSITION('nn' IN name) FROM t WHERE v IS NOT NULL;

-- @null-functions
SELECT COALESCE(v, 9), UPPER(name), LENGTH(name) FROM t WHERE v IS NULL;
