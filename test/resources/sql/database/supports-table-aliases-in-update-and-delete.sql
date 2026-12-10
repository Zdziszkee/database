-- @setup
CREATE TABLE users (id INT, name TEXT);
INSERT INTO users VALUES (1, 'a'), (2, 'b');

-- @update-alias
UPDATE users u SET name = 'z' WHERE u.id = 2;

-- @delete-alias
DELETE FROM users u WHERE u.id = 1;

-- @select
SELECT * FROM users ORDER BY id;
