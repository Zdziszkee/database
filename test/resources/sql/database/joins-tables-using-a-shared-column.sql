-- @setup
CREATE TABLE users (user_id INT, name TEXT);
INSERT INTO users VALUES (1, 'ann'), (2, 'bob');
CREATE TABLE orders (user_id INT, total INT);
INSERT INTO orders VALUES (1, 5), (1, 7), (3, 9);

-- @using
SELECT u.name, o.total FROM users u JOIN orders o USING (user_id) ORDER BY o.total;
