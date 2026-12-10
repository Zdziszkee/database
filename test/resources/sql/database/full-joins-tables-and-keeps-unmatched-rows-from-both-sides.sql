-- @setup
CREATE TABLE a (x INT); INSERT INTO a VALUES (1), (2);
CREATE TABLE b (y INT); INSERT INTO b VALUES (2), (3);

-- @full-join
SELECT a.x, b.y FROM a FULL OUTER JOIN b ON a.x = b.y ORDER BY a.x;
