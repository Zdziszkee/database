-- @setup
CREATE TABLE users (id INT PRIMARY KEY, name TEXT);
INSERT INTO users VALUES (1, 'ann'), (2, 'bob');
CREATE TABLE orders (id INT PRIMARY KEY, user_id INT, FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE);
INSERT INTO orders VALUES (10, 1), (11, 2);

-- @delete-parent
DELETE FROM users WHERE id = 1;

-- @select-parents
SELECT id FROM users ORDER BY id;

-- @select-children
SELECT id FROM orders ORDER BY id;
