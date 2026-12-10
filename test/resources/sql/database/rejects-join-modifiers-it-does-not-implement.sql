-- @setup
CREATE TABLE a (x INT); CREATE TABLE b (y INT);

-- @left-join
SELECT * FROM a LEFT JOIN b ON x = y;
