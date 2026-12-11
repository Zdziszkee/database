-- @setup
CREATE TABLE a (x INT); INSERT INTO a VALUES (1), (2);
CREATE TABLE b (y TEXT); INSERT INTO b VALUES ('p'), ('q');

-- @parenthesized
SELECT a.x, b.y FROM (a CROSS JOIN b) ORDER BY a.x, b.y;

-- @parenthesized-comma
SELECT a.x, b.y FROM (a, b) ORDER BY a.x, b.y;

-- @aliased-group
SELECT g.x FROM (a CROSS JOIN b) AS g ORDER BY g.x;
