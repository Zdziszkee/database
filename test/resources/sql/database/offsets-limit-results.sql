-- @setup
CREATE TABLE t (id INT PRIMARY KEY, grp TEXT);
INSERT INTO t VALUES (1, 'a'), (2, 'a'), (3, 'b'), (4, 'b'), (5, 'c');

-- @limit-offset
SELECT id FROM t ORDER BY id LIMIT 2 OFFSET 1;

-- @offset-past-end
SELECT id FROM t ORDER BY id LIMIT 10 OFFSET 4;

-- @offset-beyond
SELECT id FROM t ORDER BY id LIMIT 10 OFFSET 99;

-- @limit-zero
SELECT id FROM t ORDER BY id LIMIT 0 OFFSET 2;

-- @aggregate-offset
SELECT grp, COUNT(*) AS cnt FROM t GROUP BY grp ORDER BY grp LIMIT 1 OFFSET 1;

-- @compound-offset
SELECT id FROM t UNION SELECT id FROM t ORDER BY id LIMIT 1 OFFSET 1;
