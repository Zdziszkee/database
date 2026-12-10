-- @setup
CREATE TABLE a (v INT); INSERT INTO a VALUES (1), (2), (2), (2), (3);
CREATE TABLE b (v INT); INSERT INTO b VALUES (2), (2), (3), (4);
CREATE TABLE c (v INT); INSERT INTO c VALUES (3), (4), (5);

-- @union
SELECT v FROM a UNION SELECT v FROM b;

-- @union-all
SELECT v FROM a UNION ALL SELECT v FROM b;

-- @intersect
SELECT v FROM a INTERSECT SELECT v FROM b;

-- @except
SELECT v FROM a EXCEPT SELECT v FROM b;

-- @intersect-all
SELECT v FROM a INTERSECT ALL SELECT v FROM b;

-- @except-all
SELECT v FROM a EXCEPT ALL SELECT v FROM b;

-- @intersect-precedence
SELECT v FROM a UNION SELECT v FROM b INTERSECT SELECT v FROM c;
