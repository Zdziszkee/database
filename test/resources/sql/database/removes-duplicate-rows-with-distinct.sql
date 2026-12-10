-- @setup
CREATE TABLE users (id INT, city TEXT);
INSERT INTO users VALUES (1, 'a'), (2, 'b'), (3, 'a'), (4, NULL), (5, NULL);

-- @distinct
SELECT DISTINCT city FROM users ORDER BY city;
