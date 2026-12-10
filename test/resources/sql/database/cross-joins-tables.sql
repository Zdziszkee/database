-- @setup
CREATE TABLE a (x INT); INSERT INTO a VALUES (1), (2);
CREATE TABLE b (y TEXT); INSERT INTO b VALUES ('p'), ('q');

-- @cross
SELECT a.x, b.y FROM a CROSS JOIN b ORDER BY a.x, b.y;
