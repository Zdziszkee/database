-- @setup
CREATE TABLE users (id INT, name TEXT);
INSERT INTO users VALUES (1, 'ann'), (2, 'bob');
CREATE TABLE orders (id INT, user_id INT, total INT);
INSERT INTO orders VALUES (10, 1, 5), (11, 1, 7), (12, 99, 3);

-- @right-join
SELECT u.name, o.total FROM users u RIGHT JOIN orders o ON u.id = o.user_id ORDER BY o.id;
