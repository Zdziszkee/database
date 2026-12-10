-- @setup
CREATE TABLE users (id INT PRIMARY KEY, name TEXT);
INSERT INTO users VALUES (1, 'ann');
CREATE TABLE orders (id INT PRIMARY KEY, user_id INT, FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE RESTRICT);
INSERT INTO orders VALUES (10, 1);

-- @invalid-delete
DELETE FROM users WHERE id = 1;

-- @select-parents
SELECT id FROM users ORDER BY id;

-- @select-children
SELECT id FROM orders ORDER BY id;
