-- @setup
CREATE TABLE a (x INT); INSERT INTO a VALUES (1), (2);
CREATE TABLE b (y TEXT); INSERT INTO b VALUES ('p'), ('q');
CREATE TABLE c (z INT); INSERT INTO c VALUES (10), (20);
CREATE TABLE m (v INT); INSERT INTO m VALUES (1), (2);
CREATE TABLE n (id INT); INSERT INTO n VALUES (10);
CREATE TABLE o (id INT); INSERT INTO o VALUES (10), (20);

-- @comma
SELECT a.x, b.y FROM a, b ORDER BY a.x, b.y;

-- @where
SELECT a.x, b.y, c.z FROM a, b, c WHERE b.y = 'q' AND c.z > 15 ORDER BY a.x;

-- @mixed
SELECT m.v, n.id, o.id FROM m, n RIGHT JOIN o ON n.id = o.id ORDER BY m.v, o.id;

-- @derived
SELECT a.x, s.y FROM a, (SELECT y FROM b) s ORDER BY a.x, s.y;
