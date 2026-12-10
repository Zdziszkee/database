-- @setup
CREATE TABLE a (id INT); CREATE TABLE b (id INT); INSERT INTO a VALUES (1); INSERT INTO b VALUES (1);

-- @ambiguous
SELECT id FROM a JOIN b ON a.id = b.id;

-- @unknown
SELECT * FROM a JOIN b ON a.missing = b.id;
