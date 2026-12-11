-- @setup
CREATE TABLE a (id INT); CREATE TABLE b (id INT); INSERT INTO a VALUES (1); INSERT INTO b VALUES (2);

-- @ambiguous
SELECT id FROM a, b;

-- @qualified
SELECT a.id, b.id FROM a, b;
