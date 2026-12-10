-- @setup
CREATE TABLE t (id INT, name TEXT);
INSERT INTO t VALUES (1, 'ann'), (2, 'amy'), (3, 'bob'), (4, 'a_n'), (5, '50%'), (6, '500');

-- @prefix
SELECT id FROM t WHERE name LIKE 'a%' ORDER BY id;

-- @underscore
SELECT id FROM t WHERE name LIKE 'a_n' ORDER BY id;

-- @not-like
SELECT id FROM t WHERE name NOT LIKE 'a%' ORDER BY id;

-- @escape
SELECT id FROM t WHERE name LIKE '50!%%' ESCAPE '!' ORDER BY id;
