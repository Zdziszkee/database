-- @setup
CREATE TABLE users (id INT, name TEXT);
INSERT INTO users VALUES (1, 'ann'), (2, 'bob');
CREATE TABLE orders (user_id INT, total INT);
INSERT INTO orders VALUES (1, 5), (1, 7), (2, 3);

-- @largest
SELECT u.name, (SELECT MAX(o.total) FROM orders o) AS biggest FROM users u ORDER BY u.id;

-- @empty-scalar
SELECT u.name, (SELECT o.total FROM orders o WHERE o.total > 100) FROM users u ORDER BY u.id;

-- @correlated
SELECT u.name, (SELECT COUNT(*) FROM orders o WHERE o.user_id = u.id) FROM users u ORDER BY u.id;
