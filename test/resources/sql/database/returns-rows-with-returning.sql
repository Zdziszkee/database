-- @setup
CREATE TABLE users (id INT PRIMARY KEY, name TEXT NOT NULL, age INT DEFAULT 18);

-- @insert-returning
INSERT INTO users VALUES (1, 'alice', 30) RETURNING *;

-- @insert-returning-expr
INSERT INTO users (id, name) VALUES (2, 'bob') RETURNING id + 1 AS next_id, name;

-- @update-returning
UPDATE users SET age = 31 WHERE id = 1 RETURNING id, age;

-- @delete-returning
DELETE FROM users WHERE id = 2 RETURNING id, name;

-- @delete-no-match
DELETE FROM users WHERE id = 99 RETURNING id;
