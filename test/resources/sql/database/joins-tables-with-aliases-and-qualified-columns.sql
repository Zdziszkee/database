-- @setup
CREATE TABLE users (id INT, name TEXT);
CREATE TABLE orders (id INT, user_id INT, total INT);
INSERT INTO users VALUES (1, 'ann'), (2, 'bob');
INSERT INTO orders VALUES (10, 1, 5), (11, 1, 7), (12, 2, 3);

-- @joined
SELECT u.name, o.total FROM users u INNER JOIN orders o ON u.id = o.user_id ORDER BY o.total;

-- @star
SELECT * FROM users u JOIN orders o ON u.id = o.user_id LIMIT 1;
